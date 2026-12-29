v2.1.0 — Transcribe 2.0 Nano for offline dictation

You can now use **Transcribe 2.0 Nano** on Android 10 or later with 64-bit ARM. One optional 489 MB download covers English, German, Spanish, French, Italian, Polish, Portuguese, Greek, Japanese, Korean, Chinese and Arabic. Nano detects the spoken language on your phone.

- Open **On-device models**, choose a language and select **Transcribe 2.0 Nano**. You can reuse the same download across all 12 languages.
- For longer dictations, Nano can start transcribing in the background after 25 seconds. The keyboard looks for quiet moments to split the recording and inserts the text when you stop. You can change **Transcribe while recording** for Nano and GigaAM v4.
- Before you speak, the voice panel shows the active local model or speech provider. For a custom server, it hides the address and shows **Custom server**.

**Upgrading** — Install over your current copy. Your dictation mode, installed models and saved connections stay in place. Earlier server recordings can still upload or retry after a switch to offline dictation.

**Download and source**

[VoiceKeyboard.apk](https://github.com/rustemar/voice-keyboard/releases/download/v2.1.0/VoiceKeyboard.apk) · [2.1.0 application source](https://github.com/rustemar/voice-keyboard/archive/refs/tags/v2.1.0.zip) · [Shared dependency archive](https://github.com/rustemar/voice-keyboard/releases/download/preview-2.0.0-alpha.3/VoiceKeyboard-2.0.0-alpha.3-source.zip) · [Build instructions](https://github.com/rustemar/voice-keyboard/blob/v2.1.0/SOURCE.md)

For the APK’s SHA-256, see the `digest` field for `VoiceKeyboard.apk` in [GitHub’s release metadata](https://api.github.com/repos/rustemar/voice-keyboard/releases/tags/v2.1.0). The build uses only 128 unchanged dependency files from the alpha.3 archive. All app code comes from v2.1.0. The combined APK is distributed under GPLv3. The original Voice Keyboard source remains available under MIT.

Thanks to @Xcc313r4n7 for suggesting Transcribe 2.0 Nano in [#29](https://github.com/rustemar/voice-keyboard/issues/29)! Your idea gave users another option for offline dictation in 12 languages in this release.
