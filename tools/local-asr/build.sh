#!/usr/bin/env bash
# Build the Whisper JNI library for release and localPreview on Linux x86_64.
# Tested with CMake 3.31.6 and Ninja 1.11.1.4 on PATH.
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
out="$root/build/local-asr"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$sdk" && -f "$root/local.properties" ]]; then
    sdk="$(sed -n 's/^sdk.dir=//p' "$root/local.properties")"
fi
ndk="$sdk/ndk/29.0.14206865"
tools="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
[[ -x "$tools/llvm-strip" ]] || { echo "Install Android NDK 29.0.14206865 under $sdk" >&2; exit 1; }
version=1.9.6
sha256=7ab15dc88022d2425ad94dcffd8abbf1b6d7018089b4e48d6b40780738e0b445
archive="$out/whisper-v$version.tar.gz"
source_dir="$out/whisper.cpp-$version"
mkdir -p "$out"
if [[ ! -f "$archive" ]]; then
    curl -fsSL --retry 3 "https://codeload.github.com/ggml-org/whisper.cpp/tar.gz/refs/tags/v$version" -o "$archive.part"
    echo "$sha256  $archive.part" | sha256sum --check
    mv "$archive.part" "$archive"
fi
echo "$sha256  $archive" | sha256sum --check
tar -xzf "$archive" -C "$out"
cmp "$source_dir/LICENSE" "$root/app/src/localPreview/assets/third_party/whisper.cpp-LICENSE.txt"

abis=(arm64-v8a)
if [[ "${ARM64_ONLY:-false}" != true ]]; then abis+=(x86_64); fi
for abi in "${abis[@]}"; do
    dest="$out/jniLibs/$abi"
    mkdir -p "$dest"
    cmake -S "$root/tools/local-asr" -B "$out/$abi" -G Ninja \
        -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
        -DCMAKE_BUILD_TYPE=Release -DANDROID_ABI="$abi" -DANDROID_PLATFORM=android-24 \
        -DANDROID_STL=c++_static -DWHISPER_SOURCE="$source_dir"
    cmake --build "$out/$abi" --parallel "${JOBS:-3}" --target vkwhisper
    library="$dest/libvkwhisper.so"
    "$tools/llvm-strip" --strip-unneeded "$out/$abi/libvkwhisper.so" -o "$library"
    "$tools/llvm-readelf" -lW "$library" | awk '$1 == "LOAD" {count++; if ($NF != "0x4000") exit 1} END {if (!count) exit 1}'
    symbols="$("$tools/llvm-nm" -D --defined-only "$library" | awk '{print $NF}')"
    for method in Load Decode Cancel Release; do
        grep -Fx "Java_com_tyraen_voicekeyboard_local_WhisperEngine_native$method" <<< "$symbols"
    done
    sha256sum "$library"
done
