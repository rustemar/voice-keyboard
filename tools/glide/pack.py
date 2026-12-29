"""Pack a checked-in gesture dictionary for Android's normal ZIP compression."""
import collections
import struct
import sys
from pathlib import Path


def varint(x):
    if not 0 <= x < (1 << 31):
        raise ValueError("Invalid count or character index")
    return bytes([x]) if x < 128 else bytes([128 | (x & 127)]) + varint(x >> 7)


def utf(s):
    # Java writeUTF and ordinary UTF-8 agree for this alphabet.
    if any(not 0 < ord(c) <= 65535 for c in s):
        raise ValueError("Unsupported dictionary character")
    b = s.encode()
    return struct.pack('>H', len(b)) + b


def pronunciations(rows):
    # Guessing improves compression only. Any mismatching reading is stored verbatim.
    readings = {}
    for word, count, spelling in rows:
        if len(word) == 1:
            readings.setdefault(word, spelling)
    for _ in range(3):
        extra = {}
        for word, count, spelling in rows:
            unknown = [i for i, c in enumerate(word) if c not in readings]
            if len(unknown) != 1:
                continue
            i = unknown[0]
            prefix = ''.join(readings[c] for c in word[:i])
            suffix = ''.join(readings[c] for c in word[i + 1:])
            if spelling.startswith(prefix) and spelling.endswith(suffix) and len(spelling) > len(prefix) + len(suffix):
                part = spelling[len(prefix):len(spelling) - len(suffix)]
                extra.setdefault(word[i], collections.Counter())[part] += 1
        readings.update({c: values.most_common(1)[0][0] for c, values in extra.items()})
    return readings


def encode(path):
    zh = path.stem == 'zh'
    pairs = path.stem.endswith('-pairs')
    lines = path.read_text(encoding="utf-8").splitlines()
    header = lines.pop(0) if zh else ''
    rows = [line.split('\t') for line in lines]
    text = ['\t'.join(row[:2]) if pairs else row[0] for row in rows]
    alphabet = ''.join(c for c, n in collections.Counter(''.join(text)).most_common())
    codes = {c: varint(i+1) for i, c in enumerate(alphabet)}
    out = bytearray(struct.pack('>iB', len(rows), 2 if zh else int(pairs)) + utf(alphabet))
    if zh:
        by_char = pronunciations(rows)
        out += utf(header)
        for c in alphabet:
            out += utf(by_char.get(c, ''))
    previous = 0
    for i, row in enumerate(rows):
        value = int(row[2 if pairs else 1])
        out += varint(value if i == 0 or pairs else previous - value)
        previous = value
    for word, row in zip(text, rows):
        for c in word:
            out += codes[c]
        out.append(0)
        if zh:
            predicted = ''.join(by_char.get(c, '') for c in word)
            out += utf('' if row[2] == predicted else row[2])
    return out


if __name__ == '__main__':
    source, target = map(Path, sys.argv[1:])
    target.mkdir(exist_ok=True, parents=True)
    paths = sorted(source.glob('*.tsv'))
    required = {'en', 'ru', 'zh', 'hi', 'ar', 'fa', 'en-pairs', 'ru-pairs'}
    if {p.stem for p in paths} != required:
        raise ValueError("Check the gesture dictionary set")
    for path in paths:
        (target / (path.stem + '.gld')).write_bytes(encode(path))
