"""Prepare the public FUTO swipe-1 QWERTY splits for GlideBenchmark, outside the APK."""
import argparse
import hashlib
import json
from pathlib import Path
import re
from urllib.request import urlopen

REVISION = "d71bf5fd7f45b3e7c2ed2d76a21b0dbd3b4ba566"
BASE = f"https://huggingface.co/datasets/futo-org/swipe.futo.org/resolve/{REVISION}"
FILES = {
    "dev": "8d9d34ec1c12f564d02dcb69cf132ba19d45b75632a205af90d3a81290e24972",
    "test": "d4e42e34ced1cae925a5ec94672bdaf48b4532598a1e39d72884f9c7b588721e",
}
OUTPUT = Path(__file__).resolve().parents[2] / "build/glide-research"


def prepare(split: str):
    OUTPUT.mkdir(parents=True, exist_ok=True)
    source = OUTPUT / f"{split}.jsonl"
    if not source.exists():
        with urlopen(f"{BASE}/{source.name}", timeout=120) as response, source.open("wb") as file:
            while chunk := response.read(1024 * 1024):
                file.write(chunk)
    digest = hashlib.sha256()
    with source.open("rb") as file:
        while chunk := file.read(1024 * 1024):
            digest.update(chunk)
    if digest.hexdigest() != FILES[split]:
        raise ValueError(f"{source}: unexpected digest")
    dest = OUTPUT / f"{split}.tsv"
    with source.open(encoding="utf-8") as file, dest.open("w", encoding="utf-8") as out:
        for line in file:
            row = json.loads(line)
            word = row["word"].lower().replace("’", "'")
            if not re.fullmatch("[a-z]+(?:['-][a-z]+)*", word) or len(set(re.sub("[^a-z]", "", word))) < 2:
                continue  # Single physical keys require a tap.
            # Normalized QWERTY canvas, 10 by 3 pitches, origin at the centre of Q.
            points = []
            for p in row["data"]:
                x, y = p["x"] * 10 - .5, p["y"] * 3 - .5
                if not points or (x - points[-1][0])**2 + (y - points[-1][1])**2 >= .0064:
                    points.append((x, y))
            # Optional oracle previous word, only if aligned. Never use the next word.
            previous = ""
            tokens = (row["sentence"] or "").lower().replace("’", "'").split()
            index = row["word_idx"]
            if 0 < index < len(tokens) and tokens[index].strip('",.!?') == word:
                previous = tokens[index - 1]
            print(word, previous, *(f"{x:.5f} {y:.5f}" for x, y in points), sep="\t", file=out)
    print(dest)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("split", choices=FILES)
    prepare(parser.parse_args().split)
