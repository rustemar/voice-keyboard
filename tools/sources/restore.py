#!/usr/bin/env python3
"""Restore only the dependency sources named by this version of Voice Keyboard."""
import argparse
import csv
import hashlib
from pathlib import Path
import os
import re
import shutil
import tempfile
import urllib.request
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
CACHE = Path(os.environ.get("XDG_CACHE_HOME", Path.home() / ".cache")) / "voice-keyboard/sources"
ROOTS = ("native-sources/archives/", "build/local-asr/", "licenses/", "third-party-sources/")


def rows(path):
    with path.open(encoding="utf-8", newline="") as stream:
        return list(csv.DictReader(stream, delimiter="\t"))


def require(ok, message):
    if not ok:
        raise ValueError(message)


def verify(path, expected):
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    require(digest.hexdigest() == expected, f"SHA-256 mismatch: {path}")


def source(bundle, cache, offline):
    sha = bundle["sha256"]
    url = bundle["url"]
    require(url.startswith("https://") and re.fullmatch("[0-9a-f]{64}", sha), "Invalid bundle")
    path = cache / sha
    if not path.exists():
        require(not offline, f"Missing cached bundle: {sha} ({url})")
        cache.mkdir(parents=True, exist_ok=True)
        print(f"Downloading {url}", flush=True)
        with tempfile.TemporaryDirectory(dir=cache) as tmp:
            partial = Path(tmp) / sha
            with urllib.request.urlopen(url, timeout=90) as response, partial.open("wb") as stream:
                shutil.copyfileobj(response, stream)
            verify(partial, sha)
            partial.replace(path)
    else:
        verify(path, sha)
    return path


def restore(root, cache, offline=False, manifests=HERE):
    bundles = rows(manifests / "bundles.tsv")
    files = rows(manifests / "files.tsv")
    ids = {b["id"] for b in bundles}
    require(files and len(ids) == len(bundles) and ids == {f["bundle"] for f in files},
            "Missing or duplicate bundle")
    seen = set()
    root = root.resolve()
    for entry in files:
        name = entry["path"]
        target = root / name
        require(name.startswith(ROOTS) and name not in seen and target.resolve() == target
                and target.relative_to(root).as_posix() == name and ".." not in target.parts,
                f"Unsafe or duplicate destination: {name}")
        seen.add(name)
        if target.exists():
            verify(target, entry["sha256"])
    with tempfile.TemporaryDirectory(dir=root) as tmp:
        staged = Path(tmp)
        for bundle in bundles:
            needed = [f for f in files if f["bundle"] == bundle["id"] and not (root / f["path"]).exists()]
            if not needed:
                continue
            with zipfile.ZipFile(source(bundle, cache, offline)) as archive:
                for entry in needed:
                    name = entry["path"]
                    member = archive.getinfo(bundle["prefix"] + "/" + name)
                    require(member.file_size == int(entry["bytes"]), f"Unexpected length: {name}")
                    target = staged / name
                    target.parent.mkdir(parents=True, exist_ok=True)
                    with archive.open(member) as stream, target.open("xb") as output:
                        shutil.copyfileobj(stream, output)
                    verify(target, entry["sha256"])
        for name in sorted(seen):
            if (staged / name).is_file():
                dest = root / name
                dest.parent.mkdir(parents=True, exist_ok=True)
                # Refuse to overwrite any file created concurrently.
                os.link(staged / name, dest)
    print(f"Verified {len(seen)} dependency files in {root}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--offline", action="store_true", help="Use only verified cached ZIPs and existing files")
    parser.add_argument("--cache", type=Path, default=CACHE, help="Cache ZIPs by SHA-256 outside the checkout")
    args = parser.parse_args()
    restore(ROOT, args.cache, args.offline)
