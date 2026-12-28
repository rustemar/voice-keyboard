# Privacy Policy

**Voice Keyboard** is an [open-source Android keyboard](https://github.com/rustemar/voice-keyboard). Version 2.0.0 supports [on-device dictation](#on-device-dictation) on Android 10+ running on 64-bit ARM. You can also use a provider or your own speech server on Android 7.0+.

_Last updated 2026-12-28_

## At a glance

- **On this phone** keeps new dictations on your device. You can [download a model](#on-device-dictation) from Hugging Face or import it from a file. **Upgrading with a configured active server keeps that server selected.** Check the mode before dictating.
- In server mode your [speech provider](#audio) receives the whole recording, including background sounds, and any recognition hints. The default server preset is [GroqCloud](#groqcloud). You can explicitly allow an [automatic backup profile](#automatic-backup-profile) to receive new keyboard dictations when the primary server is unreachable.
- Switching modes affects new recordings. [Earlier server recordings](#queued-recordings-and-retries) can still upload or retry while you use on-device dictation.
- The keyboard saves recordings privately on your device while it processes them. Uploads and retries can continue after you close the keyboard. [Saved texts](#saved-dictations) stay on your device until you insert or delete them.
- [Text editing](#transcribed-text) is off by default. When you use it, your text provider receives the transcript or the passage you select, editing instructions and applicable spelling references. [Recent dictations](#recent-dictation-context) require a separate opt-in.
- [Voice input for other apps](#voice-input-for-other-apps) is optional. It requires server mode, a verified connection and your permission to let other apps start dictation.
- No ads, tracking, analytics or telemetry. [Diagnostic logs](#diagnostic-log) stay on your device unless you share them.
- Android backup and automatic device transfer are disabled for app data. You can manually [export selected settings](#manual-export-and-import) to a file. API keys are excluded unless you explicitly include them for that export.

## Data the app handles

### Audio

Tap or hold the microphone to start dictation. With auto-start enabled, opening the keyboard can start a recording. To discard a recording before sending it, tap **×** while recording. Hiding the keyboard can finish the recording and queue it for transcription.

Voice Keyboard blocks recording in password fields. Termius marks its terminal as a visible password field to suppress suggestions. The keyboard allows dictation in that specific terminal view and still blocks it in Termius credential fields. Avoid dictating secrets in a terminal.

In server mode your speech provider receives the entire completed audio file. The request can include a language, a prompt and [recognition hints](#personal-dictionary). It uses HTTPS unless you set a plain `http://` address. With **Use without an API key** enabled for your own server, speech requests omit the authorization header.

The keyboard detects pauses and helps filter unwanted phrases during silence with Silero VAD and ONNX Runtime. Detection runs on your device even when automatic stopping is off. A flag indicating whether the recording was quiet stays with the queued recording for retries. The detector does not remove background sounds from the file.

The separate server microphone test in settings sends audio and any recognition hints only when you tap **Stop & Transcribe**. Cancelling, leaving the screen while recording or reaching the one-minute limit discards the unfinished test without sending it.

#### On-device dictation

To dictate offline, choose **On this phone** in the setup wizard on a supported device, install a speech model and finish setup. When you update from 1.21.0 with a configured active server, the keyboard continues to use that server until you switch modes. An update from 2.0.0-alpha.3 on the same supported device keeps your existing mode. Check the destination and auto-start setting before recording.

On a compatible phone, tap the phone or cloud icon on the voice keyboard to see the current mode and choose **On this phone** or **On a server**. Opening the menu leaves the current mode unchanged. Once you select an installed model and verify your server profile, you can also switch modes in one tap on the main settings screen.

Switching to a server allows the keyboard to send new recordings to the active server or its [backup](#automatic-backup-profile) if you enabled one. Your saved text processing settings apply again. Downloading a model or saving a server profile does not switch modes. [Earlier recordings](#queued-recordings-and-retries) keep their original destinations.

The keyboard chooses the destination before opening the microphone. For on-device dictation, it uses the selected model and language, applies local replacement rules and inserts the result or keeps it in [Saved texts](#saved-dictations). GigaAM v4 can start transcribing while you record. The keyboard sends neither audio nor transcripts from these dictations to speech or text providers. This also applies to Telegram TinyASR, which runs on the phone without a Telegram account. Remote text editing and selected-text actions are unavailable in this mode. The app where you insert text can still receive and send it.

When you start or resume a model download, [Hugging Face](https://huggingface.co/privacy) and its delivery services can see your IP address and the requested model files. The keyboard sends no recordings, transcripts or provider keys with these requests. You can also import files through Android’s document picker. A cloud storage provider you choose may download them. The app checks each file’s size and SHA-256 digest and keeps models and paused downloads in private storage excluded from Android backup. You can delete them in model settings.

After a download or import, the app can test recognition speed using a bundled Google FLEURS recording. This test uses no microphone or network. Speed results, the most recent model name and timing information stay on your device. If you choose to compare models on your voice, the app records up to 30 seconds, shows each transcript locally and discards the temporary recording after the comparison or cancellation. It does not add these transcripts to Saved texts.

#### Automatic backup profile

This option is **off by default** and applies only to server dictation. With two or more configured profiles, you can select a backup for a particular primary profile. When you confirm the choice, you allow the keyboard to send new recordings, language, prompt and recognition hints directly to that backup if it cannot connect to the primary. The backup provider’s charges and data policies apply. The keyboard uses the backup’s own authentication and certificate settings. This permission does not apply to recordings already waiting for retry, connection tests, microphone tests or voice input requested by other apps.

The keyboard tries one backup only before an upload could have started. A slow response or failed certificate check cannot trigger a switch. Once either server may have received audio, all retries stay with that server. Choosing **Off** prevents further backup attempts, including retries waiting for that backup. It cannot recall data already sent. Importing speech profiles clears backup selections.

#### Queued recordings and retries

The keyboard records to the app’s private cache. It saves completed recordings and retry settings in private app storage before processing the queue. Uploads can continue after you close the keyboard or resume after the app restarts. The app deletes queued audio after it inserts the result or saves it in **Saved texts**. A crash or a failure to prepare the recording can leave a temporary file in the private cache.

Changing modes leaves earlier recordings assigned to their original mode. A server recording can still upload and use optional text processing after you switch to **On this phone**. An on-device recording stays local even if recognition fails or you switch to a server. If its model is missing, reinstall that model before retrying. Finish pending recordings before deleting models or replacing speech profiles.

- Temporary connection failures, timeouts, rate limits and server errors can trigger automatic retries. If the result cannot be saved, the same recording may be sent again. A rejected key requires your attention. Correct it in the affected speech profile and tap the red resend button.
- Tap **×** to cancel the newest unfinished dictation. Earlier recordings continue. To delete recordings waiting for retry, hold the red resend button twice. This skips active retries. Neither action can recall data a provider has already received.
- If more than 50 recordings are waiting after failures, the app can remove the oldest ones. A failed attempt counts even if the device was offline and no audio reached the provider.

### GroqCloud

If you choose the default server preset, your recordings go to Groq’s Whisper transcription API using your key. [Groq says](https://console.groq.com/docs/your-data) it normally does not retain recordings or transcripts. To investigate failures or abuse it may log them for up to 30 days, or longer if legally required. Its [Trust Center](https://trust.groq.com/faq) says Groq does not use customer data to train models for its own purposes.

An organization administrator can turn on **Zero Data Retention** in [Groq Data Controls](https://console.groq.com/settings/data-controls) to disable that logging. Groq still collects usage metadata without the contents of requests or responses. This setting affects Groq only. It leaves the keyboard’s local queue and any other provider’s settings unchanged.

### Other providers

Each service sets its own retention and training policies. Check the terms for the API, model and account you use, including any service that processes requests on behalf of your chosen provider. For a server you run, check its logging and storage settings.

- Speech or text processing can use [OpenAI](https://openai.com/policies/privacy-policy), [Mistral](https://mistral.ai/terms/#privacy-policy), [OpenRouter](https://openrouter.ai/privacy) or [Google Gemini](https://aistudio.google.com/docs/terms).
- Text processing also supports [Anthropic](https://www.anthropic.com/legal/privacy) and [DeepSeek](https://platform.deepseek.com/downloads/DeepSeek%20Privacy%20Policy.html).

The Gemini speech preset sends WAV audio to Google. The separate Gemini post-processing preset sends text. Google may use content submitted through its unpaid services to improve products. Check the terms for your region and billing status before using Gemini. Avoid sending personal, sensitive or confidential content through unpaid services.

### Transcribed text

After transcription, the keyboard applies your local replacement rules. In server mode, if you use Fix, Shorten, Emoji, Rhyme, Translate or Terminal, it sends the text to your chosen text provider using your API key. The speech and text providers can be different. The text provider receives no audio from this step.

The keyboard inserts the result into the original field when possible or keeps it in [Saved texts](#saved-dictations). The receiving app handles inserted text under its own policies. If you enable **Send after a pause (Beta)** (off by default), supported chat apps can send the entire draft, including text already in the field.

For server recordings, the keyboard checks your current post-processing settings before each stage, including when a queued recording resumes. Turning off post-processing stops new stages. It cannot recall data already sent. If the provider or credentials change during processing, the keyboard keeps the text it already has. Local replacement rules can still correct the recognized words before insertion.

### Personal dictionary

Recognition hints are stored locally and sent with server dictations and server microphone tests. Your speech model may ignore them. They also supply spelling references to supported post-processing modes and selected-text actions. The separate post-processing vocabulary goes only to your text provider. Terminal mode omits these spelling references.

Local replacement rules are stored privately and applied on the device once after keyboard recognition, before optional post-processing. The rule list is not sent to either provider. When a post-processing mode is used, the text provider receives the corrected transcript. Replacement terms actually used in it also serve as spelling references, except in Terminal mode. Local rules do not run on selected-text actions or the separate Android speech-recognition service.

Unsent keyboard recordings retain a private snapshot of these settings for consistent retries. Recordings queued before the new dictionary features were added retain their original recognition hints. Later vocabulary and replacement rules do not apply to these recordings. The private dictionary and snapshots are excluded from Android backup and automatic device transfer. Uninstalling the app removes these private copies. Clearing the dictionary does not change snapshots attached to recordings already waiting to be retried. Deleting those recordings removes their snapshots.

### Saved dictations

Terminal mode always sends results to **Saved texts** for review. Closing the preview keeps the result there. Inserting or deleting it removes the saved entry. Ordinary dictation in recognized terminal apps follows the same rules by default. Turning off **Review dictation in terminal apps** allows direct insertion of single-line dictation into the original terminal. Blocked or rejected results stay in **Saved texts**.

Just before delivering a finished dictation to the keyboard’s current editor, the app temporarily saves its text in private storage. A successful insertion clears that copy. If the process stops during delivery, the text is available in **Saved texts** after restart.

If the original editor is no longer available when a keyboard dictation finishes, the completed text is saved in the app's private storage. Each result remains available through **Saved texts** on the keyboard until you insert it or explicitly delete it. There is no automatic expiry. These saved results survive app restarts, are excluded from cloud backup and device transfer, and are deleted if you uninstall the app. Only tapping **Copy** writes a saved result to the system clipboard. You can still use the saved result afterward. Other apps may read text you explicitly copy according to Android's clipboard rules.

### Optional correction tools

While the keyboard is visible in an editor, the clipboard bar can show a short plain-text preview of the first clipboard item. It shows a generic paste action for clips marked sensitive, password fields and fields requesting no personalized learning. Building the preview does not open linked documents. Tapping Paste reads the current clipboard.

The basic letter layout types directly into the focused editor. It does not send typed keys to a server or collect a typing history. Its selected layout is stored privately on the device and remains independent of interface and dictation languages. The layout menu prioritizes layouts with gesture support.

**Slide to type** matches gestures against bundled dictionaries for English, Russian, Arabic, Hindi and Simplified Chinese (Pinyin). This works without a speech model in either dictation mode. In eligible fields it can read up to 26 characters before the cursor to identify the previous English or Russian word and rank suggestions. **Capitalize sentences** can read the same amount to detect sentence starts. Both features process this context on the phone and keep no history of gestures or surrounding text.

In server mode, the keyboard reads the text you select for editing. It keeps short snippets on either side in memory on your device to verify the destination. Your text provider receives only the selected passage, your editing instruction and reference vocabulary. The keyboard excludes password fields and leaves the selection out of recent-dictation context.

Review the preview before applying a replacement. The keyboard checks the editor, selection and text again before **Apply to selection** or **Undo replacement**. Closing a completed preview without applying it keeps the result in **Saved texts**. Tap **Copy result** to write to the system clipboard or paste from it for a custom instruction. Neither happens automatically.

### Recent dictation context

**Use recent dictations as context** is optional and **off by default**. When enabled, the app keeps up to 5 of your own completed server dictations in RAM. It excludes Terminal mode and on-device dictations. Each is limited to 1,000 UTF-16 code units. This context buffer is never written to disk or restored after the app process restarts.

The app sends this additional text to your chosen post-processing provider with subsequent post-processing requests. It does not read conversations or other text from the receiving app to build this history. Context is scoped to the app, so switching between chats in the same app can reuse earlier dictations.

The buffer is cleared when you open the keyboard in another app, enter a password field or a field that requests no personalized learning, turn off context or post-processing, save a different post-processing provider or endpoint, or restart the app process. After 30 minutes of inactivity, the keyboard discards this context before using it again. The provider's own policy governs text already sent to it.

### Voice input for other apps

This separate integration is **off by default**. It requires server mode, a verified speech profile and microphone access. In **Other settings → Advanced settings**, you can turn on **Let apps start dictation**. Compatible apps can then request speech recognition through the Android speech service or a visible dictation window. You choose the default recognition service in Android settings. Some apps select a service themselves.

Voice Keyboard sends the recording to your active speech server and returns the transcript to the requesting app. The server must be reachable. This integration skips the backup profile. Switching to **On this phone** cancels active requests from other apps and blocks new ones. It cannot recall audio already sent. To use a local model, choose Voice Keyboard in the text field.

Your permission to let other apps start dictation stays on this device. It can apply again when you return to server mode or upgrade from a preview that omitted this integration. Turn off **Let apps start dictation** to revoke it in either mode.

If another app requests offline recognition, the dictation window asks before recording. **Allow one recording and upload** allows Voice Keyboard to send audio to the saved provider for that attempt. Cancelling the prompt leaves the microphone off. **Skip confirmation for offline requests** in Advanced settings lets all apps that open this window skip the prompt. This option is off by default, stays on this device and resets when you disable **Let apps start dictation**. The speech service declines direct offline requests even when this option is on.

The window can return a single transcript when a keyboard asks to split speech at pauses. Both the window and the service reject requests to use an external audio source before starting microphone capture. Diagnostics can include the request category and outcome. They omit the calling app’s request data and the transcript.

These requests do not use keyboard post-processing, custom vocabulary, recent dictations, clipboard delivery, or the keyboard’s saved-recording queue. Temporary audio is deleted on success, failure, cancellation or session teardown and is never retained for a later retry. A pause ends recording automatically, and capture and network operations have time limits. Cancelling stops local processing. Audio already received by your provider remains subject to its policy.

The service uses Android’s caller permissions and attribution checks. It receives a recognition request without access to the requesting app’s focused field or chat history. The keyboard’s password-field detection does not apply to this interface. On modern Android, microphone access is attributed to the requesting app through the platform API. Apps that use their own fixed recognition engine are outside this integration.

The app declares `QUERY_ALL_PACKAGES`, which allows package visibility on Android 11 and newer. Android’s speech-service permission checks need this visibility to verify microphone grants for arbitrary requesting apps. Without this visibility, Android can reject a hidden caller that has microphone permission. Voice Keyboard does not enumerate, store or transmit a list of installed apps. The permission does not enable the integration or grant microphone access. Android’s microphone permission and attribution checks still apply.

### API keys

The app stores API keys privately on your device in Android’s `DataStore`. It sends each key only to the API endpoint you configured for it. It excludes keys from logs, Android cloud backup and automatic device transfer.

When loading or editing a connection, the settings screen checks the key’s destination locally. Changing the host, port or HTTP/HTTPS scheme clears the key field. Opening settings alone does not send a key to a provider for validation. Speech and text requests do not follow redirects.

Saved speech profiles keep their authentication settings in the same private settings store. Queued audio keeps the assigned transcription endpoint, model, authentication mode, CA selection and profile identifier. On a switch to the backup the keyboard updates these details before uploading and retains the primary profile identifier to recheck your permission. A retry requires the same endpoint, authentication mode and CA selection. If the profile uses key authentication, the retry reads its current API key.

Uninstalling the app deletes its private copy of the keys. It leaves any [exported files](#manual-export-and-import) in your storage.

### Settings

Voice Keyboard stores speech profiles, dictation languages and text processing settings locally in Android’s `DataStore`. It keeps your theme, interface language, advanced options and the selected dictation mode in private `SharedPreferences`. Both are excluded from cloud backup and device transfer.

### Manual export and import

**Export and import** writes the saved sections you choose to a readable, unencrypted JSON file through Android’s document picker. The dictionary can include names and replacement rules. Other sections can include keyboard preferences, speech profiles, server addresses and custom prompts. Keep secrets out of text fields and server addresses. The file excludes recordings, saved dictations, recent context, logs, crash reports, permission decisions, private CA selections, the terminal review setting and update consent.

**Include API keys** is off by default. With **Recognition and post-processing** selected, you can turn it on for one export. The file then includes keys for all speech profiles that use key authentication, including inactive profiles, and the saved post-processing key. Custom server addresses may also contain credentials. **Anyone with the file can read and use these keys.**

Voice Keyboard does not upload the file. For an export with keys, the app requests local storage from Android. Your storage provider or a synced folder may still copy the file off your device. Choose a private location, transfer the file securely and delete copies you no longer need.

Importing only the dictionary or keyboard leaves existing keys in place. Importing **Recognition and post-processing** replaces all profiles and text provider settings. It restores keys from the file if included and clears the previous keys otherwise. Check the listed servers before confirming. Future dictations can send audio, text and credentials to those servers.

The export excludes the dictation mode, on-device speech models and model choices. Importing profiles leaves the selected mode unchanged. Check each imported connection before using it for dictation.

### Diagnostic log

The diagnostic log stays on your device unless you choose to share it. Entries can include timestamps, device model, Android version, recording duration, language, transcript length and error codes. The app periodically trims the log to the latest 500 lines. In **Other settings**, open **Logs** or **Tests and diagnostics** to save a copy, share it or clear the private log. Clearing the log leaves any copies you saved or shared.

**Versions through 1.20.6.** From 1.15.0 through 1.20.6, the app can log the receiving app’s package name and text field settings, even with automatic sending off. Logs carried over from before 1.11.0 can contain snippets of dictation. Versions before 1.13.0 could log exception messages. To collect fresh diagnostics, clear the log first, reproduce the problem and review the saved copy before sharing it.

**Starting with version 1.20.7.** The app starts a separate log after upgrading from 1.20.6 or earlier. New send events omit app names, package names and field settings. Save and Share use only the new log. The old private log is removed when you clear the log or when a scheduled trim finds at least 500 lines in the new one. New entries exclude audio, dictated or selected text, API keys, provider response bodies and exception messages.

### Crash reports

If the app crashes, an uncaught‑exception handler writes a single crash report (timestamp, thread ID, device model, Android version, exception types and stack frames) to the app's private storage. Exception messages are excluded, including those in nested and suppressed exceptions. The trace is bounded to keep a malformed exception chain from growing the report indefinitely. On next launch you are shown a dialog offering to **share** or **save** that report so you can pass it to the developer for debugging. There is no automatic upload — the report only leaves your device if you explicitly share it.

The pending crash file is deleted whether you choose to save it or not.

## Permissions

The following permissions apply to the 2.0.0 release. The [alpha.3 privacy policy](https://github.com/rustemar/voice-keyboard/blob/preview-2.0.0-alpha.3/PRIVACY.md) describes the earlier preview, which omitted voice input for other apps.

| Permission | Purpose |
|---|---|
| `RECORD_AUDIO` | To capture speech for keyboard dictation, a settings test, model comparison or an explicitly enabled Android speech-recognition request. Recording ends when you finish or cancel. Requests from other apps also stop after a pause or a time limit. |
| `QUERY_ALL_PACKAGES` | To let Android’s speech-service permission checks verify microphone grants for any requesting app. The app does not enumerate, store or transmit your installed-app list. |
| `INTERNET` | To contact providers for connection checks, server transcription and optional text editing. The app also uses it for model downloads and optional GitHub updates. |
| `ACCESS_NETWORK_STATE` | To check connectivity before sending queued recordings and retry when the network changes. |
| `REQUEST_INSTALL_PACKAGES` | To open the Android installer for a verified update you choose to download. You decide whether to allow installation from this source and whether to install the APK. |

The app requests no access to contacts, SMS, location, photos or device identifiers. Import and export use Android’s document picker for the file you choose.

## Ads, analytics and tracking

- No analytics SDK (no Crashlytics, Firebase Analytics, Sentry, Amplitude, Mixpanel, etc.).
- No advertising. The app shows no ads and contains no ad SDK.
- No tracking. The app does not collect, sell or transmit advertising IDs or device identifiers.
- No account. The app has no sign‑up, no login, no user account.
- No telemetry. The app does not send usage reports to the developer.

### Network requests

Selecting a preset fills in connection details locally. The keyboard connects to the services you configure when you check a connection or use a feature.

- **Speech provider** (default `api.groq.com`) for transcription, including retries. **Save and test connection** sends a short, generated silent WAV without using your microphone.
- **Text provider** (default `api.anthropic.com`) for optional editing. **Save and check key** sends a short test prompt.
- **Hugging Face** and its delivery services for [model downloads](#on-device-dictation) you request.
- **GitHub** for [optional update checks and downloads](#updates).

Every built-in address uses HTTPS. If you configure a plain `http://` address, your audio, text and any API key sent there travel unencrypted. The settings screen warns about plain HTTP except for localhost and loopback IP addresses.

For a custom HTTPS speech server, you can select one private certificate authority (CA) installed in Android. The app reads the certificates locally when you open the picker and checks the selected CA before each request. It stores the SHA-256 fingerprint and server address locally in the profile and with pending recordings. Only that CA can authenticate the chosen server in this profile. Removing it from Android blocks further requests using that selection. Built-in providers, text processing and GitHub updates keep Android’s normal system trust settings.

You can inspect the [shared source code](app/src/main) and the [model manager and speech engines](app/src/localPreview).

## Updates

**Stable builds** check for newer stable versions and skip previews. Automatic checks are **off by default**. Once you have acknowledged the microphone notice, the app can ask whether to check GitHub when you open settings. You can change your choice with **Check GitHub for updates** or tap **Check for updates** manually.

The 2.0.0-alpha.3 preview made manual checks only. If you enabled automatic GitHub checks in an earlier stable version, the saved preference applies again when you install 2.0.0.

Each check requests `https://api.github.com/repos/rustemar/voice-keyboard/releases?per_page=100`. If an update is available, the app shows the release notes and explains that GitHub downloads come directly from the developer and bypass app store review. You decide whether to download the APK.

Cancelling or losing the connection may leave a partial APK in the app’s private cache. A new tap on **Update** can request just the missing bytes from GitHub or reuse a complete cached file. Android can clear this cache. Downloading a different release clears the old update files.

Before opening the Android installer, the app checks the full file against the size and SHA-256 published by GitHub. It verifies the package name, expected newer version and current signing certificates. Stable updates require a higher Android version code. Only a verified APK is shared with the Android installer.

[GitHub’s privacy policy](https://docs.github.com/en/site-policy/privacy-policies/github-general-privacy-statement) applies to these requests.

## Children

The app is not directed at children under 13. Recordings and text can contain personal information. Consider who may be heard in a recording before sending it to a provider.

## Changes to this policy

If this policy changes in a way that affects what data leaves your device, the change will be reflected in this file (`PRIVACY.md`) in the repository, and noted in the release that introduces the change.

## Contact

For questions, concerns or false-positive reports, open an issue at <https://github.com/rustemar/voice-keyboard/issues> or email <hukutu4.eth@gmail.com>.
