# GigaAM v4 and ONNX Runtime for Voice Keyboard 2.0.0-alpha.1

The preview runs the [GigaAM v4](https://huggingface.co/ai-sage/GigaAM-v4)
E2E RNN-T head using ONNX Runtime Android on the CPU. Russian
and English share the same vocabulary. This export supports full-utterance
inference and has no language selector. The engine splits recordings over
24 seconds near a low-energy interval and resets the predictor at each split.

The APK contains the GigaAM v4 feature extractor. The four speech model files are
downloaded on request from the [pinned ONNX export by Valeriy-P for Hex RU](https://huggingface.co/Valeriy-P/gigaam-v4-onnx/tree/dcdb6754e76dfc3b108110e6e404dae1a56e1e74).
For offline import, put `encoder.int8.onnx`, `decoder.onnx`, `joint.onnx` and
`vocab.txt` at the root of a ZIP. The model manager verifies each individual
size and digest against `LocalModels.kt`.

## Processing during capture

GigaAM v4 can evaluate complete windows while the microphone is still active.
The original split search examines 160 ms intervals starting from the
latest eligible center, at most 23.92 s, and leaves at least 1 s for
the tail. With 25 s of confirmed PCM from the current offset, the search
range and every score are independent of any future samples. A pause alone
does not trigger a new segment.

The recorder signals complete writes through a conflated channel. The worker
reads the private spool separately, advances by the actual cut even for empty
text and releases the engine mutex between windows. The queue retains the
original WAV and can move it to durable storage without waiting for inference.
Once the file is finalized, the decoder checks every boundary and SHA-256
of the corresponding PCM before using an in-memory result. It decodes missing
or mismatched windows normally. Filtering runs once on the combined text.
Retries use only the recording and its original route. Cancellation releases
the worker for that recording. Early processing keeps the audio on the device and
stores partial transcripts only in memory.

## Build the reduced ARM64 runtime

This build keeps the ONNX reader so existing downloads and ZIP imports
remain usable. It reuses the [pinned sources and tools](../../onnxruntime/README.md)
and builds ARM64 objects for API 29 with NDK 29.0.14206865. The preview uses
65 operator and version combinations from 12 graphs for GigaAM v4,
GigaAM Multilingual v2, Parakeet v3, their feature extractors and Silero.

The CPU build of ONNX Runtime 1.24.3 uses `--enable_lto`, `--disable_ml_ops`
and `--include_ops_by_config required_operators.config`. Leave
`--minimal_build` and `--disable_contrib_ops` unset. Loading these exports
requires the ONNX reader and selected contrib kernels including
`DynamicQuantizeLSTM`, `MatMulNBits` and `RotaryEmbedding`. The app uses
`OrtSession.SessionOptions.OptLevel.BASIC_OPT` for GigaAM v4 and the shared
Silero ONNX model to avoid unsupported graph fusions.

Run the [native engine builds](../README.md#building-locally) first. Use
the same shell at the repository root with `ANDROID_HOME` set. The commands
below use the ONNX Runtime source cache in
`VoiceKeyboard-2.0.0-alpha.1-source.zip` if present. A Git checkout uses
the default cache and downloads missing inputs. Preparation checks each
archive against [source-lock.json](../../onnxruntime/source-lock.json).
Keep `native-sources/archives/` outside the work directory.

```bash
set -euo pipefail
work=build/local-asr/ort-source
prepare_args=()
runtime_args=()
if [[ -d native-sources/archives ]]; then
    prepare_args=("-PspeechRuntimeToolsDir=$PWD/native-sources")
    runtime_args=(--tools-dir native-sources)
fi
./gradlew prepareSpeechRuntime -PspeechRuntimeWorkDir="$work" "${prepare_args[@]}"

maven=https://repo.maven.apache.org/maven2
curl -fsSL "$maven/com/microsoft/onnxruntime/onnxruntime-android/1.24.3/onnxruntime-android-1.24.3.aar" -o "$work/template.aar"
curl -fsSL "$maven/com/google/protobuf/protoc/3.21.12/protoc-3.21.12-linux-x86_64.exe" -o "$work/protoc"
chmod +x "$work/protoc"
python3 tools/local-asr/gigaam/build_runtime.py \
    --work-dir "$work" "${runtime_args[@]}" \
    --template-aar "$work/template.aar" --protoc "$work/protoc"

./gradlew -PlocalPreviewArm64=true \
    -PlocalPreviewRuntimeAar=build/local-asr/onnxruntime-arm64.aar \
    :app:testDebugUnitTest :app:testLocalPreviewUnitTest :app:assembleLocalPreview
```

The script verifies both Maven downloads. To compile the host protobuf
compiler from the pinned sources, skip the `protoc` download and `chmod`
and omit `--protoc "$work/protoc"`. To limit native build parallelism,
add `--jobs 2` to the Python command. The AAR contains the Java API from
the template, both source-built ARM64 libraries and the upstream notices.
The unsigned APK is `app/build/outputs/apk/localPreview/VoiceKeyboard.apk`.
The operator audit and extractor checks below are optional for a rebuild.

## Audit the operator profile

Use Python 3.11 with `onnxruntime==1.24.3` and local copies of the pinned
exports. Run from the repository root. The first command checks the three
GigaAM v4 networks, both bundled feature extractors and Silero. The second
checks all twelve graphs.

```sh
checker=tools/local-asr/gigaam/check_operators.py
python3 "$checker" /path/to/gigaam-v4
python3 "$checker" /path/to/gigaam-v4 \
  --multi /path/to/gigamulti \
  --parakeet /path/to/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8
```

Each optional directory adds three graphs. Keep external weights beside
their encoders with the original filenames.

| Option | Export | Files for the audit |
| --- | --- | --- |
| `--multi` | GigaAM Multilingual v2 INT4 | `nemo128.onnx`, `encoder-model.onnx`, `encoder-model.onnx.data`, `decoder_joint-model.onnx` |
| `--parakeet` | Parakeet TDT 0.6B v3 INT8 | `encoder.int8.onnx`, `decoder.int8.onnx`, `joiner.int8.onnx` |

Before opening the first session, the checker verifies the SHA-256 of
every selected graph and the external weights for GigaAM Multilingual v2 when
selected. The pinned Parakeet export embeds its weights. The checker
converts one graph at a time to temporary ORT format
using `CPUExecutionProvider` and `ORT_DISABLE_ALL` to inventory the original
operators. For 6 or 9 graphs, every required domain, operator and version
must be in `required_operators.config`. With all 12 graphs, the union must
match exactly. After a profile change, test session creation and inference
on ARM64 with the runtime and optimization levels used by the app.

## Verify the bundled feature extractors

Run from the repository root on Linux with curl and unzip. The comparison
reads the original graph from the [onnx-asr 0.13.0 wheel](https://pypi.org/project/onnx-asr/0.13.0/)
without installing or executing the package.

```sh
(
    set -eu
    wheel=$(mktemp)
    trap 'rm -f "$wheel"' EXIT
    curl -fsSL https://files.pythonhosted.org/packages/b4/80/ae4dee0244d9053631764e3ee52493432c54e181fd37d777951329f39c30/onnx_asr-0.13.0-py3-none-any.whl -o "$wheel"
    echo "086b6b8caf6986e23d80a992dec4066e4427df315345a0bb0f342002861141cd  $wheel" | sha256sum --check
    unzip -p "$wheel" onnx_asr/preprocessors/data/gigaam_v4.onnx |
        cmp - app/src/localPreview/resources/gigaam_v4.onnx
    unzip -p "$wheel" onnx_asr/preprocessors/data/nemo128.onnx |
        cmp - app/src/localPreview/resources/parakeet_v3.onnx
)
```

The [Hex RU synthetic fixtures](https://github.com/pecherskiy-v/hex/tree/5212589a10e16e5a9f05751cf0d0570ce6b076aa/tests/fixtures/gigaam-dev)
include the stock decoder's expected transcripts. They test implementation
parity. Measure recognition quality separately against human transcripts.
