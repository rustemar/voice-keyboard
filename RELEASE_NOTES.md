v2.0.0 — Offline dictation and gesture typing

You can now dictate without an internet connection or API key. On a phone running 64-bit ARM Android 10 or later, open Run setup wizard, choose On this phone and download or import a speech model. Try TinyASR, GigaAM, Parakeet or Whisper. Models are separate from the APK.

- Slide across the letter keys to type in English, Russian, Arabic, Hindi or Simplified Chinese (Pinyin). This works offline in both dictation modes on Android 7.0+.
- Keep using your speech provider or your own server on Android 7.0+. Translation and other remote text editing require server mode. To let other apps request voice input, verify your server connection and turn on Let apps start dictation.
- On compatible phones, check the phone or cloud icon before recording. New on-device recordings stay local, even on failure. Earlier server recordings can still upload or retry after you switch.

**Upgrading** — Install over your current copy to keep your data. Upgrading from 1.21.0 keeps your configured server selected. Updating from 2.0.0-alpha.3 on the same supported phone keeps your mode and installed models. Stable builds skip previews and honor your earlier choice about automatic GitHub checks. You still confirm each installation.

**Download and source**

[VoiceKeyboard.apk](https://github.com/rustemar/voice-keyboard/releases/download/v2.0.0/VoiceKeyboard.apk) · [2.0.0 application source](https://github.com/rustemar/voice-keyboard/archive/refs/tags/v2.0.0.zip) · [Shared dependency archive](https://github.com/rustemar/voice-keyboard/releases/download/preview-2.0.0-alpha.3/VoiceKeyboard-2.0.0-alpha.3-source.zip) · [Build instructions](https://github.com/rustemar/voice-keyboard/blob/v2.0.0/SOURCE.md)

For the APK’s SHA-256, see the `digest` field for `VoiceKeyboard.apk` in [GitHub’s release metadata](https://api.github.com/repos/rustemar/voice-keyboard/releases/tags/v2.0.0). The build uses only 128 unchanged dependency files from the alpha.3 archive. All app code comes from v2.0.0. The combined APK is distributed under GPLv3. The original Voice Keyboard source remains available under MIT.
