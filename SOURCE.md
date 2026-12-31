# Build Voice Keyboard 2.4.0 from source

The application and its dependencies are available without signing in. For
2.4.0, use these two downloads together.

1. [Application, Gradle wrapper, build scripts, model catalog and notices](https://github.com/rustemar/voice-keyboard/archive/refs/tags/v2.4.0.zip)
   from the exact release tag. Extract this ZIP and open its project directory.
2. [Shared dependency sources](https://github.com/rustemar/voice-keyboard/releases/download/preview-2.0.0-alpha.3/VoiceKeyboard-2.0.0-alpha.3-source.zip)
   with SHA-256 `98a7ca084207298bfce7416b7f28ed455a25c889db40c4737b227dead3bf788e`.
   The command below downloads this file once and caches it by digest. It reads
   only the 128 files listed in [the manifest](tools/sources/files.tsv).
   **Do not unpack this second ZIP over the application.** It also contains
   an older app, which the script ignores.

The application archive includes the TinyASR [speech onset](tools/local-asr/tinyasr/keep-speech-onset.patch),
[live session](tools/local-asr/tinyasr/live-commits.patch) and
[Zapformer preview](tools/local-asr/tinyasr/zapformer-preview.patch) patches.
The build applies all three patches to a copy of the verified dependency sources.

Use Linux x86-64, JDK 17, Android SDK Platform 34, Build Tools 34.0.0,
Android NDK 29.0.14206865, Python 3.10+ with venv, a C/C++ toolchain,
Bash, curl, tar, patch and rustup. Set `ANDROID_HOME` to the SDK root.
Use paths without spaces for the SDK and project so Rust and CMake can map build paths consistently.
From the directory containing `gradlew`, run the following in Bash.

```bash
set -euo pipefail
chmod +x gradlew
python3 tools/sources/restore.py
export ARM64_ONLY=true RUSTUP_TOOLCHAIN=1.101.0
rustup toolchain install "$RUSTUP_TOOLCHAIN" --profile minimal --target aarch64-linux-android
python3 -m venv build/native-tools
source build/native-tools/bin/activate
pip install cmake==3.31.6 ninja==1.11.1.4
bash tools/local-asr/tinyasr/build.sh
bash tools/local-asr/build.sh
deactivate

runtime=build/onnxruntime/onnxruntime-reduced.aar
flags=("-PspeechRuntimeToolsDir=$PWD/native-sources" "-PspeechRuntimeAar=$runtime")
./gradlew :app:clean "${flags[@]}"
./gradlew prepareSpeechRuntime "${flags[@]}"
./gradlew buildSpeechRuntime "${flags[@]}"
./gradlew :app:dependencies --configuration releaseRuntimeClasspath "${flags[@]}" > build/runtime.txt
python3 tools/sources/check.py build/runtime.txt
./gradlew :app:testReleaseUnitTest :app:assembleRelease "${flags[@]}"
python3 tools/verify_speech_apk.py --combined --aar "$runtime" \
    --model app/src/main/assets/silero_vad.ort \
    --apk app/build/outputs/apk/release/VoiceKeyboard.apk
```

Use a fresh checkout for comparisons. The module-specific `:app:clean` above
clears incremental Kotlin output that can change the optimized DEX and
baseline profiles between builds. It leaves the native inputs in the root
`build/` directory intact.

The native build takes time. Gradle, Maven, Python, the SDK and Rust may need
network access. The [runtime build](tools/onnxruntime/README.md) compiles
the host protobuf compiler and four Android architectures from pinned sources.
The release APK uses the same package name on every architecture.
The [dictation engines](tools/local-asr/README.md) run on 64-bit ARM with
Android 10 or later. Server dictation and the keyboard require Android 7.0+.
For the exact build steps used on GitHub, see the [workflow](.github/workflows/build.yml).

The 2.4.0 runtime includes the ARM64 operators for
[Transcribe 2.0 Nano](tools/local-asr/README.md#transcribe-20-nano).
Rebuild the runtime from this checkout when upgrading from 2.0.2.
Nano shares Parakeet’s bundled feature extractor. Building the APK requires
no speech model downloads. The model manager downloads the
[four INT8 package files](tools/local-asr/README.md#downloading-or-importing-models)
on request. The APK includes the [model and export notices](app/src/localPreview/assets/third_party/cohere-nano.txt).

Without developer credentials, the APK is unsigned. Sign a copy with your
own key using Android Build Tools before installing it on a test device.
Android only accepts updates with a matching signing key. Uninstalling an
existing copy deletes its private data. Keep backups secure.

## Reproduce the TinyLID model

The application archive includes the [TinyLID header](tools/local-asr/tinyasr/tinylid.h)
from [TinyASR 39021c5](https://github.com/dkaraush/tinyasr/blob/39021c5372df3d311c9968583c60331e03ab097b/include/tinylid.h).
The shared archive already supplies the Rust implementation in `src/lid/`.
The build checks the header locally. Users can download or import the optional
language detector when they enable automatic language selection. To inspect it,
decompress [tinylid.bin.gz](https://huggingface.co/TelegramMessenger/TinyASR/resolve/7a22af6ecb5b28aab96afb92be6b528b079a4d7d/models/tinylid.bin.gz)
with `gzip -dc`. See the [original weights](https://huggingface.co/TelegramMessenger/TinyASR/tree/7a22af6ecb5b28aab96afb92be6b528b079a4d7d/checkpoints/float32/tinylid)
and [component notice](app/src/localPreview/assets/third_party/tinyasr-NOTICE.txt).

To regenerate the detector from the floating-point checkpoint, put `model.safetensors`
and `config.json` from the original weights link in a directory called `checkpoint`.
This optional check uses Python 3 and NumPy (tested with 3.10 and 2.2.6).
The app builds without the detector weights, the checkpoint or NumPy.
To compare the regenerated weights with the original download, run

```sh
python3 tools/local-asr/tinyasr/export_tinylid.py checkpoint tinylid.bin
gzip -dc tinylid.bin.gz | cmp tinylid.bin -
```

## Inspect or reuse the sources

- Already downloaded the shared dependency archive? Place it under
  `~/.cache/voice-keyboard/sources/` using the SHA-256 above as the filename,
  without an extension, and run `python3 tools/sources/restore.py --offline`.
  Use `--cache DIR` to select another cache. This option only controls source
  restoration. Run it again after Gradle clean removes the engine source cache.
- The [bundle index](tools/sources/bundles.tsv) pins each public URL, ZIP prefix
  and digest. The file manifest pins each destination, size and digest.
  The script refuses mismatches and leaves modified sources in place.
  Restore into a fresh checkout before making local changes.
- TinyASR and whisper.cpp sources go under `build/local-asr/`, Rust library
  notices under `licenses/`, ONNX Runtime and its inputs under
  `native-sources/archives/`. The restored `third-party-sources/INDEX.tsv`
  lists Maven sources. Its saved preview dependency report records their origin.
  The check above compares the **release** dependency graph to that index.
  The optional speech packs use separate downloads and licenses. Their exact
  models, training references and instructions are in the [model guide](tools/local-asr/README.md)
  and [component notices](app/src/localPreview/assets/third_party/).
- The combined program uses [GNU GPL version 3](COPYING). The original
  Voice Keyboard code remains separately available under [MIT](LICENSE).
  Keep each dependency bundle accessible while any release references it.
  For a changed dependency, add a new immutable source ZIP containing only
  the changed paths under its own prefix, then update both manifests and
  the links next to the APK. Preserve the earlier bundles and tags.
