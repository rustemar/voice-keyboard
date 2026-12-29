# Speech runtime build

The release uses ONNX Runtime 1.24.3 on four Android ABIs. ARM64 includes
an ONNX reader for GigaAM, Parakeet, Cohere Transcribe 2.0 Nano and Silero.
The [ARM64 operator audit](../local-asr/gigaam/README.md#audit-the-operator-profile)
covers the pinned graphs, including the quantized speech exports.
The other three ABIs use a minimal CPU build for Silero VAD. Silero
parameters remain float32. All builds keep C++ exceptions, disable
operator type reduction and support 16 KB pages.

`source-lock.json` pins the runtime source archives, upstream patches, build
tools, both Silero assets and the two operator profiles. The ARM64 build
reads `arm64_operators_sha256`. The minimal builds use `operators_sha256`,
which also ties the ORT asset to the Silero profile. The app downloads
optional speech packs separately. The build never needs their weights.
If the Microsoft ONNX Runtime source download fails, preparation retries the same
commit from AMD's fork. The archive from either source must match the pinned
SHA-256 before entering the cache. A checksum mismatch stops preparation immediately.
The generated AAR keeps the Java API and metadata from the matching trusted
Maven Central artifact and replaces its native libraries with source-built ones.
The source trees are checked before compilation. Verified per-ABI cache receipts
bind the recipe, toolchain and native hashes. Changing either operator
profile changes the shared build identity. Use a fresh `speechRuntimeWorkDir`
for both preparation and compilation after a profile change. Packaging
checks that the receipts for all four ABIs match that identity.

Use Linux x86_64, JDK 17, Python 3.10 or newer and Android NDK 29.0.14206865.
`prepareSpeechRuntime` downloads and checks the sources. `buildSpeechRuntime`
then compiles offline, including the host protobuf compiler, and produces
`build/onnxruntime/onnxruntime-reduced.aar`:

```sh
sdkmanager 'ndk;29.0.14206865'
./gradlew prepareSpeechRuntime buildSpeechRuntime
# Follow the full build guide for TinyASR, whisper.cpp and the final APK.
```

For the complete APK, follow the [source build guide](../../SOURCE.md).

Prepared sources and native caches live in `external/onnxruntime`, outside
Gradle's clean directory. Downloaded archives and approved PyPI build tools live
outside the checkout, under `~/.cache/voice-keyboard/onnxruntime`. The initial
native compilation is substantial; subsequent builds reuse verified outputs.
`-PspeechRuntimeNdk=/path/to/ndk` can select the same pinned NDK elsewhere.
Ordinary development builds without `speechRuntimeAar` use the official full
Maven runtime with the same model, preserving the quick Java/Kotlin workflow.
Release CI explicitly builds and selects the reduced AAR.

## Model provenance

The original Silero model is retained at `tools/onnxruntime/models/silero_vad.onnx`
and packaged for ARM64 pause detection and TinyASR. The bundled
`silero_vad.ort` contains the same model serialized with official ONNX Runtime
1.24.3 BASIC optimization. The original source revision and both file hashes
are recorded in the lock and the bundled third-party notice.

`SerializeSileroOrt.java` documents the export. Use the official full
`com.microsoft.onnxruntime:onnxruntime:1.24.3` Java artifact to run it on Linux:

```sh
java -cp /path/to/onnxruntime-1.24.3.jar tools/onnxruntime/SerializeSileroOrt.java \
  tools/onnxruntime/models/silero_vad.onnx /tmp/silero_vad.ort
```

Normal app builds use the committed, hash-checked ORT asset and do not convert
models. The upstream exporter serializes kernel resolver entries from unordered
maps, so repeated exports can have different metadata layouts. The model graph
and weights reproduce identically; the committed asset fixes the exact bytes
used by the app and by reproducible builds.

Sources: [Silero VAD](https://github.com/snakers4/silero-vad),
[ONNX Runtime custom builds](https://onnxruntime.ai/docs/build/custom.html).
Both components are MIT-licensed; their notices are bundled with the app.
