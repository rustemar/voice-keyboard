# Gesture typing in Voice Keyboard 2.4.3

The [release build](../../SOURCE.md) includes six offline layouts.
**Slide to type** works in both dictation modes without a microphone,
a speech model or a network connection.

Open **Voice Keyboard**, enable it and select it as your keyboard in
Android. Open an ordinary text field. Tap the keyboard icon to open
letters. To start on letters by default, turn on **Show letter keys first**.
Follow the letters of **hello** or **привет** in one stroke.
The space bar shows the current layout. Hold the layout key to choose
a layout. Tap it to switch between your last two layouts. This pair
survives a restart. Before you form a pair, the key looks for another
layout among your dictation languages, the interface language and English.
If none applies, it opens the list. In Arabic and Persian, long lists of
suggestions start on the right. The best of three short suggestions
stays in the middle.
See [Arabic, Persian, Hindi and Simplified Chinese examples](LANGUAGES.md).

Tap the microphone to open the voice panel. With **Tap microphone to start
recording** enabled in **Keyboard and appearance**, the same tap opens the panel
and starts recording immediately. You can also hold to dictate on the letter keyboard
and release to finish. Check the [recording destination](../../PRIVACY.md#on-device-dictation)
before using the microphone after an upgrade.

- The next gesture inserts a leading space when needed, except in Chinese. Punctuation goes
  directly after the word. A letter tapped after a Russian or English glide
  starts a new word in ordinary text fields. To extend the word instead,
  tap its suggestion first.
- **Capitalize sentences** is on by default for ordinary text. Tap Shift to
  override the next letter or glide. Hold Shift to lock uppercase.
- Tap another suggestion to replace the underlined word. Backspace undoes
  the active gesture, including the space it introduced. This requires an
  editor that supports Android composing text and reports selection updates.
- Cross double letters once. Use е for ё and ь for ъ. Skip apostrophes and
  hyphens. Some words have identical paths. Tap to enter single letters,
  unknown names, or words absent from the bundled lists.
- Password, numeric, terminal and no-suggestions fields keep ordinary taps.
  Gestures need all letter rows to fit. On Hindi or in compact windows use
  **?123** for digits.

## Implementation and data

The decoder runs locally. It normalizes pointer coordinates to key pitches,
narrows the dictionary by endpoints and length, and samples 32 evenly
spaced points along each path. It tolerates a little drift
before lift-off and compares both sharp and rounded turns on a shortlist of
up to 48 words using banded dynamic time warping. Shortened Russian
gestures with a poor initial fit also get a wider cut across corners.

Each word list uses a word and a positive frequency weight separated by a
tab. Chinese rows have a third field with the Pinyin spelling. A group of
homophones occupies one shortlist slot.
The decoder gives log frequency more weight when the path is uncertain or
when the count ratio is especially large. The closest geometric match among
the finalists stays in the three alphabetic suggestions. Rare words may
need a tap. Chinese has a scrollable strip of up to 18 candidates.

For English and Russian, the keyboard asks an eligible editor for up to 26
preceding characters to isolate the previous word. A capped logarithmic
bonus favors common word pairs. In Russian, a tapped one-letter word such
as **в** can help rank the next swipe, as in **в том**. Missing context is allowed.
No gesture, typing history or user dictionary is stored. The keyboard
retains a cache of the last two loaded dictionaries.

The `localPreview` variant packs eight checked-in TSV files from
`app/src/glidePreview/assets/glide` into lossless `.gld` files with
[pack.py](pack.py). The [preview unit tests](../local-asr/README.md#building-locally)
compare all eight decoded files with the originals. The dictionaries keep
their own licenses in both formats. The five frequency lists use CC BY-SA
4.0, the Chinese dictionary uses Apache 2.0 and the word-pair counts come
from a CC0 export with additional Russian entries.

Building the APK requires no dictionary downloads. To regenerate the data,
use Python 3.10 or later with network access from the repository root.

- `python3 tools/glide/build_dictionaries.py` verifies the pinned English,
  Russian, Arabic, Persian and Hindi data. See [the data notice](../../app/src/glidePreview/assets/glide/NOTICE.txt)
  and [the dictionary license](../../app/src/glidePreview/assets/glide/CC-BY-SA-4.0.txt).
- `python3 tools/glide/build_pinyin.py` builds the separate AOSP PinyinIME
  [data and notice](../../app/src/glidePreview/assets/glide/zh-NOTICE.txt).
- `python3 tools/glide/build_context.py /path/to/sentences_CC0.csv` builds
  pair counts from the [CC0-only Tatoeba export](https://downloads.tatoeba.org/exports/).
  It also gives a small set of Russian typing and conversation pairs a
  minimum weight of 4, preserving any higher counts from the export.
  That file changes weekly. Use the recorded snapshot digest or review a
  newer export following the script's instructions.

`GlideDictionaryTest` exercises the English and Russian lists with ideal paths and reproducible
perturbations. It reports first-choice and top-three results separately for
mild noise, less precise common words and less precise rare words. Measure
real-world quality separately on a phone, including short
words, missed turns, repeated letters and words absent from the lists.

## Real-gesture evaluation

The [FUTO swipe-1 dataset](https://huggingface.co/datasets/futo-org/swipe.futo.org)
is a separate MIT-licensed benchmark. It is never packaged with the app.
To replay it from the repository root with Python 3.10+, Kotlin 1.9+ and
JDK 17, use the commands below. Allow about 0.5 GB per split in the ignored
build directory. Develop against `dev` and reserve `test` for evaluation.

```bash
python3 tools/glide/prepare_benchmark.py test
ime=app/src/main/java/com/tyraen/voicekeyboard/feature/ime
kotlinc "$ime/QuickCorrectionLayouts.kt" "$ime/glide/"{GlideDecoder,GlidePairs,GlideSpelling}.kt \
  tools/glide/GlideBenchmark.kt -include-runtime -d build/glide-research/replay.jar
for mode in none reference; do
  java -Xmx750m -jar build/glide-research/replay.jar build/glide-research/test.tsv "$mode"
done
```

The script maps the QWERTY canvas into key pitches and discards movements
shorter than 0.08 pitch, matching the surface filter. It retains alphabetic
targets with optional internal apostrophes or hyphens and at least two
different keys. Report both the total and in-vocabulary denominators.
`reference` supplies the previous prompt token only when aligned. It assumes
the preceding token is correct. Neither mode measures the Android UI or
real-time correction behavior.
