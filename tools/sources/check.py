#!/usr/bin/env python3
"""Stop release packaging if resolved dependencies differ from the source inventory."""
import argparse
import json
from pathlib import Path
import re
from restore import ROOT, HERE, require, rows, verify


def coordinates(report):
    require("BUILD SUCCESSFUL" in report and "FAILED" not in report, "Incomplete dependency report")
    tree = report[report.index("releaseRuntimeClasspath - "):].split("\n\n")[0]
    result = set()
    for line in tree.splitlines()[1:]:
        match = re.search(r"--- ([\w.-]+:[\w.-]+):([\w.-]+)(?: -> ([\w.-]+))?(?: |$)", line)
        require(match, f"Unrecognized dependency: {line}")
        name, requested, resolved = match.groups()
        result.add(f"{name}:{resolved or requested}")
    return result


def check(report):
    inventory = {row["path"]: row["sha256"] for row in rows(HERE / "files.tsv")}
    for path, digest in inventory.items():
        verify(ROOT / path, digest)
    lock = json.loads((ROOT / "tools/onnxruntime/source-lock.json").read_text())
    for source in [lock["onnxruntime"], *lock["sources"]]:
        digest = source["sha256"]
        path = f"native-sources/archives/{digest}-" + source["url"].rsplit("/", 1)[1]
        require(inventory.get(path) == digest, f"Missing runtime source: {path}")
    for line in (ROOT / "tools/local-asr/tinyasr/sources.sha256").read_text().splitlines():
        digest, path = line.split()
        require(inventory.get("build/local-asr/tinyasr/source/" + path) == digest, f"Missing TinyASR input: {path}")
    whisper = [p for p in inventory if p.startswith("build/local-asr/whisper-v")]
    recipe = (ROOT / "tools/local-asr/build.sh").read_text()
    require(len(whisper) == 1 and f"sha256={inventory[whisper[0]]}\n" in recipe, "Review whisper.cpp source")
    resolved = coordinates(report)
    # The AAR comes from a local file and DataStore embeds its protobuf dependency.
    resolved.update([lock["template"]["coordinate"], "com.google.protobuf:protobuf-javalite:3.22.3"])
    index = rows(ROOT / "third-party-sources/INDEX.tsv")
    expected = {entry["coordinate"] for entry in index}
    require(resolved == expected, f"Review dependency sources: {sorted(resolved ^ expected)}")
    for entry in index:
        path = "third-party-sources/" + entry["local_path"]
        require(inventory.get(path) == entry["sha256"], f"Missing dependency: {path}")
    print(f"Verified sources for {len(resolved)} Maven coordinates and the native engines")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", type=Path)
    check(parser.parse_args().report.read_text())
