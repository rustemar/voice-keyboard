# Voice Keyboard 2.5.0 · On-device dictation

Server dictation and [gesture typing](../glide/README.md) work on Android 7+.
On-device speech needs Android 10 or later and 64-bit ARM. The keyboard checks
both the running process and the ABI selected for its native libraries.
On other devices the wizard offers your own server or a provider.

**Check the dictation mode before recording.** Installing the signed
update over a matching 1.21.0 installation keeps the configured active server.
To set up offline dictation, choose **On this phone** and finish setup.
The idle voice panel shows the selected model, the primary provider or
**Custom server**. Tap the phone or cloud icon to choose a mode.
Once you have a selected model and verified server, you can also switch modes
on the main settings screen. Downloading a model alone leaves server mode
active if you were using a server.

On-device audio stays on the phone even if recognition fails. By default,
transcripts stay local too. If you [allow text editing](../../README.md#optional-text-provider),
the keyboard shows the recipient before recording and sends the final text
after local replacements with your instruction. If editing fails, you keep
the local transcript. Tap **Stop sending text** on the main screen to turn
editing off.
Earlier server recordings can still upload or retry after a mode change.
See the [upgrade notes](../../PREVIEW.md) and [privacy policy](../../PRIVACY.md#on-device-dictation).

## Building locally

Follow the [complete source and build instructions](../../SOURCE.md).
The release variant includes TinyASR and whisper.cpp for ARM64, compiled
from [verified TinyASR sources](tinyasr/sources.sha256) and
[whisper.cpp v1.9.6](https://github.com/ggml-org/whisper.cpp/releases/tag/v1.9.6).
The TinyASR build applies a [patch](tinyasr/keep-speech-onset.patch) to
a copy of the verified sources. It keeps up to one second of recorded
audio before the detector flags speech, so a late detection can still
include the first words. A second [patch](tinyasr/live-commits.patch)
uses the same incremental full-context decoder for the final words of
a live session. It drains each 4,096-sample block and the last shorter
block before finishing. The causal stream supplies only the temporary
preview. A successful session needs no additional file transcription.
The [Zapformer preview patch](tinyasr/zapformer-preview.patch) keeps
the sliding window aligned with complete encoder chunks and leaves
the lookahead frames for the following chunk.
The native scripts check exported JNI methods and 16 KB ELF load alignment.
The [four-ABI runtime](../onnxruntime/README.md) includes the ONNX reader
on ARM64 and the smaller Silero-only runtime on the other architectures.

To test local models on an x86-64 emulator with Android 10+, install
the additional Rust target and build the test variant with the full
Microsoft runtime. Use the same tools and working directory as above.

```bash
rustup target add x86_64-linux-android
unset ARM64_ONLY
bash tools/local-asr/build.sh
bash tools/local-asr/tinyasr/build.sh
./gradlew :app:testLocalPreviewUnitTest :app:assembleLocalPreview
```

This developer variant omits the Android speech service. Sign it with a
test key and install it on a separate device or emulator. Use
`:app:assembleRelease` for the public APK. The complete program with
TinyASR uses [GPLv3](../../COPYING). See the [component notices](../../app/src/localPreview/assets/third_party/).

## Choosing a language

Open **Voice Keyboard**, choose **On this phone**, select a language and
download or import a model. Keep the screen open through verification.
Allow microphone access, enable Voice Keyboard in Android and select it
in the input picker. Complete the wizard, then try the test field.

Open **Dictation language** or **Add language** to search 75 languages
by name or code. Tap **All languages** to browse the full list. TinyASR
offers two writing systems each for Serbian, Uzbek and Chinese, giving
78 choices in total. Other engines may choose the writing system themselves.
The interface language and typing layout stay independent of dictation.

Regional searches such as `nl-BE`, `de-CH` and `fr-CA` open the supported
language. The result may use a standard written form. For example, a model
may transcribe Swiss German speech as standard German. Compare the same
clip on your phone and check both the words and the processing time.
Whisper remains available for manual selection.

The table shows the usual model order for the 20 interface languages.
For the additional languages and script variants, TinyASR comes first.
Compatible automatic models follow in order of download size.
The first model in each row is the usual suggestion. Setup prefers
compatible models already on your phone. On first launch, it can also
recommend a smaller TinyASR pack based on memory, storage, CPU cores
and partial downloads.

| Dictation languages | Model order before Whisper |
| --- | --- |
| English | GigaAM v4, Parakeet v3, GigaAM Multilingual v2, Nano, TinyASR |
| German, Spanish, Portuguese | GigaAM Multilingual v2, Nano, Parakeet v3, TinyASR |
| French | Parakeet v3, GigaAM Multilingual v2, Nano, TinyASR |
| Italian | GigaAM Multilingual v2, TinyASR, Parakeet v3, Nano |
| Dutch | TinyASR, Nano, GigaAM Multilingual v2, Parakeet v3 |
| Polish | Nano, Parakeet v3, GigaAM Multilingual v2, TinyASR |
| Greek | Nano, TinyASR, Parakeet v3 |
| Japanese, Korean, Simplified Chinese, Arabic | Nano, TinyASR |
| Russian | GigaAM v4, TinyASR, GigaAM Multilingual v2, Parakeet v3 |
| Belarusian | GigaAM Multilingual v2, TinyASR |
| Czech, Finnish | TinyASR, Parakeet v3 |
| Turkish, Hindi, Persian | TinyASR |

Some Telegram TinyASR packs support multiple languages. You can add a
shortcut for each language without downloading the pack again.
TinyASR usually uses one language per recording. GigaAM, NVIDIA Parakeet
and Nano automatically detect the spoken language within their supported
sets. Compatible Whisper models appear last. **Whisper Base** and
**Small** cover 69 catalog languages. **Large v3 Turbo** also supports
Cantonese. You can return to saved Whisper automatic detection from
the language picker.

Browsing leaves your current selection in place. In on-device mode,
tap the language code beside the microphone to switch saved choices
or hold it to pick a language and model. A newer choice made during
a download takes precedence when the transfer finishes. Each local
recording can last up to ten minutes and retains its model and language
for retries. If you deleted the model, reinstall it before retrying.

## Detect a TinyASR language for each recording

Start with the language you want TinyASR to use when it is unsure.
Open **Dictation language → Detect for each recording**, select the
other languages you speak and tap **Download and enable**. This downloads
[TinyLID](https://huggingface.co/TelegramMessenger/TinyASR/resolve/7a22af6ecb5b28aab96afb92be6b528b079a4d7d/models/tinylid.bin.gz)
from Hugging Face once (about 4 MB). To set up offline, tap **Import and enable**
and select the original `tinylid.bin.gz` file instead. Once installed,
tap **Save** when you change the list. In advanced settings,
open **On-device models → Switch dictation language**. The option
appears when the installed TinyASR packs cover at least two spoken
languages. For English and Spanish you can use the single EN / ES / IT / PT
pack. For English and Arabic, install an English pack and the Arabic pack.

To dictate in English and Arabic together, select just those two languages.
Pause when you switch languages. After you stop, the keyboard looks for
a change of language between phrases and combines the results into one text.
A short phrase or a switch without a pause can be missed.

The keyboard uses the language and pack you chose for each entry.
Pick one writing system per language. Speech alone cannot tell TinyASR
which script to use. Short phrases and similar languages can be hard to
distinguish. Hold the language key to pick a language yourself or to
return to automatic detection. To remove the automatic shortcut, open
**Detect for each recording** and tap **Turn off**.

Turning detection off keeps TinyLID for later. To remove it, open
**Manage models → Downloaded**, find TinyLID and tap **Delete**.
Your speech packs remain available for manual selection.
If a pending recording still needs language detection, reinstall TinyLID in
**Manage models** and retry. The keyboard never downloads it during dictation.

Silero finds speech in the first four seconds. If the result is uncertain
and there is more audio, the detector examines up to twelve seconds from
the start. After a long initial pause it skips windows of silence until
it finds speech. It compares the scores for the selected languages.
The keyboard keeps the full recording, including the opening words.
For English and Arabic together, it checks the phrases on the phone and
only divides the audio at a pause when confident about both languages.

## Live preview

With a TinyASR pack selected, open **Advanced settings → On-device models**
and turn on **Live preview**. This optional setting can use more battery.

The draft appears on the keyboard when the first words are ready.
It follows new words as you speak. Scroll back to read earlier words
and return to the bottom to follow along again. The draft may change
or lag behind your voice. When you use language detection, the keyboard
waits for a confident match before showing a draft. You may finish
a short recording before any words appear. During English and Arabic
dictation, the draft uses the first language detected until you stop.

Only the final text goes into the app after you stop. If you move
the cursor or switch editors and the keyboard can no longer insert
the text safely, look in **Saved texts**. Cancel to discard the recording.
If live recognition fails, the keyboard can recover the final text
from the recording on your phone.

## Transcribe 2.0 Nano

New in 2.1.0, **Transcribe 2.0 Nano** is an optional 489 MB download
of [Cohere’s speech model](https://huggingface.co/CohereLabs/cohere-transcribe-2.0-nano).
The same files work for 14 languages — English, German, Spanish, French,
Italian, Polish, Portuguese, Greek, Japanese, Korean, Chinese, Arabic,
Dutch and Vietnamese.

Choose a supported language, select **Transcribe 2.0 Nano** and download
or import the model. The language choice acts as a shortcut. Nano detects
the spoken language on your phone. To reuse the download, add another
supported language and select the installed model. For Russian, choose a
compatible model such as GigaAM v4.

## Downloading or importing models

The speech weights are optional. The model manager verifies the size and
SHA-256 of every downloaded or imported file against the pinned catalog.
For a multi-file model, create a ZIP with only the files listed below at
its root. Import single files in their original format.

- [Telegram TinyASR](https://huggingface.co/TelegramMessenger/TinyASR/tree/7a22af6ecb5b28aab96afb92be6b528b079a4d7d/models)
  uses one of 38 `.tzf.gz` packs listed in [TinyCatalog.kt](../../app/src/localPreview/java/com/tyraen/voicekeyboard/local/TinyCatalog.kt).
- [GigaAM v4](gigaam/README.md) (254 MB) uses `encoder.int8.onnx`,
  `decoder.onnx`, `joint.onnx` and `vocab.txt`.
- [GigaAM Multilingual v2](https://huggingface.co/DimQ1/gigaam-multilingual-v2-onnx/tree/d19885baab1ae0bfcbc7a1b6f2772767c29579ef/int4-v2)
  (503 MB) uses `encoder-model.onnx`, `encoder-model.onnx.data`,
  `decoder_joint-model.onnx`, `nemo128.onnx` and `vocab.txt`.
- [NVIDIA Parakeet TDT 0.6B v3](https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/tree/1b9656b62082e659d631466eedad15e7fa75b2e0)
  (672 MB) uses `encoder.int8.onnx`, `decoder.int8.onnx`,
  `joiner.int8.onnx` and `tokens.txt`.
- [Cohere Transcribe 2.0 Nano](https://huggingface.co/istupakov/cohere-transcribe-2.0-nano-onnx/tree/6ce832f4e483165db459b89e41fddb5fa764778f)
  (489 MB) uses `encoder-model.int8.onnx`, `decoder-model.int8.onnx`,
  `config.json` and `vocab.txt`. Include only those four files in the ZIP.
  The APK supplies the feature extractor. See the [model and export licenses](../../app/src/localPreview/assets/third_party/cohere-nano.txt).
- [Whisper](https://huggingface.co/ggerganov/whisper.cpp/tree/5359861c739e955e79d9a303bcbc70fb988958b1)
  uses `ggml-base-q5_1.bin`, `ggml-small-q5_1.bin` or
  `ggml-large-v3-turbo-q5_0.bin`. See the [model catalog](../../app/src/localPreview/java/com/tyraen/voicekeyboard/local/LocalModels.kt).

## Checking recognition speed

Speed tests are available for models with a built-in recording. Keep the
model screen open after a verified download or import to run the test. Open **Manage models** and choose **Downloaded**
(or **Downloads** if a transfer is incomplete). Use **Test speed** or
**Test again** to repeat one measurement, or **Check speed** for all eligible models. Tests leave the active choice unchanged. Starting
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

<a id="long-gigaam-v4-dictation"></a>

## Long dictation with GigaAM v4 and Transcribe 2.0 Nano

**Transcribe while recording** lets either model start work while you speak.
Both models share one setting. It is on by default and keeps your choice when you upgrade.
To test it, enable the option and dictate for 45–60 seconds into the test
field. Check how much audio was processed before you stopped and the time
until text appeared. Turn the option off and repeat. The keyboard reads
this setting when recording starts.

Each [processing window](gigaam/README.md#processing-during-capture)
needs 25 seconds of audio from the previous cut. Short recordings run
after you stop. Early recognition can increase CPU usage during capture.
Only the complete result is delivered.
