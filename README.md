# Voice Keyboard

> **2.0.0-alpha.3 preview branch** · [Get the signed APK and source from GitHub Actions](PREVIEW.md#before-you-install) · [Build from source](tools/local-asr/README.md)
>
> [New in alpha.3](PREVIEW.md#what-changed-since-alpha2) · Tap the phone or cloud icon on the voice keyboard, then choose where to transcribe your next recording. The main settings screen still offers one-tap switching and manual update checks.
>
> The combined APK with TinyASR uses [GPLv3](COPYING) and requires Android 10+ on ARM64. [Returning to 1.21.0](PREVIEW.md#returning-to-1210) restores server-only dictation. The guide below describes stable 1.21.0.

Voice Keyboard uses automatic speech recognition (ASR) so you can dictate messages, notes and searches in Android apps. Tap the microphone or hold it while speaking, then review the text right where you were typing. The keyboard is open source, runs on **Android 7.0+** and has no ads or analytics.

[**Download the latest stable APK**](https://github.com/rustemar/voice-keyboard/releases/latest/download/VoiceKeyboard.apk) · [Release notes](https://github.com/rustemar/voice-keyboard/releases/latest) · [F-Droid](https://f-droid.org/packages/com.tyraen.voicekeyboard/) · [Website](https://voice.rustemar.dev/) · [FAQ](https://voice.rustemar.dev/#faq)

Choose **Google Gemini**, **Groq** (the default), **OpenAI**, **Mistral** or **OpenRouter** with your own API key, or connect [your own speech server](#your-own-server). Text editing is optional. For example, you can dictate with Groq and translate with Gemini, or use Gemini for both.

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" alt="Dictation in a messaging app with the tap-or-hold microphone and silence timer" width="260">
  &nbsp;
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" alt="Personal speech profile with Google Gemini selected and English and Spanish dictation languages" width="260">
  &nbsp;
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" alt="Optional text editing enabled with Google Gemini and recent dictation context turned off" width="260">
</p>

[Setup](#setup) · [Speech providers](#speech-providers) · [Profiles](#saved-speech-profiles) · [Text editing](#optional-text-provider) · [Dictionary](#personal-dictionary) · [Export and import](#transfer-your-dictionary-or-settings) · [Troubleshooting](#troubleshooting) · [Privacy](#privacy)

## Setup

1. **Enable the keyboard.** Install the APK or use [F-Droid](#installation-and-updates), where updates can arrive later. Open the app, tap **Enable keyboard** and turn on **Voice Keyboard** in Android’s keyboard list. Keep your usual keyboard selected while you enter your key.
2. **Connect a speech provider.** Under **Speech recognition**, enter your [Groq key](https://console.groq.com/keys) or choose a [different provider](#speech-providers) first. For Gemini, select **Google Gemini** and enter a [key from Google AI Studio](https://aistudio.google.com/apikey). Tap **Save and check key**. The app sends a short, generated silent WAV file without using your microphone.
3. **Try a phrase.** Open **Tests and diagnostics → Test Voice Recognition** and tap **Record**. If prompted, allow microphone access and tap **Record** again. Speak, then tap **Stop & Transcribe**.
4. **Dictate in an app.** Tap **Switch keyboard** at the top of settings, choose **Voice Keyboard** and open a text field. Tap the microphone to start and again to stop, or hold it and release when you finish. You can also [keep using your usual keyboard](#using-it-with-another-keyboard).

See the [Groq setup guide](https://voice.rustemar.dev/guides/groq/) for a walkthrough. To try another provider without overwriting your current connection, add a [speech profile](#saved-speech-profiles). To edit or translate text with Gemini, set it up separately under [Post-processing](#optional-text-provider), even if you already use it for speech recognition.

## Features

### Voice Input

- **Tap or hold.** Watch the audio level while recording. Hold the microphone to dictate through pauses, even with auto-stop enabled. Releasing it leaves the text for review.
- **Pause detection.** Tap the timer below Backspace to turn auto-stop on or off, even during recording. Under **Keyboard and appearance**, adjust the pause from 0.3 to 3 seconds in 0.1-second steps (initially 1.2 seconds). Detection runs locally. Other voices, singing and changing noise can affect it.
- **Hands-free options.** Auto-start begins recording when the keyboard opens. Auto-stop finishes after a pause. **Send after a pause** (beta) can then send the entire draft, including previously typed text, once processing finishes. All three are off by default. Manual stops leave the draft for review. Sending depends on the app.
- **Recording feedback.** Adjust sounds and vibration independently. The screen stays on while you dictate unless you disable that option. You can still lock it yourself.
- **Languages.** Configure several dictation languages to show a language key. Tap to cycle or hold to pick one. Built-in formatting hints follow supported languages. Custom prompts stay as written. Language support depends on your speech model.
- **Your words.** Add names, spelling hints and local replacement rules to your [personal dictionary](#personal-dictionary). For searches, you can drop the final period from single words.
- **Unwanted phrases.** The keyboard can trim stray subtitle credits and checks for speech on the device before discarding phrases like “Thank you” that a model can invent during silence. The filter works without text processing and leaves existing saved texts alone.

#### Background dictation and recovery

- Start the next recording while earlier ones are transcribing. Tap **×** to cancel only the latest unfinished dictation, even during text processing or while it is waiting for retry. Hiding the keyboard can finish and queue a recording. To discard it before upload, tap **×** while recording.
- The keyboard saves queued audio privately on the device. Temporary connection failures, rate limits and server errors can trigger automatic retries even after an app restart. If a key is rejected, fix it and tap **Resend**.
- Hold **Resend** twice to delete recordings waiting for retry. This skips active retries. If more than 50 recordings are waiting after failures, the app can remove the oldest ones, including those that had no connection for the first upload.
- If the original text field is unavailable or the app recovers a recording after a restart, open **Saved texts** from the keyboard counter. Results appear newest first and survive restarts. Choose whether to insert, copy or delete each one.

### Post-Processing

Choose a [text provider](#optional-text-provider) and switch modes on the keyboard for each recording. On Android 8+, hold a mode button for a description.

| Mode | What it does |
| --- | --- |
| Fix | Corrects spelling and punctuation and removes filler words. |
| Shorten | Condenses the text while keeping the main points. |
| Emoji | Adds emoji to your message. |
| Rhyme | Rewrites the text as verse. |
| Translate | Translates into the target language shown on the key, such as →EN. |
| Terminal | Generates a shell command for you to review. Enable **Show terminal mode button** to use it. |

**Terminal mode** keeps the result in **Saved texts** for review until you insert or delete it. The preview opens if you are still in the original field with the keyboard visible. By default, ordinary dictation also requires review in Termux, Termius, ConnectBot, JuiceSSH and Android Terminal Emulator. For other terminals, turn on Terminal mode.

**Hands-free dictation in Termux and other supported terminals.** Leave Terminal mode off and turn off **Advanced settings → Review dictation in terminal apps**. The keyboard inserts a single line as dictated, without adding spaces or pressing Enter. Enable **Return to previous keyboard after dictation** to switch back after insertion. A terminal program may act on individual keystrokes immediately.

Line breaks and control characters stay blocked in terminal results and pastes. The keyboard never auto-sends dictation in supported terminals. Results from retries or failed text processing still require review.

Customize the prompts for Fix, Shorten and Emoji. The modes share a temperature setting. The app strips `<think>` blocks from responses and retries without a custom temperature if a model rejects it.

**Recent dictation context** is off by default. When enabled, text requests can include up to five of your own recent dictations from the same app to help recognize names and terms. This can span different chats in that app. The keyboard keeps this context in memory and clears it when you open the keyboard in another app or disable the option. After 30 minutes of inactivity, it discards the context before using it again.

### Keyboard

- **Switch back.** Tap the keyboard icon in the top corner to return to your previous keyboard. If Android has no usable keyboard history, the picker opens. Hold the space bar on the voice panel to switch keyboards. Use Android’s back gesture or button to hide the panel.
- **Send and Enter.** The paper plane sends in supported chats, even when Enter inserts a line break. Other fields can use Ctrl+Enter. Enter follows the field’s action, such as Search, Next or Done. In chats where Enter sends, hold it for a new line.
- **Small edits.** Hold Backspace to delete faster. Punctuation keys remove a trailing space. Dictation adds spacing after words and avoids doubling spaces. The clipboard bar stays available after pasting. It hides the preview for sensitive clips and private fields.
- **Password fields.** The microphone and automatic recording are disabled in fields identified as passwords.
- **Compact terminal panel.** Enable a smaller panel in **Advanced settings** for Terminal mode. Expand it during a tap-started recording to keep dictating. Narrow windows retain the full panel.

Two optional betas are available under **Advanced settings → Experimental features**.

- **Keyboard for quick corrections** adds 14 basic letter layouts, a number row, Shift, symbols and accented characters. Your dictation languages come first. Hold the space bar on this layout to cycle languages. For predictive typing, swipe input or Chinese, Japanese and Korean conversion, switch to your regular keyboard.
- **Actions on selected text** let you proofread, translate or give a one-time instruction. This requires a text provider and supports selections of up to 16,000 characters. Enter the instruction with the correction keys or paste it. Choosing an action sends the selection, instruction and reference vocabulary to your text provider. Review the preview before applying it. Apply and Undo check that the editor, selection and surrounding text still match. Closing an unapplied preview keeps it in Saved texts.

### General

- Choose from 17 interface languages and light, dark or automatic themes. Changing the interface language preserves your dictation languages and prompts.
- [Transfer your dictionary and settings](#transfer-your-dictionary-or-settings) between devices or Android users. The default export excludes API keys.
- Use Voice Keyboard [alongside another keyboard](#using-it-with-another-keyboard) or [as a speech service for other apps](#voice-input-for-other-apps).
- Test recognition, share diagnostic logs and manage [update checks](#installation-and-updates) in settings. Tap **Stop & Transcribe** within one minute to send a test recording. Leaving the settings screen cancels an unfinished recording.

## Speech providers

Each preset fills in the endpoint and model under **Speech recognition**. You can edit both under **Connection and recognition details**. Availability, pricing and usage limits depend on your provider and account.

| Preset | Default speech model | Get an API key |
| --- | --- | --- |
| Groq (default) | `whisper-large-v3-turbo` | [Groq Console](https://console.groq.com/keys) |
| OpenAI | `whisper-1` | [OpenAI Platform](https://platform.openai.com/api-keys) |
| Mistral | `voxtral-mini-transcribe-3-0` | [Mistral Studio](https://console.mistral.ai/api-keys) |
| OpenRouter | `openai/whisper-large-v3-turbo` | [OpenRouter](https://openrouter.ai/settings/keys) |
| Google Gemini | `gemini-3.5-flash-lite` | [Google AI Studio](https://aistudio.google.com/apikey) |

- **Google Gemini** (1.20.1+) accepts dictation through Google’s [OpenAI-compatible API](https://aistudio.google.com/docs/openai#audio-understanding). Choose a model that accepts audio and returns text. Check [Google’s data use terms](https://aistudio.google.com/docs/terms) before sending audio or text, especially on an unpaid plan.
- **OpenRouter** offers Whisper and Voxtral under **Choose model**. For other models, select **Other model** and paste the full ID from the [speech-to-text catalog](https://openrouter.ai/collections/speech-to-text-models), including the provider prefix. Support for [formatting and vocabulary hints](https://openrouter.ai/docs/guides/overview/multimodal/stt#context-prompting) depends on the underlying provider.
- **Mistral** uses Voxtral Mini Transcribe 3. To try Small, enter `voxtral-small-transcribe-3-0`. Mistral requires [a plan with API usage or prepaid credits](https://docs.mistral.ai/admin/billing-usage/usage-limits/).

Choose the server before entering its key. Changing the host, port or HTTP/HTTPS scheme clears the key field in both speech and text settings. Use a direct API address. Voice Keyboard does not follow provider redirects.

**Audio upload format** defaults to **Automatic**. Gemini receives WAV. Other providers usually receive OGG/Opus on Android 10+ or M4A/AAC on older versions. If a provider rejects the format, select **WAV (16 kHz, mono)** in **Connection and recognition details**, save and try **Test Voice Recognition**. The key check always uses a silent WAV file. Recordings already queued keep their original format.

### Your own server

Open **Connection and recognition details** and enter the **API Endpoint** and **Model** for your server. See the [self-hosted speech guide](https://voice.rustemar.dev/guides/self-hosted/) for setup instructions.

- **Transcription API** — for servers such as Speaches or LocalAI, enter a base URL like `http://192.168.1.50:8000/v1`. Voice Keyboard appends `/audio/transcriptions`. For whisper.cpp, start its server with `--inference-path /v1/audio/transcriptions`.
- **Chat Completions API** — for servers that accept OpenAI-style `input_audio` in chat messages, enter the full URL ending in `/chat/completions`. Voice Keyboard limits chat audio files to 25 MiB, including for Gemini.

**Private HTTPS servers.** If your server uses a private certificate authority (CA), install its CA certificate in Android settings. Enter the custom HTTPS address and tap **Choose a private CA (optional)**. Compare the full SHA-256 fingerprint with a copy from your server administrator before you confirm. Only install a CA you trust. Other apps on the device may also use certificates installed in Android.

The selected speech profile will trust only that CA for this host and port. The server certificate must still be valid for the name or IP address you enter. To go back to normal verification, tap the selected CA, choose **Use system CAs** and save. Changing the host, scheme or port clears the selection. After importing profiles, select the CA again on the receiving device.

Enter your key and tap **Save and check key**. For a server without authentication, turn on **Use without an API key** and tap **Save and test connection**. This hides the key field and omits the authorization header. Turning it off restores any key saved in the profile.

Keyboard dictation can reach a server running on the phone without a network connection. For a LAN or VPN server, use a local IP address or a hostname that resolves to one. Public endpoints require an internet connection validated by Android. Use HTTPS whenever possible. Plain HTTP exposes your audio and any API key to anyone who can intercept the connection.

### Saved speech profiles

Open **Manage profiles → New profile** next to **Recognition profile**. Name the profile, then configure and save its connection. Tap the profile name to switch. Each profile keeps its endpoint, model, key, authentication mode, CA selection and audio format. Dictation languages, the dictionary and text processing settings are shared.

Switching the active profile does not redirect queued recordings. Retries use the current key for the profile assigned to the recording and require the same endpoint, authentication mode and CA selection. Finish pending recordings before changing the CA or deleting a profile.

#### Automatic backup profile

If you normally dictate through your own computer, you can have another provider take over when the computer is unreachable. Configure and save both profiles, select your usual one, then open **Automatic backup profile** and choose the other one. Check both destinations and tap **Turn on**. The backup provider can receive your audio and recognition hints automatically and may charge for them. Choose **Off** to disable this for the selected primary profile.

- Each new keyboard dictation starts with the primary profile (green circle). If the keyboard cannot connect, it tries the backup (blue diamond). The status line shows which profile handled the recording. The connection check allows about three seconds for a direct connection.
- A slow transcription, a rejected key, a certificate error or a server error keeps the recording with the same provider. Once an upload may have started, the keyboard never switches that recording to a different provider. If neither server can be reached, queued retries use the primary.
- After a switch, the keyboard leaves sending the message to you even if you enabled automatic sending. Commands in terminals go to review.
- The keyboard prepares one file for both profiles. If either needs WAV, both use WAV, which can increase data usage. Microphone tests and voice input requested by other apps use only the active profile.
- Changing either server address, authentication mode or private CA clears the backup selection. After importing speech profiles, set up automatic backup again.

### Optional text provider

Text processing is off by default. You can choose a text provider independently of your speech profile. Only your speech provider receives audio.

1. Open **Post-processing (optional)** and turn on **Enable post-processing**.
2. Choose **Anthropic (Claude)**, **OpenAI**, **OpenRouter**, **Groq**, **Mistral**, **DeepSeek** or **Google Gemini**. You can also enter a custom OpenAI-compatible endpoint and model.
3. Enter the text provider’s API key and tap **Save and check key**. Choose a mode on the keyboard when you dictate.

The Gemini preset uses `gemini-3.5-flash-lite`. Direct OpenAI requests default to `gpt-6-luna` when **Model** is blank. OpenRouter requires a full model ID such as `openai/gpt-4o-mini`.

**Translation model** applies to both Translate and Rhyme. Selecting a preset resets this field. Leave it blank to reuse the main model with Gemini or OpenRouter. The field’s hint shows the effective default.

### Personal dictionary

Open **Custom vocabulary** to choose how the keyboard handles names, technical terms and repeated mistakes.

| Section | When to use it | Limit |
| --- | --- | --- |
| Recognition hints | Send names and spellings with keyboard audio. Your speech model may ignore them. | 600 characters |
| Post-processing vocabulary | Give your text provider a longer spelling list for editing and selected-text actions. | 20,000 characters |
| Local replacements | Replace an exact word or phrase on the device, even with text processing off. | 5,000 rules, 100,000 characters total |

Local rules match whole words or phrases regardless of case and preserve the replacement’s spelling. They run once before optional text processing. Replacements never trigger more replacements. In languages without spaces between words, use complete phrases with clear boundaries. The rules do not apply to selected text or [voice input for other apps](#voice-input-for-other-apps).

Text processing receives the corrected transcript. Recognition hints, post-processing vocabulary and replacement terms used in that transcript can also guide spelling. Terminal mode omits these references. The full replacement list stays on the device. Queued recordings keep a private copy of their original dictionary settings for retries.

### Transfer your dictionary or settings

From 1.20.0, you can move settings between devices or Android user profiles. All recognition profiles in the same installation already share one dictionary.

1. Open **[Export and import](fastlane/metadata/android/en-US/images/phoneScreenshots/4.png)**. All three sections are selected by default. To copy only your dictionary, leave just **Dictionary** checked.
2. Tap **Export selected** and choose a private location. The readable JSON file can contain names, custom prompts and server addresses.
3. On the destination, open **Export and import → Choose file to import**. Check the listed servers and uncheck any sections you want to keep unchanged. Tap **Import selected** and confirm. Each selected section replaces its current contents, including empty lists.

**API keys are excluded by default.** With version 1.20.2 or later on both devices, select **Recognition and post-processing → Include API keys** to transfer them too. The JSON file is unencrypted. Anyone who gets a copy can use the keys, including those for inactive profiles. Save the file in a private local folder that does not sync, transfer it securely and delete unneeded copies.

Importing **Dictionary** or **Keyboard and interface** leaves your keys in place. Importing **Recognition and post-processing** replaces all speech profiles and text provider settings. It restores the keys from the file if included. Otherwise, enter your keys again. Finish pending recordings first, as you cannot retry them with the new profiles.

If export stops, check the field named in the warning. Keep keys out of prompts and dictionary entries. Server addresses with embedded logins or fragments are unsupported. The default export accepts API version and language parameters. Other server query parameters can contain credentials and require **Include API keys**.

Recordings, saved texts and logs stay out of the file. Microphone permission, voice input for other apps, terminal review and update consent stay on each device.

### Using it with another keyboard

[Enable Voice Keyboard](#setup) and keep your usual keyboard selected. The main Voice Keyboard panel is for dictation. For occasional typing, you can enable the **Keyboard for quick corrections** beta in **Advanced settings → Experimental features**.

- **HeliBoard and other compatible keyboards** can open Voice Keyboard from their microphone key. In HeliBoard, enable the key in the toolbar. If it opens Google voice typing instead, you can disable Google voice typing in Android’s keyboard list. See the [HeliBoard setup guide](https://voice.rustemar.dev/guides/heliboard/).
- **Gboard and Samsung Keyboard** have their own voice input. Switch to Voice Keyboard with Android’s keyboard switcher. In Gboard you can also hold the space bar.

Tap the keyboard icon in the top corner of Voice Keyboard to switch back manually.

#### Start recording and switch back automatically

1. Open the Voice Keyboard app and expand **Keyboard and appearance**. Turn on **Auto-start recording** and **Return to previous keyboard after dictation**.
2. Tap a text field. Use the keyboard button on Android’s navigation bar to open the list. If a short tap switches to the next keyboard, **press and hold** the button instead.
3. Choose **Voice Keyboard** and start speaking. Recording starts automatically. Voice Keyboard inserts your text and switches back when the queue is empty and any errors or pending retries are resolved.

### Voice input for other apps

The Local preview omits this integration. The following instructions apply to builds that include the Android speech service.

An app that uses Android’s speech APIs can request a transcript without opening the keyboard. Save your speech connection, turn on **Advanced settings → Voice input for other apps → Let apps start dictation** and allow microphone access. Then follow the route your app uses.

- **System speech service** — tap **Android voice input settings** and select **Voice Keyboard** under **Speech → Voice input**. Some manufacturers hide this selector. On some older versions, choosing **None** as the default digital assistant reveals it. This changes your assistant choice.
- **Dictation window** — choose **Voice Keyboard** when Android asks which app to open. This works without changing your assistant, default speech service or keyboard.

If an app such as SwiftKey requests offline recognition, the dictation window asks before recording. Tap **Allow one recording and upload** to send this recording to your saved speech provider, or **Cancel** to leave without recording. The requesting app receives the transcript.

To skip this prompt for all apps that open the window, turn on **Advanced settings → Skip confirmation for offline requests**. This option starts off and resets when you disable **Let apps start dictation**. Direct offline requests to the system speech service are still declined.

The window returns one transcript even when a keyboard asks to split speech at pauses. The calling keyboard inserts the text.

**SwiftKey on Android 17.** If the field stays empty after you dictate through SwiftKey’s microphone, choose Voice Keyboard from Android’s keyboard list. In the Voice Keyboard app, expand **Keyboard and appearance** to [start recording and switch back automatically](#start-recording-and-switch-back-automatically). [plbonneville confirmed this works on GrapheneOS](https://github.com/rustemar/voice-keyboard/issues/24#issuecomment-7812257383).

Apps with their own recognizer can bypass both routes. The service uses the language requested by the caller and returns the final transcript directly. It skips keyboard vocabulary, replacements, post-processing, recent context, clipboard delivery and delayed retries. Each session allows up to 45 seconds of recording and 45 seconds for the provider request. A pause ends recording automatically. The provider must be reachable. The service declines direct requests for segmented sessions. Neither route supports offline recognition, partial results or audio supplied by the caller.

Voice Keyboard declares Android’s `QUERY_ALL_PACKAGES` permission so the speech service can verify microphone access for any requesting app. Without this visibility, Android can reject a caller that has permission. Voice Keyboard does not enumerate, store or transmit your installed-app list.

## Installation and updates

- **[F-Droid](https://f-droid.org/packages/com.tyraen.voicekeyboard/)** manages installation and updates through your F-Droid client. New releases can take longer to appear there.
- **[GitHub Releases](https://github.com/rustemar/voice-keyboard/releases/latest)** offers the latest stable `VoiceKeyboard.apk`. Automatic checks are off by default. Use **Updates and about → Check for updates** to check GitHub manually. You choose whether to download the update.
- **[Obtainium](https://github.com/ImranR98/Obtainium/releases)** can track the GitHub releases for you. In Obtainium, tap **Add App** and paste `https://github.com/rustemar/voice-keyboard`.

If an in-app download stops or you tap **Cancel**, choose **Update** again to resume it. Clearing the app cache or choosing a different release starts a fresh download. Before opening the Android installer, Voice Keyboard checks the APK size, SHA-256, package name, version and signing certificates. If verification fails, use the same distribution channel you installed from. Keep Play Protect enabled.

## Troubleshooting

- **The keyboard is missing.** Tap **Enable keyboard** in the app, then turn on Voice Keyboard in Android’s keyboard list.
- **I can’t type my API key.** Tap **Switch keyboard** at the top of settings and choose your usual keyboard.
- **I see “Microphone permission required”.** Tap the mic again and grant access. If Android has stopped showing permission prompts, allow microphone access on the app settings screen that opens.
- **The key check says “Not found”.** Verify the endpoint and model ID. A provider can return this error for a retired model.
- **The key check passes but dictation fails.** Try **WAV** under **Audio upload format**, save and record a new test. The key check uses WAV even if your regular recordings use a different format.
- **The red recording counter stays visible.** Connection failures retry automatically. After fixing a rejected key, tap **Resend**. To delete all recordings waiting for retry, press and hold the resend button twice.
- **My dictation didn’t appear.** Tap the **Saved texts** count on the keyboard. Switching fields or an editor that hides the surrounding text can prevent insertion. Open the field you want, then use **Insert** or **Copy**.
- **Termius reports a password field.** Update Voice Keyboard to 1.9.10 or later. On older versions, enable **Termius Settings → Terminal → Experimental Keyboard Support**.

## Privacy

- **Audio** goes directly to your speech provider. It receives the whole recording, including background sounds, and any recognition hints. See [how Groq handles recordings](PRIVACY.md#groqcloud) for retention, training and the Zero Data Retention setting.
- **On your device**, the keyboard saves queued audio privately. [Uploads and retries](#background-dictation-and-recovery) can continue after you close the keyboard. The app deletes queued audio after inserting or saving the result. Saved texts stay until you insert or delete them.
- **Optional text processing** sends the transcript to your text provider. If you enable recent context, that request can include earlier dictations from the same app. Selected-text actions send the chosen passage, editing instruction and reference vocabulary when you request an edit.
- **No ads, analytics or telemetry.** The app shows a microphone notice before requesting Android permission. See the [full privacy policy](PRIVACY.md) for storage, permissions and provider data use. Before sharing diagnostics from an older version, [check what the log can contain](PRIVACY.md#diagnostic-log).

<p align="center">
  <img src="docs/screenshots/privacy_disclosure.png" alt="Microphone notice explaining when recording starts, where audio is sent and how queued recordings are retried" width="260">
</p>

## Building from source

Use JDK 17 and Android SDK Platform 34. Set `ANDROID_HOME` to your SDK directory or specify `sdk.dir` in `local.properties`.

```bash
git clone https://github.com/rustemar/voice-keyboard.git
cd voice-keyboard
./gradlew testDebugUnitTest assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/VoiceKeyboard.apk`. For the compact ONNX Runtime used in published builds, follow the [source build instructions](tools/onnxruntime/README.md).

## Third-party components

Pause detection and phrase filtering use [Silero VAD](https://github.com/snakers4/silero-vad) by the Silero Team and [ONNX Runtime](https://onnxruntime.ai/) by its contributors. Both use the MIT license. The detector runs locally. Your speech provider performs transcription. See the [bundled notices](app/src/main/assets/third_party/) for source revisions, model checksums and licenses.

The phrase filter draws on [Sacha Arbonel’s noise transcripts](https://huggingface.co/datasets/sachaarbonel/whisper-hallucinations) and [DSP-AGH’s Whisper research](https://github.com/DSP-AGH/ICASSP2025_Whisper_Hallucination). The rules were checked against [Scicom’s comparison with real speech](https://huggingface.co/datasets/Scicom-intl/Whisper-Hallucination). The filter uses built-in rules and never contacts these sources.

## License

The original Voice Keyboard code is available under [MIT](LICENSE).
The complete preview with TinyASR is distributed under [GPLv3](COPYING).
See [licenses and source](PREVIEW.md#license-and-corresponding-source).
