v2.3.2 — Fewer missed short dictations in TinyASR

TinyASR now recognizes some short phrases that previously returned no text. If on-device dictation still comes back empty, the keyboard briefly shows “No text recognized”.

You can tap **Done** to finish quick setup without dictating a test phrase.

Cloud Emoji mode now asks the provider to add at most one emoji when the tone is clear and leave neutral messages unchanged.

**Upgrading** — Install over your current copy. Your downloaded models, language choices and settings stay in place.

**Download and source**

[VoiceKeyboard.apk](https://github.com/rustemar/voice-keyboard/releases/download/v2.3.2/VoiceKeyboard.apk) · [2.3.2 application source](https://github.com/rustemar/voice-keyboard/archive/refs/tags/v2.3.2.zip) · [Shared dependency archive](https://github.com/rustemar/voice-keyboard/releases/download/preview-2.0.0-alpha.3/VoiceKeyboard-2.0.0-alpha.3-source.zip) · [Build instructions](https://github.com/rustemar/voice-keyboard/blob/v2.3.2/SOURCE.md)

Use the v2.3.2 source for the application and the alpha.3 archive only for dependencies.

Thanks to @markokocic for [reporting repeated missed dictations in Termux when starting from HeliBoard](https://github.com/rustemar/voice-keyboard/issues/35) and to @XhTFwY3Vs5 for [noting that the issue occurred with TinyASR but not with Groq](https://github.com/rustemar/voice-keyboard/issues/35#issuecomment-8239891806).
