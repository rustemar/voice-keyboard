#!/usr/bin/env python3
"""Regenerate Telegram TinyLID v1 INT4 bytes from the published FP32 checkpoint.

Inputs are model.safetensors and config.json from checkpoints/float32/tinylid
at TelegramMessenger/TinyASR 7a22af6ecb5b28aab96afb92be6b528b079a4d7d.
The target format is defined by tinyasr src/lid/mod.rs at 39021c5.
Uses Python 3 and NumPy. No runtime model or downloads required.
"""
import argparse
import hashlib
import json
from pathlib import Path
import struct
import numpy as np


def tensors(source):
    raw = source.read_bytes()
    size = int.from_bytes(raw[:8], 'little')
    table = json.loads(raw[8:8 + size])
    arrays = {}
    for key, entry in table.items():
        if key == '__metadata__':
            continue
        if entry['dtype'] != 'F32':
            raise ValueError(f'Expected FP32 tensor {key}')
        begin, end = entry['data_offsets']
        view = memoryview(raw)[8 + size + begin:8 + size + end]
        arrays[key] = np.frombuffer(view, dtype='<f4').reshape(entry['shape'])
    return arrays


def mel_filter():
    # 16 kHz, 400-sample windows, 80 Slaney-normalized triangular bands.
    freqs = np.linspace(0, 8000, 201)
    log_step = np.log(6.4) / 27
    mel = np.linspace(0, 15 + np.log(8) / log_step, 82)
    hz = np.where(mel < 15, mel * (200 / 3), 1000 * np.exp(log_step * (mel - 15)))
    widths = np.diff(hz)
    distances = np.subtract.outer(hz, freqs)
    rising = -distances[:-2] / widths[:-1, None]
    falling = distances[2:] / widths[1:, None]
    triangles = np.maximum(0, np.minimum(rising, falling))
    return (triangles * (2 / (hz[2:] - hz[:-2]))[:, None]).astype('<f4').tobytes()


def matrix(weights):
    rows = len(weights)
    cols = weights.size // rows
    if weights.ndim == 1:
        return struct.pack('<BII', 0, rows, 1) + weights.astype('<f4').tobytes()
    group_size = 32 if cols % 32 == 0 else cols
    groups = weights.reshape(-1, group_size)
    scales = np.abs(groups).max(axis=1) / 7
    scaled = groups / np.where(scales > 0, scales, 1)[:, None]
    values = (np.clip(np.rint(scaled), -7, 7) + 8).astype(np.uint8).ravel()
    pairs = values[0::2] | (values[1::2] << 4)
    header = struct.pack('<BIII', 1, rows, cols, group_size)
    return header + scales.astype('<f2').tobytes() + pairs.tobytes()


def generate(directory):
    config = json.loads((directory / 'config.json').read_text())
    weights = tensors(directory / 'model.safetensors')
    codes = config['runtime_language_codes']
    layers = config['arch']['layers']
    sizes = config['arch']['ffn']
    if config['base'] != 'openai/whisper-tiny' or config['qat'] != 'int4g32':
        raise ValueError('Expected Whisper Tiny INT4 group size 32')
    if config['langs'] != [code.split('\0')[0] for code in codes]:
        raise ValueError('Language order mismatch')
    yield struct.pack('<4s6I', b'TLID', 1, 80, 384, 6, len(layers), len(codes))
    yield struct.pack(f'<{len(layers)}I', *sizes)
    for code in codes:
        raw = code.encode('ascii')
        yield struct.pack('<B', len(raw)) + raw
    yield mel_filter()
    # The Rust loader creates the positional sinusoids itself.
    weights.pop('encoder.embed_positions.weight')
    order = ['encoder.conv1', 'encoder.conv2']
    for layer in layers:
        order.extend(f'encoder.layers.{layer}.{key}' for key in [
            'self_attn_layer_norm', 'self_attn.q_proj', 'self_attn.k_proj',
            'self_attn.v_proj', 'self_attn.out_proj', 'final_layer_norm', 'fc1', 'fc2'])
    order += ['encoder.layer_norm', 'attn', 'norm', 'head']
    for key in order:
        yield matrix(weights.pop(key + '.weight'))
        if not key.endswith('.k_proj'):
            yield matrix(weights.pop(key + '.bias'))
    if weights:
        raise ValueError(f'Unexpected tensors {list(weights)}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('checkpoint', type=Path)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    data = b''.join(generate(args.checkpoint))
    args.output.write_bytes(data)
    print(hashlib.sha256(data).hexdigest(), args.output)
