# Voice Keyboard

Voice Keyboard is an open-source Android speech-to-text keyboard with offline dictation and swipe typing. On Android 10+ with 64-bit ARM, tap **Download and start** on first launch to [set up offline dictation](#setup) without an account or API key. On Android 7.0+, you can also use your own server or a provider for automatic speech recognition (ASR).

[**Download the latest stable APK**](https://github.com/rustemar/voice-keyboard/releases/latest/download/VoiceKeyboard.apk) · [Release notes](https://github.com/rustemar/voice-keyboard/releases/latest) · [F-Droid](https://f-droid.org/packages/com.tyraen.voicekeyboard/) · [Website](https://voice.rustemar.dev/) · [FAQ](#faq) · [Source and build instructions](SOURCE.md)

| Choose | What you need | Where your speech goes |
| --- | --- | --- |
| **On this phone** | Android 10+ running on 64-bit ARM (ARM64) and a downloaded or imported speech model | Speech recognition runs offline without an account or API key. [Sending text for editing](#optional-text-provider) is a separate choice. |
| **Use a provider** | Android 7.0+ and your own API key for Groq, Google Gemini, OpenAI, Mistral or OpenRouter | Your selected service or an enabled backup receives the recording. Usage charges may apply. |
| **Use my server** | Android 7.0+ and a compatible speech server, such as a self-hosted Whisper server | Your server or an enabled backup receives the recording. You can use a LAN, a VPN or a server running on the phone. |

**Upgrading?** Your current dictation mode stays selected. Turn on **Advanced settings** to see all controls. [Read the upgrade notes](#upgrading-to-243).

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" alt="Voice Keyboard dictation panel" width="260">
  &nbsp;
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" alt="Letter keys for typing and correcting a dictation" width="260">
</p>

[Setup](#setup) · [Offline dictation](#offline-dictation) · [Gesture typing](#gesture-typing) · [Speech providers](#speech-providers) · [Profiles](#saved-speech-profiles) · [Text editing](#optional-text-provider) · [Dictionary](#personal-dictionary) · [Export and import](#transfer-your-dictionary-or-settings) · [Troubleshooting](#troubleshooting) · [Privacy](#privacy)

## Setup

[Install Voice Keyboard](#installation-and-updates) and open it. On a new installation with Android 10+ and 64-bit ARM, you’ll see **Dictate offline**.

1. **Check the language.** You can change it before downloading. The app shows one recommended model from Hugging Face and its size. Tap **Download and start** and keep the screen open until verification finishes. You can pause and resume the download. If the model is already installed, tap **Continue**.
2. **Enable Voice Keyboard.** Review the microphone notice and grant microphone access. Enable Voice Keyboard in Android’s keyboard list, return to the app and select Voice Keyboard in the picker.
3. **Finish setup.** Tap **Done** to start dictating in other apps. To try it here first, tap the microphone, say a few words and tap again to stop.

### Other options

Tap **Other options** to open the setup wizard for a server or to reach **Advanced settings**. On devices without offline speech, the wizard opens directly. To repeat setup later, turn on **Advanced settings** and tap **Run setup wizard**.

1. **Choose where to transcribe.** For either server option, tap **On a server** first if it appears.
   - Tap **On this phone** and choose your language. The wizard suggests a compatible model, preferring one already on your phone. If you need to download it, check the size and tap **Download**. Keep the screen open until verification finishes.
   - Tap **Use a provider**, choose the [service](#speech-providers) and enter its API key. Tap **Save and test connection**, then **Continue**.
   - Tap **Use my server** and enter [your server’s address, model and authentication settings](#your-own-server). Tap **Save and test connection**, then **Continue**.
2. **Enable voice typing.** Continue through the wizard, review the microphone notice, grant access and enable Voice Keyboard in Android’s keyboard list. For offline setup in the simple view, tap **Use phone for dictation**. Otherwise tap **Finish setup**. You can keep your usual keyboard for typing API keys.
3. **Try a phrase.** Check where new recordings will go, especially if auto-start is on. Tap **Try dictation** or open a text field in another app. To dictate into a text field, choose Voice Keyboard in Android’s keyboard picker. Tap the microphone, speak and tap again to stop. You can also hold the microphone and release it to finish. Tap **×** during recording to discard it.

Both server paths test the connection with a short, generated silent WAV without using your microphone. For a provider example, see the [Groq setup guide](https://voice.rustemar.dev/guides/groq/). For translation or editing in server mode, set up a [text provider](#optional-text-provider) separately.

### Simple and advanced settings

The simple view opens by default. Once you finish setup, you can change the dictation language, try dictation and see where new recordings go. For a server, check the provider name or your own server’s address and any enabled backup.

Tap the search icon in either view. Search by a setting’s label or try **pause duration** or **Termux**. Search only uses built-in labels and keywords.

Turn on **Advanced settings** for the full menu, including model management, server profiles, keyboard options and updates. Turn the switch off to hide the extra controls. Your choices still apply, including automatic recording and any enabled backup.

<a id="upgrading-to-200"></a>

<a id="upgrading-to-201"></a>

<a id="upgrading-to-202"></a>

<a id="upgrading-to-210"></a>

<a id="upgrading-to-220"></a>

<a id="upgrading-to-221"></a>

<a id="upgrading-to-230"></a>

<a id="upgrading-to-231"></a>

<a id="upgrading-to-241"></a>

<a id="upgrading-to-242"></a>

### Upgrading to 2.4.3

Install the signed update over your current installation. Finish any pending recordings first. You can [export settings](#transfer-your-dictionary-or-settings) as a precaution. Uninstalling clears private app data, including downloaded models and saved texts.

- **From 2.4.2, 2.4.1 or 2.4.0** — Your models, languages and settings stay in place. Before recording, check the keyboard status to see which service receives your text if you enabled editing after on-device dictation.
- **From 2.3.2, 2.3.1, 2.3.0 or 2.2.2** — Your models and language choices stay in place. To try another language, open **Dictation language** and search by name or code.
- **From 2.2.1** — Your current layout and any saved choice of left or right for the **Saved texts** buttons carry over. Choose **Keyboard and appearance → Saved text button position → Automatic** to follow the interface language.
- **From 2.2.0, 2.1.0, 2.0.2, 2.0.1 or 2.0.0** — Your dictation mode, models and saved connections carry over on the same supported phone. If **Auto-start recording** is on in server mode, the [microphone key in HeliBoard](#using-it-with-another-keyboard) now starts dictation without a second tap. Turn on **Advanced settings** to see the full menu.
- **From 1.21.0** — Your configured active speech server stays selected. To move dictation offline on a compatible phone, choose **On this phone**, install a model and finish setup. Review automatic recording, backup and text processing settings before dictating.
- **From 2.0.0-alpha.3** — The preview checks for updates only when you tap **Check for updates**. You can install the stable APK from that screen or download it separately. Your existing choice of mode and installed models carry over on the same supported phone. Stable updates skip previews. If you previously enabled automatic checks in 1.21.0, they resume. Open **Advanced settings → Updates and about** to review **Check GitHub for updates**.
- Android version codes are 92 for both 1.21.0 and 2.0.0-alpha.3, 93 for 2.0.0, 94 for 2.0.1, 95 for 2.0.2, 96 for 2.1.0, 97 for 2.2.0, 98 for 2.2.1, 99 for 2.2.2, 100 for 2.3.0, 101 for 2.3.1, 102 for 2.3.2, 103 for 2.4.0, 104 for 2.4.1, 105 for 2.4.2 and 106 for 2.4.3. Android normally blocks installing an earlier APK over this update. The separate Voice Keyboard Local test app has its own data.
- The optional [Android speech service for other apps](#voice-input-for-other-apps) returned in 2.0.0. It requires server mode. If you enabled it in 1.21.0 and then installed a preview, review **Let apps start dictation**. Your earlier permission can apply again in server mode.

### Offline dictation

During [offline setup](https://voice.rustemar.dev/guides/offline/), the app checks your language, RAM, available CPU cores and free storage on the phone. It prefers a compatible model you already have. If you need a download, it estimates which model will suit your phone. Models with a built-in audio sample offer **Test speed** after installation.

For the full model list, turn on **Advanced settings** and open **On-device models → Manage models**. A phone with 2 GB of RAM or more is recommended. [Compare models by language and download size](https://voice.rustemar.dev/guides/models/). The model picker covers [75 dictation languages](tools/local-asr/README.md#choosing-a-language). Search by name or code, or tap **All languages**. Each language shows compatible models and their download sizes. Try Telegram TinyASR when storage is tight, or GigaAM v4 for Russian and English together. Other options include GigaAM Multilingual v2, NVIDIA Parakeet v3 and Whisper. Larger models can need more memory and take longer than the recording itself.

Choose [Cohere Transcribe 2.0 Nano](tools/local-asr/README.md#transcribe-20-nano) for automatic language detection. One 489 MB download covers 14 languages, including Dutch and Vietnamese. You can reuse it when you add another supported language.

Keep the screen open while the app downloads the model from Hugging Face and verifies each file. To [use files you already have](tools/local-asr/README.md#downloading-or-importing-models), tap **Import** in **Manage models**. The speed test uses a bundled recording and runs offline. To compare accuracy, install two models and open **On-device models → Manage models**. Choose **Downloaded** (or **Downloads** if a transfer is incomplete), then **Compare on one recording**. Record up to 30 seconds to see both transcripts on your phone. The app discards the sample after comparison or cancellation and keeps the results out of **Saved texts**.

Before recording, check the status on the idle voice panel. It shows the short name of the selected speech model, the primary provider or **Custom server**. If you allow [editing after on-device dictation](#optional-text-provider), it also shows where the text goes. On the letter keyboard, hold the microphone to see the destination as you start dictation. On a compatible phone, tap the phone or cloud icon to check the destination and choose **On this phone** or **On a server**. You can also switch in settings once you have a selected model and a verified server profile. If a server is active, downloading a model in **Manage models** leaves that server selected. Tap **Use phone for dictation** on the installed model to switch. Saving a server profile alone also leaves the mode unchanged.

**Each recording keeps its original mode.** On-device audio stays on the phone even if recognition fails. Earlier server recordings can still upload after you switch to **On this phone**, including when you tap the [red resend button](#background-dictation-and-recovery).

Under **On-device models**, use **Add language** to save another language and model. Tap the language code beside the microphone to switch, or hold it to choose. Local recordings can last up to ten minutes. With **Transcribe while recording** enabled, GigaAM v4 and Transcribe 2.0 Nano can start processing after 25 seconds. The text appears after you stop.

### Gesture typing

Tap the letter keyboard button on the voice panel and slide across a word without lifting your finger. Hold the language key to choose a layout. Tap it to switch between your last two layouts, even after restarting the app. If there is no second layout yet, the key uses your language settings or opens the layout list.

Look for **↝** beside English, Russian, Arabic, Persian, Hindi and Simplified Chinese (Pinyin). For example, trace **hello** across H, E, L and O, crossing the double letter once. Tap another suggestion to replace the underlined word.

Gestures work offline in both dictation modes, including on devices that use a server for speech. The word lists come with the APK. In password, numeric, terminal and no-suggestions fields, type by tapping. See [how to swipe and correct a word](https://voice.rustemar.dev/guides/gesture-typing/), the [gesture guide](tools/glide/README.md) and [examples in Arabic, Persian, Hindi and Chinese](tools/glide/LANGUAGES.md).

If the letter keys are missing, turn on **Keyboard and appearance → Slide to type**. In the same section, adjust **Capitalize sentences** or **Show letter keys first**. On the letter keyboard, tap the microphone to open the voice panel or hold it to dictate.

## Features

### Voice input

- **Tap or hold.** During recording, the microphone button shows a stop symbol. The status line shows the elapsed time when space allows. Hold the microphone to dictate through pauses, even with auto-stop enabled. Releasing it leaves the text for review.
- **Pause detection.** Tap the timer below Backspace to turn auto-stop on or off, even during recording. Under **Recording and pauses**, adjust the pause from 0.3 to 3 seconds in 0.1-second steps (initially 1.2 seconds). Detection runs locally. Other voices, singing and changing noise can affect it.
- **Hands-free options.** Auto-start begins recording when the keyboard opens. Auto-stop finishes after a pause. **Send after a pause (Beta)** can then send the entire draft, including previously typed text, in either dictation mode. All three are off by default. Manual stops leave the draft for review. Sending depends on the app.
- **Recording feedback.** Adjust sounds and vibration independently. The screen stays on while you dictate unless you disable that option. You can still lock it yourself.
- **Languages.** Configure several dictation languages to show a language key. Tap to cycle or hold to pick one. Built-in formatting hints follow supported languages. Custom prompts stay as written. Language support depends on your speech model.
- **Automatic language detection.** With TinyASR, open **Dictation language → Detect for each recording** and choose additional languages from installed packs. Download or import TinyLID once (about 4 MB). [Detection works offline](tools/local-asr/README.md#detect-a-tinyasr-language-for-each-recording). The keyboard keeps your manual choice when unsure. To use English and Arabic in one recording, select only those two languages and pause between phrases. The keyboard combines them after you stop.
- **Live preview.** With TinyASR, turn on [Live preview](tools/local-asr/README.md#live-preview) in **On-device models** to see words on the keyboard as you speak. The draft can change. The keyboard inserts the final text when you stop. If you switch fields before a transcript arrives, you can find it in **Saved texts**.
- **Your words.** Add names, spelling hints and local replacement rules to your [personal dictionary](#personal-dictionary). For searches, you can drop the final period from single words.
- **Unwanted phrases.** The keyboard can trim stray subtitle credits and checks for speech on the device before discarding phrases like “Thank you” that a model can invent during silence. The filter works without text processing and leaves existing saved texts alone.

#### Background dictation and recovery

- Start the next recording while earlier ones are transcribing. Tap **×** to cancel only the latest unfinished dictation, even during text processing or while it is waiting for retry. Hiding the keyboard can finish and queue a recording. To discard it before upload, tap **×** while recording.
- The keyboard keeps queued audio in private storage. Server recordings can retry automatically after connection failures, rate limits or server errors, even after an app restart. Local recognition failures wait for a manual retry. Retried on-device recordings skip text editing.
- **Tap the red resend button** to retry all eligible waiting recordings from both modes. This can send earlier server recordings even in **On this phone** mode. Correct any rejected key or reinstall a missing model first.
- **Hold the red resend button twice** to delete waiting recordings from both modes. Active retries continue. If more than 50 recordings are waiting after failures, the app can remove the oldest ones, including those that had no connection on the first attempt. See [how the queue works](PRIVACY.md#queued-recordings-and-retries).
- If the original text field is unavailable or the app recovers a recording after a restart, open **Saved texts** from the keyboard counter. Results appear newest first and survive restarts. Inserting or deleting a result removes it. **Copy** puts it on the system clipboard and leaves the saved entry in place.
- **Saved text button position** defaults to **Automatic**. Insert, copy and delete appear on the left in Arabic and Persian interfaces and on the right in other interfaces. Choose **Left** or **Right** to keep the buttons on that side.

### Post-processing

With **On this phone**, you can [allow a text provider](#optional-text-provider) to edit each new transcript using one instruction. Audio stays on the phone. Leave this off for fully offline dictation.

In server mode, select an editing action on the keyboard for each recording. Pending server recordings keep their original editing options. To stop new editing stages for them, [turn off post-processing](PRIVACY.md#transcribed-text). On Android 8+, hold a mode button for a description.

| Mode | What it does |
| --- | --- |
| Fix | Corrects spelling and punctuation and removes filler words. |
| Shorten | Condenses the text while keeping the main points. |
| Emoji | Asks the provider to add at most one emoji when the tone is clear and leave neutral messages unchanged. |
| Rhyme | Rewrites the text as verse. |
| Translate | Translates into the target language shown on the key, such as →EN. |
| Terminal | Generates a shell command for you to review. Enable **Show terminal mode button** to use it. |

**Terminal mode** keeps the result in **Saved texts** for review until you insert or delete it. The preview opens if you are still in the original field with the keyboard visible. By default, ordinary dictation also requires review in Termux, Termius, ConnectBot, JuiceSSH and Android Terminal Emulator. For other terminals, turn on Terminal mode.

**Hands-free dictation in Termux and other supported terminals.** Leave Terminal mode off and turn off **Other settings → Additional features → Review dictation in terminal apps**. The keyboard inserts a single line as dictated, without adding spaces or pressing Enter. Enable **Return to previous keyboard after dictation** to switch back after insertion. A terminal program may act on individual keystrokes immediately.

Line breaks and control characters stay blocked in terminal results and pastes. The keyboard never auto-sends dictation in supported terminals. Results from retries or failed text processing still require review.

Customize the prompts for Fix, Shorten and Emoji. The modes share a temperature setting. The app strips `<think>` blocks from responses and retries without a custom temperature if a model rejects it.

**[Recent dictation context](PRIVACY.md#recent-dictation-context)** is off by default. In server mode, enabling it can send up to five recent server dictations from the same app to your text provider for later edits, even across chats. These can include results you never inserted. Deleting a saved text or switching to offline dictation leaves the in-memory context intact. Turn the option off to clear it. Opening the keyboard in another app also clears it. After 30 minutes without a new entry the keyboard discards it before reuse.

### Keyboard

- **Switch back.** Tap the keyboard icon in the top corner to return to your previous keyboard. If Android has no usable keyboard history, the picker opens. Hold the space bar on the voice panel to switch keyboards. Use Android’s back gesture or button to hide the panel.
- **Send and Enter.** The paper plane sends in supported chats, even when Enter inserts a line break. Other fields can use Ctrl+Enter. Enter follows the field’s action, such as Search, Next or Done. In chats where Enter sends, hold it for a new line.
- **Clipboard history.** Turn on **Save clipboard history** under **Advanced settings → Keyboard and appearance** to show the clipboard icon on both keyboards. Turning it off pauses saving and leaves existing clips available. The most recent copy appears first. Tap the magnifying glass to filter saved text as you type, keeping the newest matches first. Tap a clip to paste, or hold it to edit with the keyboard and tap the disk icon to save. The × cancels editing. You can pause saving, remove a clip or clear the list. The separate one-tap paste bar still follows Android’s current clip. [Storage and limits](PRIVACY.md#clipboard-history)
- **Small edits.** Hold Backspace to delete faster. Punctuation keys remove a trailing space. Dictation adds spacing after words and avoids doubling spaces. The clipboard bar stays available after pasting. It hides the preview for sensitive clips and private fields. **Cut all text** can put the entire field on the system clipboard.
- **Password fields.** The microphone and automatic recording are disabled in password fields. [Termius terminal views](PRIVACY.md#audio) have a specific exception.
- **Compact terminal panel.** Enable a smaller panel in **Other settings → Additional features** for Terminal mode. Expand it during a tap-started recording to keep dictating. Narrow windows retain the full panel.

Open **Other settings → Additional features** to manage these features.

- **Keyboard for quick corrections** includes 15 direct typing layouts plus Simplified Chinese Pinyin. Use [gesture typing](#gesture-typing) on the six marked layouts. Pinyin gestures look up whole words or listed phrases. Tapping the Pinyin keys types Latin letters. For Japanese or Korean conversion, switch to your usual keyboard.
- In server mode, **Actions on selected text** let you proofread, translate or give a custom instruction. This requires a text provider and accepts selections up to 16,000 UTF-16 code units. Some characters, such as emoji, take more than one unit. Enter the instruction with the correction keys or paste it. Choosing an action sends the selection, instruction and reference vocabulary to your text provider. The keyboard checks [surrounding text](PRIVACY.md#optional-correction-tools) locally and excludes it from the request. Review the preview before applying it. **Apply to selection** and **Undo replacement** check that the editor, selection and surrounding text still match. Closing an unapplied preview keeps it in Saved texts.

### General

- Choose from 18 interface languages. Pick a light, dark or automatic theme. Changing the interface language preserves your dictation languages and prompts.
- [Transfer your dictionary and settings](#transfer-your-dictionary-or-settings) between devices or Android users. The default export excludes API keys.
- Use Voice Keyboard [alongside another keyboard](#using-it-with-another-keyboard) and return to it automatically after dictation.
- In server mode, open **Try dictation** to test your connection with a recording. Tap **Stop & Transcribe** within one minute to send it. Leaving the test while recording discards the sample.

## Speech providers

In the [setup wizard](#other-options), choose **On a server** if shown, then **Use a provider**. For an existing connection, turn on **Advanced settings** and open **Servers and backup**. On devices without offline speech, open **Recognition and backup**. Each preset fills in the endpoint and model. You can edit both under **Connection and recognition details**. Availability, pricing and usage limits depend on your provider and account.

| Preset | Default speech model | Get an API key |
| --- | --- | --- |
| Groq (default) | `whisper-large-v3-turbo` | [Groq Console](https://console.groq.com/keys) |
| OpenAI | `whisper-1` | [OpenAI Platform](https://platform.openai.com/api-keys) |
| Mistral | `voxtral-mini-transcribe-3-0` | [Mistral Studio](https://console.mistral.ai/api-keys) |
| OpenRouter | `openai/whisper-large-v3-turbo` | [OpenRouter](https://openrouter.ai/settings/keys) |
| Google Gemini | `gemini-3.5-flash-lite` | [Google AI Studio](https://aistudio.google.com/apikey) |

- **Google Gemini** (1.20.1+) accepts dictation through Google’s [OpenAI-compatible API](https://aistudio.google.com/docs/openai#audio-understanding). Choose a model that accepts audio and returns text. Check [Google’s data use terms](https://aistudio.google.com/docs/terms) before sending audio or text, especially on an unpaid plan.
- **OpenRouter** offers Whisper and Voxtral under **Choose model…**. For other models, select **Other model…** and paste the full ID from the [speech-to-text catalog](https://openrouter.ai/collections/speech-to-text-models), including the provider prefix. Both OpenRouter and the model provider can [process your request](PRIVACY.md#other-providers). Support for [formatting and vocabulary hints](https://openrouter.ai/docs/guides/overview/multimodal/stt#context-prompting) depends on the underlying provider.
- **Mistral** uses Voxtral Mini Transcribe 3. To try Small, enter `voxtral-small-transcribe-3-0`. Mistral requires [a plan with API usage or prepaid credits](https://docs.mistral.ai/admin/billing-usage/usage-limits/).

Choose the server before entering its key. Changing the host, port or HTTP/HTTPS scheme clears the key field in both speech and text settings. The app [saves the key before testing](PRIVACY.md#api-keys), so it can remain on the device after a failed check. Use a direct API address. Voice Keyboard does not follow provider redirects.

**Audio upload format** defaults to **Automatic**. Gemini receives WAV. Other providers usually receive OGG/Opus on Android 10+ or M4A/AAC on older versions. If a provider rejects the format, select **WAV (16 kHz, mono)** in **Connection and recognition details**, tap **Save and test connection**, then open **Try dictation** from the main settings screen. The connection check always uses a silent WAV file. Recordings already queued keep their original format.

### Your own server

In the [setup wizard](#other-options), choose **On a server** if shown, then **Use my server**. Enter the server address and model. In this step you can change **Audio format and prompt (optional)**. When editing an existing profile from the main settings screen, open **Connection and recognition details** instead. See the [self-hosted speech guide](https://voice.rustemar.dev/guides/self-hosted/) for setup instructions.

- **Transcription API** — for servers such as Speaches or LocalAI, enter a base URL like `http://192.168.1.50:8000/v1`. Voice Keyboard appends `/audio/transcriptions`. For whisper.cpp, start its server with `--inference-path /v1/audio/transcriptions`.
- **Chat Completions API** — for servers that accept OpenAI-style `input_audio` in chat messages, enter the full URL ending in `/chat/completions`. Voice Keyboard limits chat audio files to 25 MiB, including for Gemini.

**Private HTTPS servers.** If your server uses a private certificate authority (CA), install its CA certificate in Android settings. Enter the custom HTTPS address and tap **Choose a private CA (optional)**. Compare the full SHA-256 fingerprint with a copy from your server administrator before you confirm. Only install a CA you trust. Other apps on the device may also use certificates installed in Android.

The selected speech profile will trust only that CA for this host and port. The server certificate must still be valid for the name or IP address you enter. To go back to normal verification, tap the selected CA, choose **Use system CAs** and save. Changing the host, scheme or port clears the selection. After importing profiles, select the CA again on the receiving device.

Enter your key, or turn on **Use without an API key** for a server without authentication. This switch hides the key field and omits the authorization header. A previously saved key can remain in the profile. To remove it, clear the field before turning on keyless access and saving. Tap **Save and test connection** in either case.

Keyboard dictation can reach a server running on the phone without a network connection. For a LAN or VPN server, use a local IP address or a hostname that resolves to one. Public endpoints require an internet connection validated by Android. Use HTTPS whenever possible. Plain HTTP exposes your audio, text and any API key to anyone who can intercept the connection.

### Saved speech profiles

Open **Manage profiles → New profile** next to **Recognition profile**. Name the profile, then configure and save its connection. Tap the profile name to switch. Each profile keeps its endpoint, model, key, authentication mode, CA selection and audio format. Dictation languages, the dictionary and text processing settings are shared.

Switching the active profile does not redirect queued recordings. The first upload and an immediate retry can use the original key. When the keyboard [reloads a recording from storage](PRIVACY.md#api-keys), it uses the current key for the same profile and requires the same endpoint, authentication mode and CA selection. Finish pending server recordings before changing the CA or deleting a profile.

#### Automatic backup profile

This option is off by default. If you normally dictate through your own computer, you can have another provider take over when the computer is unreachable. The backup provider can receive your audio and recognition hints automatically and may charge for them.

1. Save and test your usual connection. Next to **Recognition profile**, open **Manage profiles → Automatic backup profile**.
2. If you have only one profile, tap **New profile**. Name it, then save and test its connection. Select your usual profile again.
3. Open **Automatic backup profile**, choose the other profile, check both destinations and tap **Turn on**. Choose **Off** to disable the backup for this primary profile.

- Each new server dictation from the keyboard starts with the primary profile (green circle). If the keyboard cannot connect, it tries the backup (blue diamond). The status line shows which profile handled the recording. The connection check allows about three seconds for a direct connection.
- A slow transcription, a rejected key, a certificate error or a server error keeps the recording with the same provider. Once an upload may have started, the keyboard never switches that recording to a different provider. If neither server can be reached, queued retries use the primary.
- After a switch, the keyboard leaves sending the message to you even if you enabled automatic sending. Commands in terminals go to review.
- The keyboard prepares one file for both profiles. If either needs WAV, both use WAV, which can increase data usage. Microphone tests and voice input requested by other apps use only the active profile.
- Changing either server address, authentication mode or private CA clears the backup selection. After importing speech profiles, set up automatic backup again.

### Optional text provider

Text editing starts off in both modes. Turn on **Advanced settings** and open **Text and vocabulary → Post-processing (optional)**. The two modes share the provider, endpoint, API key, model, temperature and **Fix errors prompt**. You enable each mode separately.

**On this phone**

1. Choose a text provider, enter its API key and review the **Fix errors prompt**. You can write your own instruction.
2. Tap **Save and enable…**. Check the destination and tap **Allow**. For each new dictation, the provider receives your instruction and the final text after local replacements. Audio, partial transcripts, vocabulary lists and recent dictations stay out of the request.

To turn editing off, tap **Stop sending text** on the main screen. Switching modes alone keeps your choice. If editing fails, the keyboard uses the local transcript and skips **Send after a pause**. [Learn how permission and retries work](PRIVACY.md#editing-after-on-device-dictation).

**On a server**

Turn on **Enable post-processing**, choose a text provider and enter its API key. Tap **Save and check key** to send a short test prompt. Choose a [mode on the keyboard](#post-processing) when you dictate.

Both modes support **Anthropic (Claude)**, **OpenAI**, **OpenRouter**, **Groq**, **Mistral**, **DeepSeek** and **Google Gemini**. You can also enter a custom OpenAI-compatible endpoint and model.

The Gemini preset uses `gemini-3.5-flash-lite`. Direct OpenAI requests default to `gpt-6-luna` when **Model** is blank. OpenRouter requires a full model ID such as `openai/gpt-4o-mini`.

**Translation model** applies to both Translate and Rhyme. Selecting a preset in server mode resets this field. Leave it blank to reuse the main model with Gemini or OpenRouter. The field’s hint shows the effective default.

### Personal dictionary

Open **Text and vocabulary → Custom vocabulary** to choose how the keyboard handles names, technical terms and repeated mistakes.

| Section | When to use it | Limit |
| --- | --- | --- |
| Recognition hints | Send names and spellings with server dictations and server microphone tests. Your speech model may ignore them. | 600 characters |
| Post-processing vocabulary | Give your text provider a longer spelling list for server dictation edits and selected-text actions. | 20,000 characters |
| Local replacements | Replace an exact word or phrase on the device, even with text processing off. | 5,000 rules, 100,000 characters total |

Local rules match whole words or phrases regardless of case and preserve the replacement’s spelling. They run once before optional text processing. Replacements never trigger more replacements. In languages without spaces between words, use complete phrases with clear boundaries. Both keyboard dictation modes use these rules. Selected-text actions and [voice input requested by other apps](#voice-input-for-other-apps) skip them.

In either mode, optional text editing sends the corrected transcript, including replacement words. In server mode, recognition hints, post-processing vocabulary and replacement terms used in that transcript can also guide spelling. Terminal mode omits these references. Speech and text requests exclude the full replacement list. Queued recordings keep a private copy of their original dictionary settings for retries.

### Transfer your dictionary or settings

From 1.20.0, you can move settings between devices or Android user profiles. All recognition profiles in the same installation already share one dictionary.

1. Open **Other settings → Export and import**. All three sections are selected by default. To copy only your dictionary, leave just **Dictionary** checked.
2. Tap **Export selected** and choose a private location. The readable JSON file can contain names, custom prompts and server addresses.
3. On the destination, open **Export and import → Choose file to import**. Check the listed servers and uncheck any sections you want to keep unchanged. Review whether the file enables automatic recording, **Send after a pause** or **Use recent dictations as context**. Tap **Import selected** and confirm. Each selected section replaces its current contents, including empty lists.

If **Saved text button position** is **Automatic**, files that include **Keyboard and interface** require version 2.2.2 or later to import. To send a file to an older version, choose **Left** or **Right** before exporting, or omit that section. The previous typing layout stays on this device.

**API keys are excluded by default.** With version 1.20.2 or later on both devices, select **Recognition and post-processing → Include API keys** to transfer them too. The JSON file is unencrypted. Anyone who gets a copy can use the keys, including those for inactive profiles. A key saved in a keyless profile stays out of the export. Save the file in a private local folder that does not sync, transfer it securely and delete unneeded copies.

Importing **Dictionary** or **Keyboard and interface** leaves your keys in place. Finish or discard pending **server** recordings before importing **Recognition and post-processing**. This replaces all speech profiles and text provider settings and turns off sending text from on-device dictation. Pending server recordings cannot use the new profiles, even at the same address. The [import](PRIVACY.md#manual-export-and-import) restores keys from the file if included and clears the old keys otherwise.

If export stops, check the field named in the warning. Keep keys out of prompts and dictionary entries. Server addresses with embedded logins or fragments are unsupported. The default export accepts API version and language parameters. Other server query parameters can contain credentials and require **Include API keys**.

The file excludes recordings, saved texts, recent dictations, logs, crash reports, private CA selections, speech models, model choices and the active dictation mode. The **Advanced settings** switch, microphone permission, voice input for other apps, terminal review and update consent stay on each device.

### Using it with another keyboard

[Enable Voice Keyboard](#setup) and keep your usual keyboard selected. You can switch to Voice Keyboard just for dictation and return to your usual layout afterward.

- **HeliBoard and other compatible keyboards** can switch to Voice Keyboard from their microphone key. This works in both modes without enabling [voice input for other apps](#voice-input-for-other-apps). In HeliBoard, enable the key in the toolbar. If it opens Google voice typing instead, you can disable Google voice typing in Android’s keyboard list. See the [HeliBoard setup guide](https://voice.rustemar.dev/guides/heliboard/).
- **Gboard and Samsung Keyboard** have their own voice input. Switch to Voice Keyboard with Android’s keyboard switcher. In Gboard you can also hold the space bar.

Tap the keyboard icon in the top corner of Voice Keyboard to switch back manually.

#### Start recording and switch back automatically

1. In Voice Keyboard, turn on **Recording and pauses → Auto-start recording**. Then enable **Keyboard and appearance → Return to previous keyboard after dictation**.
2. Tap a text field. Use the keyboard button on Android’s navigation bar to open the list. If a short tap switches to the next keyboard, **press and hold** the button instead.
3. Choose **Voice Keyboard** and start speaking. Recording starts automatically. Voice Keyboard inserts your text and switches back when the queue is empty and any errors or pending retries are resolved.

### Voice input for other apps

The keyboard works in text fields in either dictation mode. A separate Android integration lets other apps request a transcript without opening the keyboard. It is off by default. It requires **server mode**, microphone access and a configured speech profile with no pending connection check. If you choose **On this phone**, switch to Voice Keyboard in the text field to use your local model.

Switching to **On this phone** cancels active requests from other apps. Audio already sent remains subject to your provider’s policy. The app keeps your permission for the next time you use a server. You can turn this off in either mode.

To allow requests, verify your server connection, choose **On a server** where available and open **Other settings → Additional features → Voice input for other apps**. Turn on **Let apps start dictation** and grant microphone access. Then choose the interface your app uses.

- **System speech service** — tap **Android voice input settings** and select **Voice Keyboard** under **Speech → Voice input**. Some manufacturers hide this selector. On some older versions, choosing **None** as the default digital assistant reveals it. This changes your assistant choice.
- **Dictation window** — choose **Voice Keyboard** when Android asks which app to open. This works without changing your assistant, default speech service or keyboard.

If an app such as SwiftKey requests offline recognition, the dictation window asks before recording. Tap **Allow one recording and upload** to send this recording to your saved speech provider, or **Cancel** to leave without recording. The requesting app receives the transcript.

To skip this prompt for all apps that open the window, turn on **Other settings → Additional features → Skip confirmation for offline requests**. This option starts off and resets when you disable **Let apps start dictation**. Direct offline requests to the system speech service are still declined.

The window returns one transcript even when a keyboard asks to split speech at pauses. The calling keyboard inserts the text.

**SwiftKey on Android 17.** If the field stays empty after you dictate through SwiftKey’s microphone, choose Voice Keyboard from Android’s keyboard list. You can [start recording and switch back automatically](#start-recording-and-switch-back-automatically). [plbonneville confirmed this workaround in an earlier version on GrapheneOS](https://github.com/rustemar/voice-keyboard/issues/24#issuecomment-7812257383).

Apps with their own recognizer can bypass both routes. Both routes send audio to the active speech server using the caller’s requested language or the device language by default. They return the final transcript to the caller and skip the backup profile, keyboard vocabulary, replacements, post-processing, recent context, clipboard delivery and delayed retries. Each session allows up to 45 seconds of recording and 45 seconds for the provider request. A pause ends recording automatically. The provider must be reachable. The service declines direct requests for segmented sessions. Neither route supports offline recognition, partial results or audio supplied by the caller.

Voice Keyboard declares Android’s `QUERY_ALL_PACKAGES` permission so the speech service can verify microphone access for any requesting app. Without this visibility, Android can reject a caller that has permission. Voice Keyboard does not enumerate, store or transmit your installed-app list. [These requests](PRIVACY.md#voice-input-for-other-apps) have no access to the focused field, so the keyboard’s password-field protection does not apply.

## Installation and updates

The Android package for Voice Keyboard is `com.tyraen.voicekeyboard`. Offline dictation and gesture typing require version 2.0 or later.

- **[F-Droid](https://f-droid.org/packages/com.tyraen.voicekeyboard/)** manages installation and updates through your F-Droid client. New releases can take longer to appear there.
- **[GitHub Releases](https://github.com/rustemar/voice-keyboard/releases/latest)** offers the latest stable `VoiceKeyboard.apk`. Stable versions skip previews. Automatic checks are off on a fresh install. Open **Advanced settings → Updates and about** to find **Check GitHub for updates** and the manual **Check for updates** button. GitHub updates bypass F-Droid review. You choose whether to download and install them.
- **[Obtainium](https://github.com/ImranR98/Obtainium/releases)** can track the GitHub releases for you. In Obtainium, tap **Add App** and paste `https://github.com/rustemar/voice-keyboard`.

If an in-app download stops or you tap **Cancel**, choose **Update** again to resume it. Clearing the app cache or choosing a different release starts a fresh download. Before opening the Android installer, Voice Keyboard checks the APK size, SHA-256, package name, version and signing certificates. If verification fails, use the same distribution channel you installed from. Keep Play Protect enabled.

## FAQ

**Can I use voice typing without an API key?** Yes. Install a model on a [compatible phone](#offline-dictation), or connect your own server if it accepts requests without a key. Voice Keyboard has no subscription or user account. Hosted services set their own prices and limits.

**Why is “On this phone” unavailable?** Offline speech needs Android 10 or later and a 64-bit ARM app process. Some phones with a 64-bit chip run 32-bit Android. The wizard explains what your device supports. Server dictation and gesture typing work from Android 7.0.

**Can I dictate in airplane mode?** Yes, after installing a compatible model and choosing **On this phone**. Try a short phrase in a notes app first. If you see a cloud icon, new recordings use the selected server and can wait for a connection.

**Why does an offline keyboard request internet access?** The same APK supports model downloads, optional GitHub updates and server connections. You can import a model from a local file and leave automatic checks and [text editing](#optional-text-provider) off. Review any [older queued server recordings](#background-dictation-and-recovery) before switching.

**Can I translate offline?** Translation needs a text provider. The Translate button is available in server mode. For offline corrections, use [local replacements](#personal-dictionary).

**How can I make offline recognition faster?** Open **On-device models → Manage models** and choose **Test speed** or **Test again** for an installed model with a built-in audio sample. Compare scores for the same recording language. A score below 1× means recognition took longer than the recording. Try a smaller model or close other apps to free memory.

## Troubleshooting

- **The keyboard is missing.** Open **Keyboard and appearance** or run the setup wizard, then enable Voice Keyboard in Android’s keyboard list.
- **I can’t type my API key.** Use Android’s keyboard picker and choose your usual keyboard.
- **I see “Microphone permission required”.** Tap the mic again and grant access. If Android has stopped showing permission prompts, allow microphone access on the app settings screen that opens.
- **The connection check says “Not found”.** Verify the endpoint and model ID. A provider can return this error for a retired model.
- **The connection check passes but dictation fails.** Try **WAV (16 kHz, mono)** under **Audio upload format**, save and record a new test. The connection check uses WAV even if your regular recordings use a different format.
- **The red recording counter stays visible.** Reinstall a missing local model or correct a rejected key first. [Retry and delete controls](#background-dictation-and-recovery) act on waiting recordings from both modes. A tap can upload earlier server recordings even in offline mode.
- **My dictation didn’t appear.** Tap the **Saved texts** count on the keyboard. Switching fields or an editor that hides the surrounding text can prevent insertion. Open the field you want, then use **Insert** or **Copy**.
- **Termius reports a password field.** Update Voice Keyboard to 1.9.10 or later. On older versions, enable **Termius Settings → Terminal → Experimental Keyboard Support**.

## Privacy

- **On this phone** keeps audio on the device. The keyboard sends new transcripts to a text provider only with [your permission](PRIVACY.md#editing-after-on-device-dictation). The app you type into can still use or send the inserted text. [Model downloads](PRIVACY.md#on-device-dictation) contact Hugging Face and its delivery services.
- **On a server** sends audio to the selected speech server or an [authorized backup](#automatic-backup-profile) if the primary is unreachable before upload. It receives the whole recording, including background sounds, and any recognition hints. See [how Groq handles recordings](PRIVACY.md#groqcloud) for retention, training and the Zero Data Retention setting.
- **On your device**, the keyboard saves queued audio privately. [Uploads and retries](#background-dictation-and-recovery) can continue after you close the keyboard. The app deletes queued audio after inserting or saving the result. Saved texts stay until you insert or delete them.
- **[Text processing](PRIVACY.md#transcribed-text)** is off by default. When you use it, your text provider receives the transcript or selected passage, instructions and applicable spelling references. [Recent context](PRIVACY.md#recent-dictation-context) requires a separate opt-in and applies only to server dictation edits.
- **No ads, analytics or telemetry.** The app shows a microphone notice before requesting Android permission. See the [full privacy policy](PRIVACY.md) for storage, permissions and provider data use. Review [logs](PRIVACY.md#diagnostic-log) and [crash reports](PRIVACY.md#crash-reports) before sharing them, especially after an upgrade.

## Building from source

For the complete APK, follow the [source and build instructions](SOURCE.md). The [2.4.3 application snapshot](https://github.com/rustemar/voice-keyboard/archive/refs/tags/v2.4.3.zip) contains the app, build scripts and a manifest. The restoration tool verifies and extracts 128 unchanged dependency files from the [shared source archive](https://github.com/rustemar/voice-keyboard/releases/download/preview-2.0.0-alpha.3/VoiceKeyboard-2.0.0-alpha.3-source.zip). It ignores the older application code in that archive.

For a quick development build of the server keyboard, use JDK 17 and Android SDK Platform 34. Set `ANDROID_HOME` or specify `sdk.dir` in `local.properties`.

```bash
./gradlew testDebugUnitTest assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/VoiceKeyboard.apk`. Use the release instructions above to include the on-device engines and gesture dictionaries.

## Third-party components

Pause detection and phrase filtering use [Silero VAD](https://github.com/snakers4/silero-vad) by the Silero Team and [ONNX Runtime](https://onnxruntime.ai/) by its contributors. Both use the MIT license. The detector runs locally in both dictation modes. See the [bundled notices](app/src/main/assets/third_party/) for source revisions, model checksums and licenses.

The APK also contains the [on-device speech engines and notices](app/src/localPreview/assets/third_party/) and [gesture dictionaries](app/src/glidePreview/assets/glide/NOTICE.txt). Downloadable speech models retain their publishers’ licenses.

The phrase filter draws on [Sacha Arbonel’s noise transcripts](https://huggingface.co/datasets/sachaarbonel/whisper-hallucinations) and [DSP-AGH’s Whisper research](https://github.com/DSP-AGH/ICASSP2025_Whisper_Hallucination). The rules were checked against [Scicom’s comparison with real speech](https://huggingface.co/datasets/Scicom-intl/Whisper-Hallucination). The filter uses built-in rules and never contacts these sources.

## License

The combined Voice Keyboard APK with TinyASR is distributed under the [GNU General Public License, version 3](COPYING), without warranty. The original Voice Keyboard source remains separately available under the [MIT License](LICENSE). TinyASR uses [GPL version 3 or later](app/src/localPreview/assets/third_party/tinyasr-NOTICE.txt). See [corresponding source](SOURCE.md) for the application, dependencies and build scripts.
