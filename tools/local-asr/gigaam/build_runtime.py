#!/usr/bin/env python3
"""Build a CPU-only ARM64 runtime for the private GigaAM, Parakeet, Nano and Silero preview."""

import argparse
import os
from pathlib import Path
import sys
import time
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(ROOT / "tools/onnxruntime"))
import build as ort

ABI = "arm64-v8a"
NDK = "29.0.14206865"
OPS = HERE / "required_operators.config"
OPS_SHA = "4418df75a7d5ae0591dd182f119d03fb84a58b67956e462e5e7a7e9a74731cd8"
PROTOC_SHA = "e6a75cf6660945fbfec0d321808442ce3649cd7820079eece1098c881b315f55"


def package(template, output, release, source, ndk, lock):
    ort.require_hash(template, lock["template"]["sha256"])
    with zipfile.ZipFile(template) as archive:
        entries = {item.filename: archive.read(item) for item in archive.infolist()
                   if not item.is_dir() and not item.filename.startswith("jni/")}
    for name in ("LICENSE", "ThirdPartyNotices.txt"):
        entries[f"assets/third_party/onnxruntime-reduced-{name}"] = (source / name).read_bytes()
    strip = ndk / "toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
    for name in ("libonnxruntime.so", "libonnxruntime4j_jni.so"):
        target = release / (name + ".stripped")
        ort.run([strip, "--strip-unneeded", release / name, "-o", target])
        ort.elf_alignment(target, ABI)
        entries[f"jni/{ABI}/{name}"] = target.read_bytes()
    output.parent.mkdir(parents=True, exist_ok=True)
    temporary = output.with_suffix(".aar.partial")
    timestamp = time.gmtime(lock["source_date_epoch"])[:6]
    with zipfile.ZipFile(temporary, "w") as archive:
        for name in sorted(entries):
            archive.writestr(zipfile.ZipInfo(name, timestamp), entries[name])
    temporary.replace(output)
    print(ort.digest(output), output)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--work-dir", type=Path, required=True)
    parser.add_argument("--tools-dir", type=Path, default=ort.DEFAULT_TOOLS)
    parser.add_argument("--template-aar", type=Path, required=True)
    parser.add_argument("--protoc", type=Path, help="Optional pinned host binary from Maven Central")
    parser.add_argument("--output", type=Path, default=ROOT / "build/local-asr/onnxruntime-arm64.aar")
    parser.add_argument("--jobs", type=int, default=3)
    args = parser.parse_args()
    args.work_dir = args.work_dir.resolve()
    args.tools_dir = args.tools_dir.resolve()
    args.model = ROOT / "app/src/main/assets/silero_vad.ort"
    sdk = Path(os.environ["ANDROID_HOME"]).resolve()
    ndk = sdk / "ndk" / NDK
    lock = ort.read_lock()
    ort.check_prepared(args, lock)
    ort.require_hash(args.template_aar, lock["template"]["sha256"])
    ort.require_hash(OPS, OPS_SHA)
    toolchain = ort.ndk_fingerprint(ndk, NDK)
    cmake, env = ort.tools_environment(args, lock)
    if args.protoc:
        protoc = args.protoc.resolve()
        ort.require_hash(protoc, PROTOC_SHA)
    else:
        protoc = ort.build_protoc(args, lock, cmake, env)
    headers = ort.generate_headers(args, env)
    source = args.work_dir / "source/onnxruntime"
    # Keep the API 29 preview objects separate from the API 24 release build.
    out = args.work_dir / "build/combined"
    ort.prepare_native_build_tree(out, dict(identity=ort.identity(lock), ndk=toolchain,
                                           recipe=ort.digest(Path(__file__)), operators=OPS_SHA,
                                           protoc=ort.digest(protoc)))
    maps = f"-ffile-prefix-map={args.work_dir}=/build/voice-runtime -ffile-prefix-map={ndk}=/opt/android-ndk-r29"
    defines = ["CMAKE_CXX_SCAN_FOR_MODULES=OFF", "onnxruntime_BUILD_UNIT_TESTS=OFF",
               "CMAKE_DISABLE_FIND_PACKAGE_Git=ON", "CMAKE_SHARED_LINKER_FLAGS=-Wl,-z,max-page-size=16384,--icf=safe",
               "CMAKE_EXE_LINKER_FLAGS=-Wl,-z,max-page-size=16384", f"CMAKE_C_FLAGS={maps}",
               f"CMAKE_CXX_FLAGS={maps}", "CMAKE_CXX_FLAGS_RELEASE=-Os -DNDEBUG",
               "CMAKE_C_FLAGS_RELEASE=-Os -DNDEBUG", f"VOICE_JNI_HEADERS={headers}",
               *ort.dependency_defines(args, lock)]
    # Retain the ONNX reader for the original pinned GigaAM exports.
    ort.run([env["VOICE_RUNTIME_PYTHON"], source / "tools/ci_build/build.py",
             "--config", "Release", "--build_dir", out, "--update", "--skip_tests",
             "--parallel", str(args.jobs), "--skip_submodule_sync", "--cmake_generator", "Ninja",
             "--cmake_path", cmake, "--android", "--android_sdk_path", sdk, "--android_ndk_path", ndk,
             "--android_abi", ABI, "--android_api", "29", "--build_shared_lib", "--build_java",
             "--enable_lto", "--disable_ml_ops", "--include_ops_by_config", OPS,
             "--path_to_protoc_exe", protoc, "--cmake_extra_defines", *defines], env=env)
    release = out / "Release"
    ort.run(["ninja", "-C", release, "-j", str(args.jobs), "onnxruntime4j_jni"], env=env)
    package(args.template_aar, args.output, release, source, ndk, lock)


if __name__ == "__main__":
    main()
