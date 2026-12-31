#!/usr/bin/env bash
# Linux x86_64, Android API 29+, NDK r29, Python 3, Rust (tested with 1.101.0).
# rustup target add aarch64-linux-android x86_64-linux-android
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
root="$(cd "$here/../../.." && pwd)"
work="$root/build/local-asr/tinyasr"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$sdk" && -f "$root/local.properties" ]]; then
    sdk="$(sed -n 's/^sdk.dir=//p' "$root/local.properties")"
fi
tools="$sdk/ndk/29.0.14206865/toolchains/llvm/prebuilt/linux-x86_64/bin"
python3 "$here/prepare.py"
echo "ec9f63396528f6cdd334b81620dc48c1bb9c0f6d0d1329cf3667b066a64d719b  $here/tinylid.h" | sha256sum --check
echo "fd4535843d26625a3267b5ca269e145007c62188da718672930bb409653e64bc  $root/app/src/localPreview/assets/tinylid.bin" | sha256sum --check
cmp "$work/source/LICENSE" "$root/app/src/localPreview/assets/third_party/tinyasr-LICENSE.txt"

# Leave the verified dependency archive inputs intact across repeated builds.
rm -rf "$work/patched"
cp -R "$work/source" "$work/patched"
patch --batch --fuzz=0 -p1 -d "$work/patched" < "$here/keep-speech-onset.patch"
patch --batch --fuzz=0 -p1 -d "$work/patched" < "$here/live-commits.patch"
patch --batch --fuzz=0 -p1 -d "$work/patched" < "$here/zapformer-preview.patch"

abis=(arm64-v8a)
if [[ "${ARM64_ONLY:-false}" != true ]]; then abis+=(x86_64); fi
for abi in "${abis[@]}"; do
    case "$abi" in
        x86_64) target=x86_64-linux-android ;;
        arm64-v8a) target=aarch64-linux-android ;;
    esac
    CARGO_PROFILE_RELEASE_LTO=fat RUSTFLAGS="-C relocation-model=pic --remap-path-prefix=$work=." \
        cargo build --manifest-path "$work/patched/Cargo.toml" --target-dir "$work/target" \
        --offline --release --features c-api --target "$target"
    dest="$root/build/local-asr/jniLibs/$abi"
    mkdir -p "$dest"
    library="$work/target/$target/libvktinyasr.so"
    "$tools/${target}29-clang++" -std=c++17 "-ffile-prefix-map=$root=." -Oz -fPIC -shared -static-libstdc++ \
        -ffunction-sections -fdata-sections -fvisibility=hidden -fvisibility-inlines-hidden \
        -Wl,-z,max-page-size=16384,--exclude-libs,ALL,--gc-sections,--icf=safe,--no-undefined,-soname,libvktinyasr.so \
        -I"$work/source/include" "$here/bridge.cpp" "$work/target/$target/release/libtinyasr.a" \
        -lz -llog -ldl -lm -o "$library"
    "$tools/llvm-strip" --strip-unneeded "$library"
    "$tools/llvm-readelf" -lW "$library" | awk '$1 == "LOAD" {count++; if ($NF != "0x4000") exit 1} END {if (!count) exit 1}'
    symbols="$("$tools/llvm-nm" -D --defined-only "$library" | awk '{print $NF}')"
    for method in Decode Detect Cancel Open Push Close; do
        grep -Fx "Java_com_tyraen_voicekeyboard_local_TinyAsrEngine_native$method" <<< "$symbols"
    done
    cp "$library" "$dest/"
    sha256sum "$dest/libvktinyasr.so"
done
