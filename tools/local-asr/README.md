# Voice Keyboard 2.0.0-alpha.3 · On-device dictation

The `localPreview` variant combines offline dictation, speech servers,
optional server-side text editing and [gesture typing](../glide/README.md).
The preview APK requires Android 10 (API 29) or later and 64-bit ARM. It
omits the Android recognition service for other apps. **Check for updates**
on the main settings screen checks GitHub Releases manually for newer
2.0.0 previews and stable versions from 2.0.0 onward.

**Check the dictation mode before recording.** The preview uses the same
`com.tyraen.voicekeyboard` package and version code 92 as 1.21.0.
Installing it over a matching signed copy keeps your data and preserves
a configured active server. To set up offline dictation, choose **On this
phone** and finish setup. On the voice keyboard, tap the phone or cloud
icon and choose a mode. Once you have a selected model and a verified
server, you can also switch modes in one tap on the main settings screen.
Downloading a model alone leaves server mode active if you were using a server.

New on-device recordings stay local, including when a model fails.
Earlier server recordings can still upload or retry after a mode change.
Finish or discard pending local recordings before returning to 1.21.0,
which uses server dictation. See the [preview notes](../../PREVIEW.md)
and [privacy policy](../../PRIVACY.md#on-device-dictation).

## Building locally

Extract `source.tar.gz` from the [signed-preview artifact](../../PREVIEW.md#before-you-install)
or check out the commit shown in the matching GitHub Actions run on
`test-builds/keyboard-2-preview`. Run the commands from the directory
containing `gradlew`. The source archive includes the whisper.cpp archive
in `build/local-asr/` and the TinyASR source tree in
`build/local-asr/tinyasr/source/`. The build downloads missing inputs,
including pinned ONNX Runtime sources for the reduced runtime. Gradle,
Maven, Rust and Android tools may still need network access.

Use Linux x86-64, Bash, JDK 17, Android SDK Platform 34, Build Tools
34.0.0 and NDK 29.0.14206865. Set `ANDROID_HOME` to the SDK root.
Put Python 3.11 with venv support, curl, tar, patch, a host C/C++ toolchain,
CMake 3.31.6, Ninja 1.11.1.4, rustup and Cargo on `PATH`.

```bash
set -euo pipefail
chmod +x gradlew
rustup toolchain install 1.101.0 --profile minimal
export RUSTUP_TOOLCHAIN=1.101.0
rustup target add aarch64-linux-android
ARM64_ONLY=true bash tools/local-asr/build.sh
ARM64_ONLY=true bash tools/local-asr/tinyasr/build.sh
```

The scripts verify [whisper.cpp v1.9.6](https://github.com/ggml-org/whisper.cpp/releases/tag/v1.9.6)
and [TinyASR source hashes](tinyasr/sources.sha256) for
[revision 39021c5](https://github.com/dkaraush/tinyasr/tree/39021c5372df3d311c9968583c60331e03ab097b).
They compile both JNI libraries, check their exported methods and verify
16 KB ELF load alignment. The app shares one Silero VAD model between
TinyASR and pause detection.

**For the release configuration**, continue with the
[reduced ARM64 runtime build](gigaam/README.md#build-the-reduced-arm64-runtime).
It compiles ONNX Runtime 1.24.3 from pinned sources, runs the unit tests
and assembles the APK. The ordinary release's `-PspeechRuntimeAar` selects
a Silero-only runtime that cannot run the preview models.

For a faster development build with the full Microsoft runtime, use
the following command after the native builds.

```bash
./gradlew -PlocalPreviewArm64=true \
    :app:testDebugUnitTest :app:testLocalPreviewUnitTest :app:assembleLocalPreview
```

For an x86-64 emulator, add `rustup target add x86_64-linux-android`,
run both scripts without `ARM64_ONLY=true` and omit `-PlocalPreviewArm64=true`
from the full-runtime command. If you remove `build/local-asr`, repeat
the native builds and rebuild the reduced runtime if using it. To reuse
the source archive's cached files after cleaning, extract them again.

The output at `app/build/outputs/apk/localPreview/VoiceKeyboard.apk` is
**unsigned**. Sign your own build before installation. Android requires
the same signing certificate for an in-place update. Use a separate test
device or emulator for a different signing key. Uninstalling the app
erases its settings, models, saved texts and pending recordings.

The combined preview APK with TinyASR is distributed under
[GPLv3](../../COPYING). The original Voice Keyboard source remains
available under the [MIT license](../../LICENSE). Third-party components
and data retain their own terms. See **Sources and licenses** in the
model manager and the [TinyASR notices](../../app/src/localPreview/assets/third_party/tinyasr-NOTICE.txt).

## Choosing a language

Open **Voice Keyboard**, choose **On this phone**, select a language and
download or import a model. Keep the screen open through verification.
Allow microphone access, enable Voice Keyboard in Android and select it
in the input picker. Complete the wizard, then try the test field.

| Dictation languages | First suggestion |
| --- | --- |
| Russian, English | GigaAM v4 |
| German, Spanish, Italian, Portuguese, Belarusian | GigaAM Multilingual v2 |
| French, Polish | NVIDIA Parakeet v3 |
| Finnish, Turkish, Greek, Hindi, Japanese, Korean, Chinese, Arabic | Telegram TinyASR |

Use **Add language** to browse the 17 languages. TinyASR supports each
one using a single selected language at a time. GigaAM and Parakeet
detect languages automatically within their supported sets. You can
reuse a compatible installed model. **Whisper Base**, **Small** and
**Large v3 Turbo** appear at the end of each language's model list.

Browsing leaves your current selection in place. In on-device mode,
tap the language code beside the microphone to switch saved choices
or hold it to pick a language and model. A newer choice made during
a download takes precedence when the transfer finishes. Each local
recording can last up to ten minutes and retains its model and language
for retries. If you deleted the model, reinstall it before retrying.

## Downloading or importing models

The speech weights are optional. The model manager verifies the size and
SHA-256 of every downloaded or imported file against the pinned catalog.
For a multi-file model, create a ZIP with only the files listed below at
its root. Import single files in their original format.

- [Telegram TinyASR](https://huggingface.co/TelegramMessenger/TinyASR/tree/7a22af6ecb5b28aab96afb92be6b528b079a4d7d/models)
  uses one of 13 `.tzf.gz` packs listed in [TinyCatalog.kt](../../app/src/localPreview/java/com/tyraen/voicekeyboard/local/TinyCatalog.kt).
- [GigaAM v4](gigaam/README.md) (254 MB) uses `encoder.int8.onnx`,
  `decoder.onnx`, `joint.onnx` and `vocab.txt`.
- [GigaAM Multilingual v2](https://huggingface.co/DimQ1/gigaam-multilingual-v2-onnx/tree/d19885baab1ae0bfcbc7a1b6f2772767c29579ef/int4-v2)
  (503 MB) uses `encoder-model.onnx`, `encoder-model.onnx.data`,
  `decoder_joint-model.onnx`, `nemo128.onnx` and `vocab.txt`.
- [NVIDIA Parakeet TDT 0.6B v3](https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/tree/1b9656b62082e659d631466eedad15e7fa75b2e0)
  (672 MB) uses `encoder.int8.onnx`, `decoder.int8.onnx`,
  `joiner.int8.onnx` and `tokens.txt`.
- [Whisper](https://huggingface.co/ggerganov/whisper.cpp/tree/5359861c739e955e79d9a303bcbc70fb988958b1)
  uses `ggml-base-q5_1.bin`, `ggml-small-q5_1.bin` or
  `ggml-large-v3-turbo-q5_0.bin`. See the [model catalog](../../app/src/localPreview/java/com/tyraen/voicekeyboard/local/LocalModels.kt).

## Checking recognition speed

Keep the model screen open after a verified download or import for an
automatic speed test. Use **Test speed** or **Test all installed models**
to repeat measurements. Tests leave the active choice unchanged. Starting
dictation, leaving the screen or cancelling stops the test. The latest
successful measurements stay on your device until you delete the model.

The offline test uses a fixed [Google FLEURS recording](../../app/src/localPreview/assets/third_party/fleurs.txt)
without the microphone or network. Models supporting Russian use the same
8.64-second recording. Compare results for the same clip. The first run
includes loading. The repeat time is the median of three more runs unless
the first repeat takes at least half the clip duration. In that case the
test uses that repeat alone. Each model gets a 60-second timeout. The
speed factor is the clip duration divided by repeat time.

To check accuracy, install at least two models and choose **Compare on
one recording**. Record up to 30 seconds. Each model starts cold and
transcribes the same private WAV. The app discards the sample after the
comparison or cancellation. The selected keyboard model stays unchanged.

## Long GigaAM v4 dictation

**Transcribe while recording** is on by default for GigaAM v4. Dictate
for 45–60 seconds into the test field. Check how much audio was processed
before you stopped and the time until text appeared. Turn the option off
and repeat. The keyboard reads this setting when recording starts.

Each [processing window](gigaam/README.md#processing-during-capture)
needs 25 seconds of audio from the previous cut. Short recordings run
after you stop. Early recognition can increase CPU usage during capture.
Only the complete result is delivered.
