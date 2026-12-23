# Privacy Policy

**Voice Keyboard** is an Android keyboard (input method) that converts speech to text using third‑party transcription APIs. This document describes what data the app handles, where it goes, and what stays on your device.

_Last updated: 2026‑12‑17_

## TL;DR

- The app does **not** collect, sell, or transmit any analytics, telemetry, advertising IDs, or device identifiers.
- Audio you record is sent **only** to the speech‑to‑text provider you configure (Groq, OpenAI, Mistral, OpenRouter, Google Gemini or any OpenAI‑compatible endpoint, including a server of your own). Requests use your API key when the speech profile uses key authentication.
- Optional post‑processing sends the transcribed text to the language‑model provider you configure (OpenAI, Anthropic, or an OpenAI‑compatible one such as OpenRouter, Groq, Mistral, Google Gemini or DeepSeek), again using **your own API key**. Recent dictations are included as context only if you enable that separate option, which is off by default.
- Optional **selected-text actions** send the passage you explicitly select, together with the chosen editing instruction and your reference vocabulary, to your configured post-processing provider. This beta is off by default; requests start only after you choose an action, and results require review before replacement.
- Android backup and automatic device transfer are disabled for app data. You can manually [export selected settings](#manual-export-and-import) to a file. API keys are excluded unless you explicitly include them for that export.
- The app is open source: <https://github.com/rustemar/voice-keyboard>.

## Data the app handles

### Audio

For keyboard dictation, when you press the microphone button (or open the keyboard with optional auto-start enabled), the app records audio from the device microphone and sends it to the transcription endpoint you configured in settings (by default, Groq Whisper). In the keyboard, password fields disable the microphone and auto-record. The request travels over HTTPS unless you configure a plain `http://` address (see below). When you enable **Use without an API key** on a profile for your own server, the app sends its speech requests without an authorization header. The keyboard captures audio in its private cache. Before the first transcription attempt, it saves the queued audio and the settings needed to retry in private app storage. If the process stops during recognition, the queue can resume after restart and place the result in Saved texts. The app deletes completed audio after inserting or saving the text. A recording that could **not** be transcribed or whose result could not be saved is kept in the app's private storage. If the cause was an unavailable provider connection, it is resent automatically once that connection returns and deleted after successful delivery; if the provider rejected it (wrong key, provider error), it waits until you tap the resend key. Either way you can delete every unsent recording from the keyboard by holding the resend key twice. Nothing leaves the device meanwhile.

The separate microphone test in settings sends audio only when you tap **Stop & Transcribe**. Cancelling, leaving the screen while recording or reaching the one-minute limit discards the unfinished test without sending it.

Keyboard dictation uses a bundled, on-device speech detector (Silero VAD with ONNX Runtime) for optional stopping after a pause and for filtering unwanted phrases during silence. The detector processes microphone samples locally, even when automatic stopping is off. The queue saves a yes/no flag with each recording so retries can apply the same filter. The flag stays on your device and is deleted with the queued recording. The configured transcription provider still receives the recording. Temporary raw PCM files used during recording and encoding stay in the app’s private cache.

The app does **not** receive a copy of the audio after sending — handling and retention of submitted audio is governed by the policy of the provider you choose:

- Groq: <https://groq.com/privacy-policy/>
- OpenAI: <https://openai.com/policies/privacy-policy>
- Mistral: <https://mistral.ai/terms/#privacy-policy>
- Google Gemini: [Gemini API terms and data use](https://aistudio.google.com/docs/terms)

The Gemini speech preset sends WAV audio to Google. The separate Gemini post-processing preset sends text. Google may use content submitted through its unpaid services to improve products. Check the terms for your region and billing status before using Gemini. Avoid sending personal, sensitive or confidential content through unpaid services.

### Transcribed text

For keyboard dictation, the text returned by the transcription provider is inserted into the app you are typing in (as if you typed it yourself). If you enable a post‑processing mode (Fix, Shorten, Emoji, Rhyme, Translate, Terminal), the transcribed text is additionally sent to the post‑processing provider you selected using your own API key, and the cleaned‑up text replaces the original.

- Anthropic: <https://www.anthropic.com/legal/privacy>
- OpenRouter: <https://openrouter.ai/privacy>
- DeepSeek: <https://platform.deepseek.com/downloads/DeepSeek%20Privacy%20Policy.html>

The keyboard checks your current post-processing settings before each stage, including when a queued recording resumes. Turning off post-processing stops new stages. It cannot recall data already sent. If the provider or credentials change during processing, the keyboard keeps the text it already has. Local replacement rules can still correct the recognized words before insertion.

### Personal dictionary

Recognition hints are stored locally and sent with keyboard audio when supported by the speech provider. They also supply spelling references to supported post-processing modes and selected-text actions. The separate post-processing vocabulary is sent only to your text provider when you use a supported keyboard processing mode or selected-text action; Terminal mode omits these spelling references.

Local replacement rules are stored privately and applied on the device once after keyboard recognition, before optional post-processing. The rule list is not sent to either provider. When a post-processing mode is used, the corrected transcript is sent as text; replacement terms actually used in it also serve as spelling references, except in Terminal mode. Local rules do not run on selected-text actions or the separate Android speech-recognition service.

Unsent keyboard recordings retain a private snapshot of these settings for consistent retries. Recordings queued before the new dictionary features were added retain their original recognition hints; the new post-processing vocabulary and local rules are not added retroactively. The private dictionary and snapshots are excluded from Android backup and automatic device transfer. Uninstalling the app removes these private copies. Clearing the dictionary does not change snapshots attached to recordings already waiting to be retried; deleting those recordings removes their snapshots.

### Saved dictations

Terminal mode always sends results to **Saved texts** for review. Closing the preview keeps the result there. Inserting or deleting it removes the saved entry. Ordinary dictation in recognized terminal apps follows the same rules by default. Turning off **Review dictation in terminal apps** allows direct insertion of single-line dictation into the original terminal. Blocked or rejected results stay in **Saved texts**.

Just before delivering a finished dictation to the keyboard’s current editor, the app temporarily saves its text in private storage. A successful insertion clears that copy. If the process stops during delivery, the text is available in **Saved texts** after restart.

If the original editor is no longer available when a keyboard dictation finishes, the completed text is saved in the app's private storage. Each result remains available through **Saved texts** on the keyboard until you insert it or explicitly delete it. There is no automatic expiry. These saved results survive app restarts, are excluded from cloud backup and device transfer, and are deleted if you uninstall the app. They are not automatically copied to the system clipboard; **Copy** does that only when you press it and leaves the saved result available. Other apps may read text you explicitly copy according to Android's clipboard rules.

### Optional correction tools

While the keyboard is visible in an editor, the clipboard bar can show a short plain-text preview of the first clipboard item. It shows a generic paste action for clips marked sensitive, password fields and fields requesting no personalized learning. Building the preview does not open linked documents. Tapping Paste reads the current clipboard.

The basic letter layout types directly into the focused editor. It does not send typed keys to a server or collect a typing history. Its selected layout is stored privately on the device and remains independent of interface and dictation languages. Configured dictation languages determine which available layouts appear first in the layout list.

Selected-text actions read the selected passage and a small amount of adjacent text to verify the destination before replacement. Only the selected passage, your editing instruction and reference vocabulary are sent to the post-processing provider; neighbouring text stays in memory on the device. These actions do not add the passage to recent-dictation context. Password fields are excluded. A preview is shown before applying a replacement; the app checks the editor session, selection and text again before Apply or Undo. An unapplied completed preview is kept in Saved texts when closed, using the same private storage and deletion controls described above. Explicit Copy writes to the system clipboard; explicit Paste reads it for a custom instruction. Neither happens automatically.

### Recent dictation context

**Use recent dictations as context** is optional and **off by default**. When enabled, the app keeps up to 5 of your own completed dictations, excluding Terminal mode, in RAM. Each is limited to 1,000 UTF-16 code units. This context buffer is never written to disk or restored after the app process restarts.

The app sends this additional text to your chosen post-processing provider with subsequent post-processing requests. It does not read conversations or other text from the receiving app to build this history. Context is scoped to the app, so switching between chats in the same app can reuse earlier dictations.

The buffer is cleared when you switch apps, enter a password field or a field that requests no personalized learning, turn off context or post-processing, save a different post-processing provider or endpoint, or restart the app process. It also expires after 30 minutes of inactivity. The provider's own policy governs text already sent to it.

### Voice input for other apps

This separate integration is **off by default**. If you enable it in Advanced settings, compatible apps can request speech recognition using Android’s speech-recognition service or a visible dictation window. You choose the default recognition service in Android settings; some apps select a service themselves. The app sends each recording to your saved speech provider using the profile's authentication settings and returns the transcript to the requesting app. The device needs network access to your configured speech provider, including a local server if you use one.

If another app requests offline recognition, the dictation window asks before recording. **Use provider once** allows Voice Keyboard to send audio to the saved provider for that attempt. Cancelling the prompt leaves the microphone off. **Use the speech provider for offline requests** in Advanced settings lets all apps that open this window skip the prompt. This option is off by default, stays on this device and resets when you disable **Voice input for other apps**. The speech service declines direct offline requests even when this option is on.

The window can return a single transcript when a keyboard asks to split speech at pauses. Both the window and the service reject requests to use an external audio source before starting microphone capture. Diagnostics can include the request category and outcome. They omit the calling app’s request data and the transcript.

These requests do not use keyboard post-processing, custom vocabulary, recent dictations, clipboard delivery, or the keyboard’s saved-recording queue. Temporary audio is deleted on success, failure, cancellation or session teardown and is never retained for a later retry. A pause ends recording automatically, and capture and network operations have time limits. Cancelling stops local processing. Audio already received by your provider remains subject to its policy.

The service uses Android’s caller permissions and attribution checks. It receives a recognition request, not the requesting app’s focused field or chat history, so the keyboard’s password-field detection does not apply to this separate interface. On modern Android, microphone access is attributed to the requesting app through the platform API. Apps that use their own fixed recognition engine are outside this integration.

The app declares `QUERY_ALL_PACKAGES`, which allows package visibility on Android 11 and newer. Android’s speech-service permission checks need this visibility to verify microphone grants for arbitrary requesting apps; otherwise, a hidden caller can be rejected despite having microphone permission. Voice Keyboard does not enumerate, store or transmit a list of installed apps. This permission does not enable the integration or grant microphone access: the integration remains off by default, and Android’s microphone permission and attribution checks still apply.

### API keys

Your API keys are stored on your device using Android's `DataStore`, in the app's private storage. They are:

- never logged,
- never sent to any server other than the corresponding provider's own API,
- explicitly excluded from Android cloud backup and device‑transfer (see `AndroidManifest.xml` and `res/xml/data_extraction_rules.xml`).

When loading or editing a connection, the settings screen checks the key’s destination locally. Changing the host, port or HTTP/HTTPS scheme clears the key field. Opening settings alone does not send a key to a provider for validation. Speech and text requests do not follow redirects.

Saved speech profiles keep their authentication settings in the same private settings store. Queued audio keeps the original transcription endpoint, model, authentication mode, and a profile identifier. A retry uses that profile only if its endpoint and authentication mode still match the recording. If the profile uses key authentication, the retry reads its current API key.

Uninstalling the app deletes its private copy of the keys. It leaves any [exported files](#manual-export-and-import) in your storage.

### Settings

Your preferences (selected language, theme, post‑processing mode, prompt text, endpoint URLs, etc.) are stored locally in `DataStore`; advanced opt-ins use private `SharedPreferences`. Both are excluded from cloud backup and device transfer.

### Manual export and import

**Export and import** writes the saved sections you choose to a readable, unencrypted JSON file through Android’s document picker. The dictionary can include names and replacement rules. Other sections can include keyboard preferences, speech profiles, server addresses and custom prompts. Keep secrets out of text fields and server addresses. The file excludes recordings, saved dictations, recent context, logs, crash reports, permission decisions, the terminal review setting and update consent.

**Include API keys** is off by default. With **Recognition and post-processing** selected, you can turn it on for one export. The file then includes keys for all speech profiles that use key authentication, including inactive profiles, and the saved post-processing key. Custom server addresses may also contain credentials. **Anyone with the file can read and use these keys.**

Voice Keyboard does not upload the file. For an export with keys, the app requests local storage from Android. Your storage provider or a synced folder may still copy the file off your device. Choose a private location, transfer the file securely and delete copies you no longer need.

Importing only the dictionary or keyboard leaves existing keys in place. Importing **Recognition and post-processing** replaces all profiles and text provider settings. It restores keys from the file if included and clears the previous keys otherwise. Check the listed servers before confirming. Future dictations can send audio, text and credentials to those servers.

### Diagnostic log

The app keeps a small ring‑buffered log file (`app_log.txt`, capped at 500 lines) in its private storage to help you debug issues. The log records technical events such as "recording started", "transcription succeeded", available HTTP error codes, and similar. It does **not** record audio, dictated or selected text, API keys, or provider response bodies. Failures retain the operation and exception type; exception messages are excluded because providers and parsers can echo private content in them.

The log can be saved to a file, shared through any app you choose, or cleared from the **Logs** section of the settings screen. It is never uploaded on its own.

### Crash reports

If the app crashes, an uncaught‑exception handler writes a single crash report (timestamp, thread ID, device model, Android version, exception types and stack frames) to the app's private storage. Exception messages are excluded, including those in nested and suppressed exceptions; the trace is bounded to keep a malformed exception chain from growing the report indefinitely. On next launch you are shown a dialog offering to **share** or **save** that report so you can pass it to the developer for debugging. There is no automatic upload — the report only leaves your device if you explicitly share it.

The pending crash file is deleted whether you choose to save it or not.

## Permissions and why we need them

| Permission | Purpose |
|---|---|
| `RECORD_AUDIO` | To capture speech for keyboard dictation, a settings test, or an explicitly enabled Android speech-recognition request. Recording ends when you finish or cancel; recognition sessions also stop after a pause or a bounded timeout. |
| `QUERY_ALL_PACKAGES` | To let Android’s speech-service permission checks verify microphone grants for any requesting app. The app does not enumerate, store or transmit your installed-app list. |
| `INTERNET` | To send recorded audio to your transcription provider, and transcribed or explicitly selected text to your post-processing provider when you choose those features. |
| `REQUEST_INSTALL_PACKAGES` | To let you install a newer version directly from inside the app. The app looks for one only if you switch the GitHub update check on (it is off by default) or press “Check for updates” yourself; it then offers to download and install a newer APK signed with the same key. You can also obtain updates entirely outside the app (e.g. via Obtainium, F‑Droid, or by downloading the APK from GitHub manually). |

The app does **not** request access to contacts, SMS, location, photos, files outside its own sandbox, or any system identifier.

## What we do **not** do

- No analytics SDK (no Crashlytics, Firebase Analytics, Sentry, Amplitude, Mixpanel, etc.).
- No advertising. The app shows no ads and contains no ad SDK.
- No tracking. We have no servers and no way to identify you.
- No account. The app has no sign‑up, no login, no user account.
- No telemetry. The app does not "phone home" on launch or in the background.

The only outbound network requests the app ever makes are:

1. To the transcription endpoint you configured (default: `api.groq.com`).
2. To the post‑processing endpoint you configured, if you use post‑processing (default: `api.anthropic.com`).
   Provider presets in the settings only fill in an address; no request is made until you record or press Apply.
3. To the GitHub Releases API to check whether a newer version of the app exists — on its own **only if you turned the update check on**, which is off by default, or when you press “Check for updates” — and, if you accept the update, to GitHub's download URL for the APK.

Every built‑in address uses HTTPS. If you configure a plain `http://` address for either endpoint, for example a server on your home network, everything sent to it (audio, text and your API key) travels unencrypted; the settings screens show a warning under the address when that is the case.

You can verify all of the above by reading the source.

## Updates

The update check is **off by default**. The app asks once — on a launch after you have acknowledged the microphone notice — whether it may check GitHub for new versions, explaining that updates obtained this way come straight from the developer and are not reviewed by the app store you installed from; declining is remembered and the switch stays in settings under "Check GitHub for updates".

While it is off, the app never contacts GitHub on its own. While it is on, it polls `https://api.github.com/repos/rustemar/voice-keyboard/releases` when you open the setup screen. The "Check for updates" button works either way, because pressing it is itself a deliberate request. If a newer release exists you are shown the changelog, told where the file comes from, and offered the choice to download the APK.

Cancelling or losing the connection may leave a partial APK in the app’s private cache. A new tap on **Update** can request just the missing bytes from GitHub or reuse a complete cached file. Android can clear this cache. Downloading a different release clears the old update files. Each installation attempt checks the full file against the size and SHA-256 published by GitHub, then checks the package name, expected version, increasing version code and current signing certificates against the installed app. Only a verified APK is shared with the Android installer.

GitHub's privacy policy applies to those requests: <https://docs.github.com/en/site-policy/privacy-policies/github-general-privacy-statement>.

## Children

The app is not directed at children under 13 and does not knowingly handle any data about them. As above, the app does not collect personal data from anyone.

## Changes to this policy

If this policy changes in a way that affects what data leaves your device, the change will be reflected in this file (`PRIVACY.md`) in the repository, and noted in the release that introduces the change.

## Contact

Questions, concerns, or false‑positive reports: open an issue at <https://github.com/rustemar/voice-keyboard/issues> or email <hukutu4.eth@gmail.com>.
