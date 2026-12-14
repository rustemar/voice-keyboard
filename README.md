# Voice Keyboard

Voice Keyboard is an open-source keyboard for Android 7.0 or later. Dictate messages, notes and searches using your own API key for Groq or another speech provider, or connect a compatible server you host. You can also have a text provider clean up, shorten or translate your dictation.

[Get it on F-Droid](https://f-droid.org/packages/com.tyraen.voicekeyboard/) · [Latest stable APK on GitHub](https://github.com/rustemar/voice-keyboard/releases/latest) · [Setup](#setup) · [Official website and FAQ](https://voice.rustemar.dev/#faq)

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" alt="Voice Keyboard in a messaging app, with its microphone and silence timer" width="260">
  &nbsp;
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" alt="Speech recognition settings for choosing a provider, entering an API key and setting dictation languages" width="260">
  &nbsp;
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" alt="Post-processing settings showing the Anthropic (Claude) preset and the recent dictation context switch" width="260">
</p>

## Setup

1. Install Voice Keyboard from F-Droid or download `VoiceKeyboard.apk` from the stable GitHub release above. Open the app, tap **Enable keyboard** and turn on **Voice Keyboard** in Android's keyboard list.
2. Return to the app with your usual keyboard still selected. Under **Speech recognition**, enter your [Groq API key](https://console.groq.com/keys) or choose [another speech provider](#speech-providers). Tap **Save and check key**. If you host your own server, follow the [server setup steps](#your-own-server). Saving sends a short, silent WAV file to check the connection.
3. To try it in settings, expand **Tests and diagnostics**. Under **Test Voice Recognition**, tap **Record**. If Android asks for microphone access, grant it and tap **Record** again. Speak a short phrase and tap **Stop & Transcribe** to see your transcript.
4. Tap the **Switch keyboard** icon at the top of settings and choose **Voice Keyboard**. Open a text field in another app. Tap the microphone to start and tap it again to finish, or hold it while speaking and release to transcribe. If you prefer to dictate from your usual keyboard, see [Using it with another keyboard](#using-it-with-another-keyboard).

For ongoing updates, see [Installation and updates](#installation-and-updates).

## Features

### Voice Input
- Real-time voice recording with amplitude visualization
- **Hold to dictate** (1.19.1+) — pauses won't stop a held recording, even with silence auto-stop enabled. Releasing the microphone counts as a manual stop and leaves the draft for review.
- **Unwanted phrases** (1.19.3+) — the keyboard filters common phrases that speech models can invent during silence. It checks for speech on your device before dropping phrases like “Thank you” and can trim stray subtitle credits from the end of a dictation. This works even with post-processing off. Existing Saved texts stay unchanged.
- **Processing queue** — start a new recording immediately, previous ones transcribe in the background
- **Cancel the latest dictation** — the × button stays available during recognition and post-processing. It cancels only the newest unfinished recording, including one waiting to be resent; earlier recordings continue.
- **Record now, transcribe later** — queued keyboard recordings are saved privately on the device. If the provider is unreachable, the keyboard retries automatically and can resume after an app restart. For a rejected API key, correct the key and tap Resend. When more than 50 recordings have been set aside after a failure, the app may discard the oldest ones waiting for retry. An unavailable connection counts as a failure even before the first upload.
- **Saved texts** — if the original text field is unavailable when a dictation finishes, or the app restarts and recovers a queued dictation, the result appears in Saved texts. Tap the count on the keyboard to insert, copy or delete a result. In 1.19.2 and later, the list opens with the newest dictation first. Saved texts survive app restarts. Copying is always your choice.
- Works with OpenAI-compatible `/audio/transcriptions` and `/chat/completions` audio APIs. Groq with `whisper-large-v3-turbo` is the default. Provider pricing and usage limits depend on your account.
- **Your own server** — a speech server on your home network works too, over plain `http://` if need be; the settings warn that such an address is not encrypted
- Configurable API endpoint, model, and language
- **Multiple dictation languages** — list several language codes in settings and a language key appears on the keyboard: tap to cycle, long-press to pick one. The formatting prompt follows the language you switch to
- **Auto-start recording** (off by default) — start the microphone when Voice Keyboard opens. This is separate from automatic stopping. Keyboard switches save immediately.
- **Keep screen on while recording** (on by default) — the screen stays on during keyboard dictation. The usual screen timeout resumes when recording stops. You can still lock the screen with the power button.
- **Recording feedback** — short sounds and keyboard vibration mark the start and end of dictation. You can adjust them independently under **Keyboard and appearance**.
- **Auto-stop on silence** (off by default) — the timer below Backspace turns automatic stopping on or off, including during a recording. Set the pause in Settings → Keyboard and appearance: 0.3–3 seconds in 0.1-second steps, initially 1.2 seconds. Speech detection runs on your device to distinguish pauses from background noise. Other voices, singing or difficult noise can still affect stopping; this does not identify individual speakers. Manual stop remains available.
- **Send after a pause · Beta** (off by default) — with silence auto-stop enabled, send the entire draft, including previously typed text, after recognition and text processing finish. Manual stops leave text for review. Support varies by app.
- **Voice input for your other keyboard** — a keyboard with a mic key, such as HeliBoard, can open Voice Keyboard for dictation; with *Return to previous keyboard after dictation* on, your keyboard comes back as soon as the text is typed
- **Voice input for other apps** (off by default) — apps using Android speech recognition can use your configured speech provider directly, through the system recognition service or a standard dictation window. Enable it in Advanced settings, then select Voice Keyboard in Android voice input settings. Returns text without post-processing or recent context; requires a connection to your speech provider. Apps using a fixed or private speech engine are unaffected.
- **Custom vocabulary** — recognition hints, a separate post-processing word list, and local word/phrase replacements share one settings screen
- **Drop period for single-word output** — handy for voice search where a trailing period gets in the way

### Post-Processing
- **Fix errors** — corrects punctuation, spelling, removes filler words (um, uh)
- **Shorten** — makes text concise while keeping key points
- **Emoji** — adds relevant emoji to your messages
- **Rhyme** — rewrites dictated text as poetry
- **Translate** — translates into any of the supported languages; the toggle shows the target, e.g. →EN
- **Terminal** turns dictation into a shell command. Enable **Show terminal mode button** in post-processing settings to add it to the keyboard.
- Modes are switched with toggle buttons right on the keyboard, per recording; on Android 8 and newer, long-press a button to see what it does
- Works with OpenAI, Claude, or any OpenAI-compatible provider (OpenRouter, Groq, …)
- Customize the prompts for Fix, Shorten and Emoji. The modes share one temperature setting.
- Reasoning models work too: their `<think>` blocks are stripped before the text is inserted, and models that reject a custom temperature are retried without it
- Provider presets (OpenAI, Claude, OpenRouter, Groq, Mistral, DeepSeek, Google Gemini) fill in the endpoint and a model that exists there
- **Recent dictation context** (off by default) — include up to five of your own recent dictations from the same app when requesting text processing. This helps the provider recognize names and terms. The context stays in memory, can carry across chats in the same app, and clears when you change apps, turn it off or leave it idle for 30 minutes. The history comes from your dictations.

### Keyboard
- **Quick corrections · Beta** (off by default) — enable the optional letter layout in Advanced settings → Experimental features. Its keyboard icon opens 14 basic layouts, including English, French (AZERTY), German (QWERTZ), Hindi and Arabic. Layouts matching your configured dictation languages appear first; hold the space bar to cycle between them, or choose any layout independently. Hold a letter to pick a related accented or additional character. Includes a permanent number row, Shift and symbols. No predictions, swipe typing or Chinese/Japanese/Korean input conversion.
- **Selected-text actions · Beta** (off by default) — select text in another app, then open Text actions to proofread, translate or enter a one-time instruction. Uses your existing post-processing provider; the selected passage, editing instruction and reference vocabulary are sent after you choose an action. Review a preview before applying it. Apply and Undo check that the original editor, selection and surrounding text still match. Closing an unapplied preview keeps it in Saved texts. Custom instructions use local correction keys or explicit paste, without switching Android keyboards.
- **Back to your keyboard** — the key in the top corner takes you straight back to the keyboard you came from (Gboard, HeliBoard, …). If Android has no usable keyboard history, it offers the keyboard picker; to just hide the panel, use the system back gesture or button
- **Send button** (paper plane) — uses the field's Send action or a chat compatibility route, including when Enter stays a newline. Other fields retain Ctrl+Enter; some apps may not expose an action the keyboard can use.
- **Enter follows the field** — in a search box, address bar or form it runs Search, Go, Send, Next or Done and shows that icon; in chat boxes it still starts a new line, and where a chat box sends on Enter, long-press it for a new line
- **No voice in password fields** — the microphone is off there and auto-record doesn't start
- **Accelerating backspace** — hold to delete slowly at first, then faster
- **Punctuation keys** — `.`, `?` and `!` next to the space bar for when dictation gets the punctuation wrong; they swallow the space left by dictation, so "hello " + `.` reads "hello."
- **Smart spacing** — dictated text gets a space in front when the cursor sits after a word, and never a doubled one before an existing space or full stop
- **Clipboard bar** stays visible after paste for repeated pasting
- **Compact terminal panel** (off by default) — enable it in Advanced settings to use a smaller panel while Terminal mode is active. It keeps microphone, cancel, backspace, Enter and keyboard switching accessible. You can expand it during a tap-started recording and keep dictating. Narrow windows keep the full panel.
- **Graceful shutdown** — if the keyboard hides during recording, audio is finalized; results that cannot be inserted into the original editor are kept in Saved texts

### General
- 17 interface languages; dictation-language support depends on the selected speech provider and model
- Main settings show the speech profile, provider, authentication and dictation languages. Connection details, keyboard preferences, diagnostics and updates expand when needed. Changing the interface language preserves dictation languages and custom prompts.
- Light, Dark, and Auto themes
- Long-press spacebar to switch keyboard
- Built-in test recording in settings
- App logs and crash reports, saved to a file or shared straight from settings
- Optional update check from GitHub Releases (off by default; the app asks once and the switch is in settings)
- Recordings that failed permanently can be resent or deleted from the keyboard (hold the resend key twice)

## Speech providers

- **Groq** is the default. Get a [Groq API key](https://console.groq.com/keys) and leave the preset selected.
- **Mistral** — select the Mistral preset and enter your [API key](https://console.mistral.ai/api-keys). It uses Voxtral Mini Transcribe 3 (`voxtral-mini-transcribe-3-0`) at `https://api.mistral.ai/v1/audio/transcriptions`. To use Voxtral Small Transcribe 3, enter `voxtral-small-transcribe-3-0` under **Connection and recognition details**. On upgrade, the previous `voxtral-mini-latest` setting at the direct Mistral endpoint switches to Mini 3. Other saved model choices are preserved. Mistral API calls require a plan with API usage or prepaid pay-as-you-go credits. [Mistral billing and usage](https://docs.mistral.ai/admin/billing-usage/usage-limits/)
- **OpenRouter** — select the preset and enter your [OpenRouter API key](https://openrouter.ai/settings/keys). The preset uses `openai/whisper-large-v3-turbo`. **Choose model** offers Whisper and Mistral alternatives. With **Other model**, enter the full ID from the [speech-to-text catalog](https://openrouter.ai/collections/speech-to-text-models), including its provider prefix. OpenRouter ignores formatting hints and custom vocabulary on this transcription endpoint.
- **OpenAI** — select the OpenAI preset. For another compatible provider, set the endpoint and model under **Connection and recognition details**.
- **Google Gemini** — select the preset and enter a [Gemini API key from Google AI Studio](https://aistudio.google.com/apikey). The preset uses `gemini-3.5-flash-lite` through Google's [Chat Completions API](https://aistudio.google.com/docs/openai#audio-understanding). **Automatic** sends WAV for this provider. If you change the model, choose one that accepts audio and returns text. Check [Google's terms for your region and account](https://aistudio.google.com/docs/terms) before sending recordings.
- **Chat Completions audio** — for a server that accepts OpenAI-style `input_audio`, enter its full `/v1/chat/completions` URL and model. A base URL ending in `/v1` uses `/audio/transcriptions` by default.

If your model or server requires WAV, choose **WAV** under **Connection and recognition details → Audio upload format**, then save the profile. **Automatic** is the default and normally sends OGG/Opus on Android 10+ or M4A/AAC on older versions. Use **Test Voice Recognition** to check that your server accepts the selected format. Resending a saved recording uses its original format.

### Your own server

Use an OpenAI-compatible `/v1/audio/transcriptions` server such as Speaches, LocalAI or whisper.cpp's server started with `--inference-path /v1/audio/transcriptions`.

1. Under **Recognition profile**, select the [profile](#saved-speech-profiles) you want to configure. Open **Connection and recognition details**, then enter the **API Endpoint** (for example, `http://192.168.1.50:8000/v1`) and a **Model** the server supports.
2. If the server requires a key, enter it and tap **Save and check key**. In 1.19.1 or later, for a server that doesn't require a key, turn on **Use without an API key** and tap **Save and test connection**. This mode hides the key field and omits the authorization header. Turning it off restores any key saved in the profile.

Keyboard dictation can reach a server on the phone without a network connection, or a private LAN/VPN server over a working local connection. A local hostname must resolve to a local address. Public endpoints require an internet connection validated by Android. Plain `http://` sends audio unencrypted, and the app shows a warning.

### Saved speech profiles

Use the profile control at the top of settings to switch between saved connections, such as a local server and OpenRouter. Use its management menu to add a named profile, then configure and save the connection. Each profile saves its own authentication settings, endpoint, model, and audio upload format. Your connection from before 1.19.0 becomes the first profile after updating.

Queued recordings stay with their original endpoint and model. The app retries through the original profile when its endpoint and authentication mode still match the recording. Profiles that use a key use the current key for that profile.

### Optional text provider

Open **Post-processing (optional)** in the app to enable text cleanup or translation and configure a separate provider. Choosing a preset also resets the translation/rhyme model to its default. The field's hint shows the effective default for the current endpoint and main model.

For **OpenAI**, leave the main model field empty to use GPT-6 Luna when connecting directly to OpenAI. You can enter a model ID to override it.

For **Google Gemini**, choose the preset here and enter your [Gemini API key](https://aistudio.google.com/apikey) in the post-processing settings. You can use Gemini for text even if another provider handles dictation. The default is `gemini-3.5-flash-lite`. Leave the translation model blank to reuse the main model for translation and rhyme.

For **OpenRouter**, choose the OpenRouter preset or set the provider to **OpenAI-compatible**, enter `https://openrouter.ai/api/v1` and use a model ID with its vendor prefix, such as `openai/gpt-4o-mini`. Leave the translation model empty to reuse the main model with this endpoint. The enabled keyboard shows buttons for Fix, Shorten, Emoji, Rhyme and Translate above the space bar.

### Personal dictionary

Open **Custom vocabulary** in settings and choose a section:

- **Recognition hints**: a short list of names and terms sent with keyboard audio, up to 600 characters. Provider/model prompt limits still apply; OpenRouter's transcription endpoint ignores these hints. This list also supplies spelling references to post-processing.
- **Post-processing vocabulary**: a separate list of names and terms, up to 20,000 characters, sent only to your text provider when you use a supported processing mode or selected-text action. It does not consume the speech prompt budget. Larger lists increase request size and must fit your text model's context. References guide spelling; they are not instructions to insert those terms. Terminal mode omits spelling references.
- **Local replacements**: enter the recognized wording and the desired replacement separately. Up to 5,000 rules / 100,000 characters are supported. Rules match complete words or phrases without case sensitivity and preserve the replacement's spelling. They run once on keyboard recognition before optional post-processing, including when post-processing is off. Replacements do not cascade into each other or run again on translated text or generated commands. This is literal matching, not fuzzy recognition or language-specific word segmentation; for Chinese/Japanese, use complete phrases with clear boundaries. Selected-text actions and Android's separate speech-recognition service do not apply these rules.

The keyboard applies the rule list locally. Your resulting corrected transcript is sent to the text provider when you use a post-processing mode; replacement terms actually used in that transcript also serve as spelling references, except in Terminal mode. Failed keyboard recordings retain a private snapshot of their dictionary settings, so retries use the original rules. Recordings queued before these dictionary features were added keep their original recognition hints and do not acquire the new vocabulary or replacement rules on retry.

### Transfer your dictionary or settings

Available from 1.20.0. All recognition profiles in the same installation share one dictionary. Separate Android users have their own app data.

1. Open **Export and import** in settings. All three sections are selected by default. To copy just the dictionary between Android profiles, leave only **Dictionary** checked.
2. Tap **Export selected** and choose a private location. The file is readable UTF-8 JSON. It can contain names, custom prompts and server addresses. Anyone with access to the file can read it.
3. On the other device or profile, open **Export and import → Choose file to import**. Review the sections, uncheck any you want to keep unchanged and confirm. Each selected section replaces its current contents, including empty lists.

**API keys are excluded.** Importing only the dictionary keeps your existing profiles and keys. Importing **Recognition and post-processing** replaces all speech profiles and text provider settings. Check the listed servers before confirming, then re-enter your keys. Finish any pending recordings first, since they cannot be retried with the new profiles.

The app blocks export if it detects saved credentials in the selected text. Server addresses with embedded logins, fragments or query parameters other than `api-version` are also excluded from transfer. If needed, deselect **Recognition and post-processing** and set up those connections manually.

**Keyboard and interface** includes the theme, interface language, recording preferences and typing options. Microphone permission, voice input for other apps and update consent stay on each device. Recordings, saved texts and logs are never included in the settings file.

### Using it with another keyboard

The default voice panel has no letter keys. For full typing features, keep your usual keyboard and let its mic key open Voice Keyboard. An optional basic correction layout is available separately as a beta:

1. Enable Voice Keyboard in Android's keyboard list as described in [Setup](#setup). Leave your usual keyboard selected.
2. In your keyboard, turn on the voice input key (in HeliBoard it sits in the toolbar).
3. In Voice Keyboard settings, turn on **Return to previous keyboard after dictation** if your keyboard should come back by itself, and **Auto-start recording** if the mic key should start recording right away.

The mic key now opens Voice Keyboard, and the key in the top corner of the panel takes you back. With the setting on, your keyboard also comes back by itself once your text is typed; Voice Keyboard stays open while there is still something to see: a recording being transcribed, an error, or a recording waiting to be resent. If the mic key opens Google voice typing instead, switch Google voice typing off in the system keyboard list. Gboard and Samsung Keyboard use their own voice input: switch to Voice Keyboard with the system keyboard switcher (in Gboard, long-press the space bar; elsewhere, use the keyboard button in the navigation bar), and tap the key in the top corner to go back.

### Voice input for other apps

This optional integration supports two standard Android interfaces:

1. Save your speech provider, model and authentication settings in the main settings.
2. Open **Advanced settings** and enable **Voice input for other apps**. Allow microphone access if requested.
3. For apps using the default speech-recognition service, tap **Android voice input settings**, open **Voice input** under **Speech**, and select **Voice Keyboard**. The exact screen depends on your Android version and device; some manufacturers hide this selector.
4. For apps that open a dictation window, choose **Voice Keyboard** in Android’s app chooser. This route works without changing the default recognition service or enabling the keyboard itself.

On some older Android versions, the **Voice input** selector appears only after choosing **None** as the default digital assistant. This changes your assistant choice; Voice Keyboard never changes it automatically. You can use the dictation-window route without making that change.

Voice Keyboard declares Android’s `QUERY_ALL_PACKAGES` permission so the system speech service can verify microphone grants for any requesting app. Without this package visibility, Android can reject a caller even when it has microphone permission. Voice Keyboard does not enumerate, store or transmit your installed-app list. The integration remains off until you enable it, and microphone permission checks still apply.

The service uses the language requested by the calling app and returns the transcript directly. It does not apply keyboard post-processing, vocabulary prompts, recent context, clipboard delivery or delayed retries. A pause ends recording automatically; you can also stop or cancel from the calling app. Sessions are limited to 45 seconds of recording and 45 seconds for the provider request. A network connection to your configured provider is required; on-device recognition, partial results, segmented sessions and supplied-audio input are not provided.

Apps choosing a fixed component or using their own speech/pronunciation engine may ignore Android’s default service. AnkiDroid-style service calls and Tasks-style dictation windows are useful examples of the two interfaces; compatibility with a particular app/version still depends on that app. Duolingo has not yet been verified.

## Installation and updates

**F-Droid:** install [Voice Keyboard](https://f-droid.org/en/packages/com.tyraen.voicekeyboard/) through your F-Droid client to manage updates. New releases may appear there later than on GitHub.

**GitHub Releases** — download `VoiceKeyboard.apk` from the [latest stable release](https://github.com/rustemar/voice-keyboard/releases/latest). In the app, **Updates and about → Check for updates** works even with automatic checks turned off. You choose whether to download the update.

**Obtainium:** use [Obtainium](https://github.com/ImranR98/Obtainium) to install and track Voice Keyboard releases directly from GitHub.

1. Install **Obtainium itself** from its [releases page](https://github.com/ImranR98/Obtainium/releases).
2. In Obtainium, tap **Add App** and paste `https://github.com/rustemar/voice-keyboard`.
3. Obtainium will install Voice Keyboard and notify you when new releases are published.

## Troubleshooting

- **Termius says voice input is off in password fields** — update Voice Keyboard to 1.9.10 or newer. Earlier versions also work with Termius Settings → Terminal → Experimental Keyboard Support enabled.
- **The keyboard is not in the list** — tap *Enable keyboard* in the app; it opens the system screen where "Voice Keyboard" has to be switched on.
- **I can't type my API key** — the default voice panel has no letter keys. Tap the **Switch keyboard** icon at the top of settings and choose your usual keyboard to enter the key.
- **"Microphone permission required"** — tap the mic again and the system prompt appears. After "Don't ask again" the app opens its settings page instead; allow the microphone there.
- **Save and check key says "Not found"** — check the endpoint and model ID. The provider's message in brackets may identify a mistyped address or a retired model.
- **A red recording counter** — the keyboard is holding recordings for retry. Connection failures retry automatically. Tap Resend after fixing a key, or hold the resend button twice to delete recordings waiting for retry.
- **My dictation didn’t appear in the field** — tap the **Saved texts** count on the keyboard. If you switched fields or the app did not provide the text around the cursor, Voice Keyboard keeps the result there. On versions before 1.19.2, scroll to the bottom for the newest dictation. Open the field you want and tap **Insert**, or use **Copy** to paste the text yourself.

## Privacy

Audio goes only to your chosen speech provider. Before sending a keyboard recording, the app saves it in private storage. Sending and retries can continue after you close the keyboard. Saved texts stay on the device until you insert or delete them.

Optional text processing sends your transcript to your chosen text provider. If you also enable recent context, that request can include earlier dictations from the same app. The selected-text beta sends the passage, instruction and reference vocabulary when you choose an editing action. Voice Keyboard has no ads, analytics or telemetry. [Full privacy policy](PRIVACY.md)

The app shows its microphone notice before requesting access from Android. Starting with version 1.18.1, the notice explains that queued keyboard recordings can be sent in the background after you close the keyboard.

<p align="center">
  <img src="docs/screenshots/privacy_disclosure.png" alt="Microphone notice explaining when recording starts, where audio is sent and how queued recordings are retried" width="260">
</p>

## Building from source

```bash
git clone https://github.com/rustemar/voice-keyboard.git
cd voice-keyboard
./gradlew assembleDebug
```

## Third-party components

Keyboard pause detection and phrase filtering use [Silero VAD](https://github.com/snakers4/silero-vad) by the Silero Team and [ONNX Runtime](https://onnxruntime.ai/) by its contributors, both under the MIT license. The model runs locally and is included in the app. The source revision, original and bundled model checksums, and license texts are included in `app/src/main/assets/third_party/`. Release builds use the compact runtime built from pinned sources. See [the build recipe](tools/onnxruntime/README.md). Speech-to-text still uses your configured provider.

The phrase filter draws on [Sacha Arbonel’s noise transcripts](https://huggingface.co/datasets/sachaarbonel/whisper-hallucinations) and [DSP-AGH’s Whisper research](https://github.com/DSP-AGH/ICASSP2025_Whisper_Hallucination). The rules were checked against [Scicom’s comparison with real speech](https://huggingface.co/datasets/Scicom-intl/Whisper-Hallucination). The app uses a small set of built-in rules and never contacts these sources.

## License

[MIT](LICENSE)
