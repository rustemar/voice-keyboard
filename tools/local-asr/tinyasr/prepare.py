#!/usr/bin/env python3
"""Verify the TinyASR sources."""
from concurrent.futures import ThreadPoolExecutor
from hashlib import sha256
from pathlib import Path
import subprocess

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
OUT = ROOT / "build/local-asr/tinyasr"
REVISION = "39021c5372df3d311c9968583c60331e03ab097b"


def fetch(line):
    # The complete repository archive also includes more than 1 GB of unrelated models.
    digest, name = line.split()
    dest = OUT / "source" / name
    if not dest.is_file():
        dest.parent.mkdir(parents=True, exist_ok=True)
        url = f"https://raw.githubusercontent.com/dkaraush/tinyasr/{REVISION}/{name}"
        data = subprocess.check_output(["curl", "-fsSL", "--retry", "3", url])
        if sha256(data).hexdigest() != digest:
            raise ValueError(f"TinyASR download mismatch for {name}")
        dest.write_bytes(data)
    if sha256(dest.read_bytes()).hexdigest() != digest:
        raise ValueError(f"TinyASR cached source mismatch for {name}")


if __name__ == "__main__":
    with ThreadPoolExecutor(max_workers=5) as pool:
        list(pool.map(fetch, (HERE / "sources.sha256").read_text().splitlines()))
