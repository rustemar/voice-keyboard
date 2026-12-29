#!/usr/bin/env python3
"""Audit the ARM64 CPU operator profile for six to fourteen pinned graphs."""
import argparse
import hashlib
from pathlib import Path
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
BUNDLED = {
    "app/src/localPreview/resources/parakeet_v3.onnx":
        "52a876971ab68a567d3654ae5790234601146ca2808381204e00fdc5b99a3c07",
    "app/src/localPreview/resources/gigaam_v4.onnx":
        "0196a5ba14af53db9ed37b8647d2c8f10ecdedaf643c758e30fbd9f1fa84b56f",
    "tools/onnxruntime/models/silero_vad.onnx":
        "1a153a22f4509e292a94e67d6f9b85e8deb25b4988682b7e174c65279d8788e3",
}
GIGAAM = {
    "encoder.int8.onnx": "7d9a91d04c996e65f18faeaf3e8d9290b0a9e0fe1a75585b3741c3bdb687eed9",
    "decoder.onnx": "355dea20c6a65a3348d5cacbc178d4d30cb844fba76f3005868557a6dc4c0d36",
    "joint.onnx": "f9016c52b86a12477ede87689217d1825b4f6989b6127af685b6454d793e12b9",
}
MULTI = {
    "nemo128.onnx": "8f0270087db16a0adb69ea09af561e3e2cf3b609ac3f08b1e1f23be8240df99f",
    "encoder-model.onnx": "f0f718adab3cf30336b133254d366be3bba1c259eea4109511da35bf5627684e",
    "encoder-model.onnx.data": "74818bc532ee61fc17038e389388802f600bafe3854568cb70b50b8246214700",
    "decoder_joint-model.onnx": "c2c8906ada20df56ba48b64b0239eb6a43f8da653555aaaea0d24f3ec3ec5c5a",
}
PARAKEET = {
    "encoder.int8.onnx": "75746d7d8c3c386eb12e4a853f97bc821c577f2635aba078777ed3466c5dfd2f",
    "decoder.int8.onnx": "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5",
    "joiner.int8.onnx": "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98",
}
# Nano shares the bundled parakeet_v3.onnx feature extractor.
NANO = {
    "encoder-model.int8.onnx": "6dbf416a67c1fd426b4b14af46351da7ab04d6068db56160cd56c5e515dd9534",
    "decoder-model.int8.onnx": "294c0e8cbedd6e4a1dca5b35fb9a01e76ece91e398ca434f2ac2cbeef1a88598",
}


def verified_graphs(groups):
    # ORT follows external tensor references as soon as it opens a session.
    # Check every selected file, including sidecars, before opening any graph.
    graphs = []
    for folder, pins in groups:
        if folder is None:
            continue
        for name, digest in pins.items():
            path = folder / name
            with path.open("rb") as f:
                if hashlib.file_digest(f, "sha256").hexdigest() != digest:
                    raise RuntimeError(f"Unexpected SHA-256 for {path}")
            if path.suffix == ".onnx":
                graphs.append(path)
    return graphs


def graph_operators(graphs):
    import onnxruntime as rt
    from onnxruntime.tools.ort_format_model import OrtFormatModelProcessor

    if rt.__version__ != "1.24.3":
        raise RuntimeError("Use onnxruntime 1.24.3 for this profile")
    ops = {}
    with tempfile.TemporaryDirectory() as folder:
        output = Path(folder) / "graph.ort"
        for path in graphs:
            options = rt.SessionOptions()
            options.intra_op_num_threads = options.inter_op_num_threads = 1
            options.graph_optimization_level = rt.GraphOptimizationLevel.ORT_DISABLE_ALL
            options.log_severity_level = 3
            options.optimized_model_filepath = str(output)
            rt.InferenceSession(str(path), options, providers=["CPUExecutionProvider"])
            OrtFormatModelProcessor(str(output), ops, None).process()
            output.unlink()
    return {(domain, version, name) for domain, versions in ops.items()
            for version, names in versions.items() for name in names}


def check(directory, multi=None, parakeet=None, nano=None):
    groups = [(ROOT, BUNDLED), (directory, GIGAAM), (multi, MULTI), (parakeet, PARAKEET), (nano, NANO)]
    graphs = verified_graphs(groups)
    actual = graph_operators(graphs)
    expected = set()
    for line in (HERE / "required_operators.config").read_text().splitlines():
        if line and not line.startswith("#"):
            domain, version, names = line.split(";")
            expected.update((domain, int(version), name) for name in names.split(","))
    full = all(path is not None for path, _ in groups)
    if actual - expected or (full and expected - actual):
        raise RuntimeError(f"Missing from profile: {sorted(actual - expected)}"
                           + (f"\nUnused in profile: {sorted(expected - actual)}" if full else ""))
    print(f"Verified {len(graphs)} graphs, {len(actual)} of {len(expected)} operator entries "
          f"({'exact match' if full else 'subset'})")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="GigaAM v4 ONNX directory")
    parser.add_argument("--multi", type=Path, help="GigaAM Multilingual v2 INT4 directory")
    parser.add_argument("--parakeet", type=Path, help="Parakeet TDT 0.6B v3 INT8 directory")
    parser.add_argument("--nano", type=Path, help="Cohere Transcribe 2.0 Nano INT8 directory")
    check(**vars(parser.parse_args()))
