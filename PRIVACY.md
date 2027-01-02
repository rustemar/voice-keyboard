# Privacy Policy

**Voice Keyboard** is an [open-source Android keyboard](https://github.com/rustemar/voice-keyboard). Version 2.4.3 supports [on-device dictation](#on-device-dictation) on Android 10+ running on 64-bit ARM. You can also use a provider or your own speech server on Android 7.0+.

_Last updated 2027-01-01_

## At a glance

- **On this phone** keeps audio on the device and transcribes it with a [model](#on-device-dictation) you download or import. Sending the final transcript to a text provider requires [separate permission](#editing-after-on-device-dictation). **Check the mode after upgrading.** A configured active server stays selected when you upgrade from 1.21.0. Upgrading from 2.2.0, 2.1.0, 2.0.2, 2.0.1, 2.0.0 or 2.0.0-alpha.3 on the same supported phone preserves your choice of mode.
- In server mode your [speech provider](#audio) receives the whole recording, including background sounds, and any recognition hints. The default server preset is [GroqCloud](#groqcloud). You can explicitly allow an [automatic backup profile](#automatic-backup-profile) to receive new keyboard dictations when the primary server is unreachable.
- [Earlier server recordings](#queued-recordings-and-retries) can still upload after you close the keyboard or switch to **On this phone**. The red resend button retries eligible recordings from **both modes**.
- The keyboard keeps [saved texts](#saved-dictations) in private storage until you insert or delete them. The app you type into receives inserted text. If you enable [Send after a pause](#transcribed-text), a chat app can send the entire draft in either mode.
- [Text editing](#transcribed-text) is off by default in both modes. In server mode your text provider can receive a transcript or selected passage, instructions and spelling references. Sending [recent server dictations](#recent-dictation-context) requires a separate opt-in.
- [Voice input for other apps](#voice-input-for-other-apps) is off by default. It requires server mode, a configured speech profile and your permission to let other apps start dictation.
- No ads, tracking, analytics or telemetry. [Diagnostic logs](#diagnostic-log) stay on your device unless you share them.
- The app excludes its data from Android backup and automatic device transfer. A manual [settings export](#manual-export-and-import) creates an unencrypted file. Saved [API keys](#api-keys) are excluded unless you explicitly include them for that export.

## Data the app handles

### Audio

Tap or hold the microphone to start dictation. With auto-start enabled, opening the keyboard can start a recording. To discard a recording before sending it, tap **×** while recording. Hiding the keyboard can finish the recording and queue it for transcription.

Voice Keyboard blocks recording in password fields. Termius marks its terminal as a visible password field to suppress suggestions. The keyboard allows dictation in that specific terminal view and still blocks it in Termius credential fields. Avoid dictating secrets in a terminal.

In server mode your speech provider receives the entire completed audio file. The request can include a language, a prompt and [recognition hints](#personal-dictionary). For multipart uploads, the generated filename can reveal when the recording entered the queue. Requests use HTTPS unless you set a plain `http://` address. With **Use without an API key** enabled for your own server, speech requests omit the authorization header.

The keyboard detects pauses and helps filter unwanted phrases during silence with Silero VAD and ONNX Runtime. Detection runs on your device even when automatic stopping is off. A flag indicating whether the recording was quiet stays with the queued recording for retries. The detector does not remove background sounds from the file.

In server mode, **Try dictation** opens a separate microphone test. It sends audio and any recognition hints only when you tap **Stop & Transcribe**. Cancelling, switching to on-device mode, leaving the screen while recording or reaching the one-minute limit discards the unfinished test without sending it.

#### On-device dictation

When you first open Voice Keyboard on a compatible phone, it recommends one speech model for your language. It checks the Android version, processor architecture, available CPU cores, RAM and free storage on the device. These checks use no network connection. You can change the language before tapping **Download and start** to request the model from Hugging Face.

After the download, the app explains how it uses the microphone and asks for access. Once you enable and select Voice Keyboard in Android, a text field opens. Tap the microphone to begin your first recording.

When you update from 1.21.0 with a configured active server, the keyboard continues to use that server until you switch modes. An update from 2.0.0-alpha.3 or any stable 2.x version on the same supported device keeps your existing mode. Check the destination and auto-start setting before recording.

The idle voice panel shows the selected local model or primary speech provider. For a custom speech server, it shows **Custom server** and hides the address. When you allow edits after on-device dictation, the panel also shows the text provider or **Custom server**. On a compatible phone, tap the phone or cloud icon to review the current mode and any enabled backup, then choose **On this phone** or **On a server**. Opening the menu leaves the current mode unchanged. Once you select an installed model and verify your server profile, you can also switch modes in one tap on the main settings screen.

Switching to a server allows the keyboard to send new recordings to the active server or its [backup](#automatic-backup-profile) if you enabled one. Your saved text processing settings apply again. Downloading a model in **Manage models** or saving a server profile leaves your current mode selected. If you use a server, tap **Use phone for dictation** on an installed model to switch. [Earlier recordings](#queued-recordings-and-retries) keep their original mode.

In on-device mode, **Try dictation** opens a text field for ordinary keyboard dictation. The keyboard chooses the dictation mode before opening the microphone. For on-device dictation, it uses the selected model and language, applies local replacement rules and any [authorized edit](#editing-after-on-device-dictation), then inserts the result or keeps it in [Saved texts](#saved-dictations). GigaAM v4 and Cohere Transcribe 2.0 Nano can start transcribing while you record. Partial transcripts stay in memory during processing. Nano detects the spoken language on the phone. Telegram TinyASR runs on the phone without a Telegram account.

To use **Detect for each recording** with TinyASR, choose **Download and enable** to get TinyLID from Hugging Face (about 4 MB), or **Import and enable** to use the original file. Opening the language picker, recording and retrying a dictation never start a download. TinyLID examines speech at the start of the recording on your phone. If you select only English and Arabic, it also checks phrases on the phone after you stop. For retries, the keyboard keeps the selected languages, their installed packs and the final choice with the queued recording, including any language changes and their positions. Detecting a language makes no network request and leaves your preferred language unchanged.

With **Live preview** enabled, TinyASR displays a temporary draft inside the keyboard while you speak. The draft stays in memory. The keyboard clears it when you stop or cancel. It never sends draft words to the app or a text provider. The usual [recording and retry rules](#queued-recordings-and-retries) still apply to the audio.

On-device speech recognition sends no audio to a provider. By default, the keyboard also keeps the transcript on the phone. Selected-text actions require server mode. The app where you insert text can still use or send it. If you later switch to server mode and ask the keyboard to edit that text, the [selected passage](#optional-correction-tools) goes to your text provider.

Choosing **On this phone** leaves other network features available. These include model downloads, [connection checks](#network-requests), [GitHub updates](#updates) and retries of earlier server recordings.

When you start or resume a model download, [Hugging Face](https://huggingface.co/privacy) and its delivery services can see your IP address and the requested model files. The keyboard sends no recordings, transcripts or provider keys with these requests. You can also import files through Android’s document picker. A cloud storage provider you choose may download them. The app checks each file’s size and SHA-256 digest and keeps models and paused downloads in private storage excluded from Android backup. You can delete them in model settings.

After a download or import, the app can test recognition speed using a bundled Google FLEURS recording. This test uses no microphone or network. Speed results, the most recent model name and timing information stay on your device. If you choose to compare models on your voice, the app records up to 30 seconds, shows each transcript locally and discards the temporary recording after the comparison or cancellation. It does not add these transcripts to Saved texts.

#### Editing after on-device dictation

**Send text from on-device dictation** is off by default, even if you already use editing in server mode. In [post-processing settings](README.md#optional-text-provider), review the destination and tap **Allow** to enable it. The main settings screen and the keyboard status show where the text goes before recording. On the letter keyboard, hold the microphone to see the destination as you start dictation.

When enabled, this sends your **Fix errors prompt** and the final transcript after local replacements to your text provider for each new dictation, including **Try dictation**. The request uses your API key and includes model settings. It excludes audio, partial transcripts, recent dictations, dictionary lists, selected or surrounding text and the separate **Output instruction**. Words added by local rules can appear in the transcript. The [provider’s policies](#other-providers) apply.

Both modes share the text provider, endpoint, API key, model, temperature and **Fix errors prompt**. Changing any of these requires fresh permission for on-device dictation. Switching modes alone keeps your choice. With **On this phone** selected, tap **Stop sending text** on the main screen. In either mode you can also turn off **Send text from on-device dictation** in settings. This works offline and cannot recall data already sent.

Permission must be in place when recording starts. The keyboard checks it again before each request and before accepting the result. If the provider rejects the temperature setting, the app may repeat the request once without it. If editing fails, times out or returns no usable text, the keyboard keeps the local transcript, skips **Send after a pause** and does not queue the edit for later. Cancelling an unfinished dictation discards it.

#### Automatic backup profile

This option is **off by default** and applies only to server dictation. With two or more configured profiles, you can select a backup for a particular primary profile. When you confirm the choice, you allow the keyboard to send new recordings, language, prompt and recognition hints directly to that backup if it cannot connect to the primary. The backup provider’s charges and data policies apply. The keyboard uses the backup’s own authentication and certificate settings. This permission does not apply to recordings already waiting for retry, connection tests, microphone tests or voice input requested by other apps.

The keyboard tries one backup only before an upload could have started. A slow response or failed certificate check cannot trigger a switch. Once either server may have received audio, all retries stay with that server. Choosing **Off** prevents further backup attempts, including retries waiting for that backup. It cannot recall data already sent. Importing speech profiles clears backup selections.

#### Queued recordings and retries

The keyboard records to its private cache. If the app stops unexpectedly before a recording reaches the queue, a temporary file may remain there until you or Android clear the cache. The keyboard does not retry these files.

Before the queue processes a completed recording, the app moves the audio into private storage and saves retry settings in a readable JSON file. In both modes this can include a snapshot of your dictionary. A flag marks recordings made in a terminal so you can review the text after a restart. Server recordings can also include server addresses, prompts and editing options. The files omit API key fields and recent dictation context. The app relies on Android’s storage protection and adds no separate encryption to these files.

**Each recording keeps its original dictation mode.** Earlier server recordings can still upload and use optional text processing after you switch to **On this phone**. A first attempt may use a [backup profile](#automatic-backup-profile) you authorized for that recording. Processing can continue after you close the keyboard or resume after the app restarts. On-device audio stays on the phone even if recognition fails or you switch to a server. Retried or restored on-device recordings skip text editing. The queue file contains no permission to send those transcripts.

- **Automatic retries.** For server recordings, connection failures, timeouts, rate limits and server errors can trigger retries with no fixed expiry. A recording may be sent again if the result could not be saved.
- **Manual retries.** Tap the red resend button to retry all eligible waiting recordings, including server recordings in either mode. Correct a rejected key in the affected profile first. On-device recognition failures wait for a manual retry. Reinstall the original model if it is missing.
- **Cancellation and deletion.** Tap **×** to cancel the newest unfinished dictation. Earlier recordings continue. Hold the red resend button twice to delete waiting recordings from both modes. This skips active retries. Neither action can recall data a provider has already received.

The app deletes queued audio and its settings after inserting or saving a result, or discarding an empty result. If more than 50 recordings are waiting after failures, it can remove the oldest ones. Offline attempts count toward this limit. A crash, storage failure or damaged queue file can leave audio in private storage. Clearing Voice Keyboard’s app data in Android removes these files along with your settings, models and saved texts.

### GroqCloud

If you choose the default server preset, your recordings go to Groq’s Whisper transcription API using your key. [Groq says](https://console.groq.com/docs/your-data) it normally does not retain recordings or transcripts. To investigate failures or abuse it may log them for up to 30 days, or longer if legally required. Its [Trust Center](https://trust.groq.com/faq) says Groq does not use customer data to train models for its own purposes.

An organization administrator can turn on **Zero Data Retention** in [Groq Data Controls](https://console.groq.com/settings/data-controls) to disable that logging. Groq still collects usage metadata without the contents of requests or responses. This setting affects Groq only. It leaves the keyboard’s local queue and any other provider’s settings unchanged.

### Other providers

Check the retention and training terms for the API, model and account you use. For your own server, check its logging and storage settings.

- Speech and text presets include [Groq](#groqcloud), [OpenAI](https://developers.openai.com/api/docs/guides/your-data), [Mistral](https://legal.mistral.ai/terms/privacy-policy/), [OpenRouter](https://openrouter.ai/docs/guides/privacy/data-collection) and [Google Gemini](https://aistudio.google.com/docs/terms). With OpenRouter, both the router and the provider running the model can process your request.
- Text processing also supports [Anthropic](https://privacy.claude.com/en/articles/7996866-how-long-do-you-store-my-organization-s-data) and [DeepSeek](https://cdn.deepseek.com/policies/en-US/deepseek-open-platform-terms-of-service.html).

The Gemini speech preset sends WAV audio to Google. The separate Gemini editing preset sends text. Under [Google’s unpaid service terms](https://aistudio.google.com/docs/terms#unpaid-services), Google can use inputs and outputs to improve products and human reviewers may see them. Avoid submitting personal, sensitive or confidential content. Google applies its paid data-use terms even to free quota in the European Economic Area, Switzerland and the UK. Check which terms apply to your region and billing status.

### Transcribed text

After transcription, the keyboard applies your local replacement rules. **On this phone** offers [one optional editing step](#editing-after-on-device-dictation). In server mode, Fix, Shorten, Emoji, Rhyme, Translate and Terminal send text and instructions to your chosen text provider using your API key. The speech and text providers can differ. The text provider receives no audio from this step. If you combine edits, a later request can include an earlier result. If the provider rejects the temperature setting, the app may repeat the prompt, including any context, once without that setting.

A pending server recording keeps the editing options, model and prompts chosen for it. Changing an individual option does not rewrite pending work. Before each new stage the keyboard checks that post-processing is still enabled and that the provider, endpoint and key match. When it reloads a recording from storage, it can use the current key for the same provider and endpoint. Turning off post-processing stops new stages. It cannot recall requests already sent.

The keyboard inserts the result into the original field when possible or keeps it in [Saved texts](#saved-dictations). The receiving app handles inserted text under its own policies. **Send after a pause (Beta)** is off by default. In either dictation mode, enabling it can ask a supported chat app to send the entire draft, including text already in the field. Reloading a recording from the retry queue does not restore automatic sending.

### Personal dictionary

Recognition hints are stored locally and sent with server dictations and server microphone tests. Your speech model may ignore them. In server mode they also supply spelling references to supported post-processing modes and selected-text actions. The separate post-processing vocabulary goes only to your text provider. Terminal mode omits these spelling references.

Local replacement rules are stored privately and applied on the device once after keyboard recognition, before optional post-processing. The rule list is not sent to either provider. When a post-processing mode is used, the text provider receives the corrected transcript. In server mode, replacement terms used in the transcript also serve as spelling references, except in Terminal mode. Local rules do not run on selected-text actions or the separate Android speech-recognition service.

Queued recordings keep a private snapshot of the dictionary until the recording is removed. Editing or clearing the dictionary leaves those snapshots intact. Older recordings made before the new dictionary features keep their original recognition hints and do not pick up later vocabulary or replacement rules. The app excludes the dictionary and snapshots from Android backup and device transfer. Uninstalling removes these private copies.

### Saved dictations

Terminal mode always sends results to **Saved texts** for review. Closing the preview keeps the result there. Inserting or deleting it removes the saved entry. Ordinary dictation in recognized terminal apps follows the same rules by default. Turning off **Review dictation in terminal apps** allows direct insertion of single-line dictation into the original terminal. Blocked or rejected results stay in **Saved texts**.

The keyboard temporarily saves the result in private storage before delivery. A successful insertion clears that copy. If the original editor is unavailable or delivery is interrupted, the result remains in **Saved texts** across restarts. Each entry includes the text, timestamp, identifier, spacing preference and terminal flag. It has no automatic expiry. The app stores these entries as readable JSON in private storage and excludes them from Android backup and device transfer. Uninstalling removes them.

**Copy** writes a result to the system clipboard and leaves the saved entry in place. Other apps may read copied text under Android’s clipboard rules. Inserting or deleting a saved entry does not erase copies already on the clipboard, in another app or in the optional [recent dictation context](#recent-dictation-context).

### Clipboard history

Saving is off until you turn on **Save clipboard history** under **Keyboard and appearance**. Turning it off leaves existing history available and pauses saving. Resuming skips the latest clip from before re-enabling. First-time enabling imports the current eligible clip and listens for changes while Android keeps the selected keyboard service running, including between apps when its window is hidden. Opening a normal editor can also capture the latest clip. Earlier clips cannot be recovered if the keyboard missed them. Copies made while another keyboard is active, while this process is stopped or while access is restricted can be missed.

The keyboard saves plain text from the first item, up to 131,072 UTF-16 units, in its private, non-backed-up database. It skips clips flagged as sensitive and hides history in password fields and fields that request no personalized learning. Other apps may leave sensitive content unmarked. Pause saving before copying confidential information. The keyboard does not send this history to speech services, include it in settings exports or open clipboard links.

There is no timer or item-count limit. Recopying identical text brings it to the top. Editing, deleting or clearing saved clips does not change Android’s current clip or copies already pasted elsewhere. To prevent immediate re-import, a local fingerprint and available timestamp for the last copy remain after deletion. On Android 7, a repeated identical copy may be ignored until another clip or a clear is observed. Clearing the app’s data or uninstalling it removes the history.

### Optional correction tools

While the keyboard is visible in an editor, the clipboard bar can show a short plain-text preview of the first clipboard item. It shows a generic paste action for clips marked sensitive, password fields and fields requesting no personalized learning. Building the preview does not open linked documents. **Paste** reads the current clipboard. **Cut all text** requests an extract from the editor, then asks it to select and cut the whole field. This can put the entire field on the system clipboard.

The letter layout types directly into the focused editor. It sends no keystrokes to a server and collects no typing history. The keyboard saves your current and previous layouts privately on this device. The previous layout stays out of settings exports. To adjust spacing and punctuation, the keyboard can read one character on either side of the cursor locally.

**Slide to type** matches gestures against bundled dictionaries for English, Russian, Arabic, Persian, Hindi and Simplified Chinese (Pinyin). This works without a speech model in either dictation mode. In eligible fields it can read up to 26 characters before the cursor to identify the previous English or Russian word and rank suggestions. **Capitalize sentences** can read the same amount to detect sentence starts. Both features process this context on the phone and keep no history of gestures or surrounding text.

In server mode, opening selected-text actions reads the selection and requests an extract from the editor to locate it. The editor may return more than you selected. The keyboard accepts selections of up to 16,000 UTF-16 code units. It keeps up to 96 units on each side in memory to check where to apply the result. It uses the same [password-field rules](#audio) as keyboard dictation.

When you request an edit, the text provider receives the selected passage, instructions and applicable vocabulary. The surrounding snippets stay on the device. Selected-text actions neither use nor add to recent dictation context. A custom instruction may still be visible when you reopen the panel.

Review the preview before applying a replacement. The keyboard checks the editor, selection and text again before **Apply to selection** or **Undo replacement**. Closing a completed preview without applying it keeps the result in **Saved texts**. Tap **Copy result** to write to the system clipboard. You can also paste a custom instruction from the clipboard. Neither happens automatically.

### Recent dictation context

**Use recent dictations as context** is **off by default**. When enabled with post-processing, the keyboard can keep up to five completed server dictations in memory, each limited to 1,000 UTF-16 code units. This can include a result you never edited or inserted. On-device dictations, Terminal mode and recordings reloaded from the retry queue neither use nor add to this buffer.

For later server dictations, the keyboard can send this context along with the text you ask your provider to edit. It uses the receiving app’s package name to keep context within that app. Switching between chats in the same app can reuse earlier dictations. The keyboard does not read chat history to build this buffer or save the buffer to disk.

**Deleting a saved text or switching to on-device dictation does not itself clear context.** To clear it, turn off **Use recent dictations as context** or server post-processing. The keyboard also clears it when you open the keyboard in a different app, enter a password field or a field that requests no personalized learning, save a different text provider or endpoint, or restart the app process. After 30 minutes without a new entry it discards the context before using it again. The provider’s policy governs text already sent.

### Voice input for other apps

This separate integration is **off by default**. It requires server mode, a configured speech profile with no pending connection check, and microphone access. Turn on **Advanced settings**, then open **Other settings → Additional features** to enable **Let apps start dictation**. Compatible apps can then request speech recognition through the Android speech service or a visible dictation window. You choose the default recognition service in Android settings. Some apps select a service themselves.

Voice Keyboard sends the recording and a language setting to your active speech server. It uses the caller’s requested language or defaults to the device language. It returns the transcript to the requesting app. The server must be reachable. This integration skips the backup profile. Switching to **On this phone** cancels active requests from other apps and blocks new ones. It cannot recall audio already sent. To use a local model, choose Voice Keyboard in the text field.

Your permission to let other apps start dictation stays on this device. It can apply again when you return to server mode or upgrade from a preview that omitted this integration. Turn off **Let apps start dictation** to revoke it in either mode.

If another app requests offline recognition, the dictation window asks before recording. **Allow one recording and upload** allows Voice Keyboard to send audio to the saved provider for that attempt. Cancelling the prompt leaves the microphone off. **Skip confirmation for offline requests** in **Additional features** lets all apps that open this window skip the prompt. This option is off by default, stays on this device and resets when you disable **Let apps start dictation**. The speech service declines direct offline requests even when this option is on.

The window can return a single transcript when a keyboard asks to split speech at pauses. Both the window and the service reject requests to use an external audio source before starting microphone capture. Diagnostics can include the request category and outcome. They omit the calling app’s request data and the transcript.

These requests skip keyboard post-processing, custom vocabulary, recent dictations, clipboard delivery and the keyboard’s recording queue. The app deletes temporary audio when a session ends, including after errors or cancellation. It does not keep the audio for retry. A pause ends recording automatically. Capture and network operations have time limits. Cancelling stops local processing. The provider’s policy still applies to audio already received.

The speech service receives a recognition request without access to the requesting app’s focused field or chat history. The keyboard’s password-field detection does not apply here. On Android 12 and newer, the service passes the direct caller’s identity to Android for microphone attribution. When an app opens the dictation window, Voice Keyboard itself calls the service. Apps that use their own fixed recognition engine are outside this integration.

The app declares `QUERY_ALL_PACKAGES`, which allows broad package visibility on Android 11 and newer. Android’s speech-service permission checks need this visibility to verify microphone grants for arbitrary requesting apps. Without this visibility, Android can reject a hidden caller that has microphone permission. Voice Keyboard does not enumerate, store or transmit a list of installed apps. The permission does not enable the integration or grant microphone access. Android’s microphone permission and attribution checks still apply.

Separately, setup and keyboard switching check which keyboards are enabled and which one is selected. The keyboard can also look up the name of the focused field in Termius to distinguish its terminal from a password field. These checks happen on the device.

### API keys

The app stores API keys in Android’s private `DataStore`, without a separate layer of app encryption. It sends each key only to the API endpoint you configured for it and excludes key fields from logs, Android cloud backup and automatic device transfer.

**Saving a connection stores the key before testing it.** A failed test can leave the key on your device. A speech profile awaiting verification must pass its check before use. Opening settings alone does not send keys for validation. Changing the host, port or HTTP/HTTPS scheme clears the key field. Speech and text requests do not follow redirects.

**Use without an API key** hides the key field and omits the authorization header. A previously saved key can remain in the profile. To remove it, clear the field before switching to keyless access and saving. Exports omit keys from keyless profiles.

For server dictation, the first audio upload and an immediate retry can use the server and key chosen when recording began, even if you have since changed profiles. The queue stores the profile identifier, endpoint, model, authentication mode and certificate selection. When reloading a recording, the app looks up the current key for the same profile and requires the endpoint, authentication mode and certificate selection to match. For a backup it also stores the original profile identifier and rechecks your permission to use that backup.

Uninstalling the app deletes its private copy of the keys. It leaves any [exported files](#manual-export-and-import) in your storage.

### Settings

Voice Keyboard stores speech profiles, dictation languages and text processing settings locally in Android’s `DataStore`. It keeps your theme, interface language, advanced options and the selected dictation mode in private `SharedPreferences`. Both are excluded from cloud backup and device transfer.

The **Advanced settings** switch controls which options you see. Its position stays on this device in the private `guided_setup` preferences and is excluded from manual exports. Hiding the controls keeps your dictation mode and other settings in effect, including automatic recording, optional text editing, backup connections and update checks.

### Manual export and import

**Export and import** writes the saved sections you choose to a readable, unencrypted JSON file through Android’s document picker. The dictionary can include names and replacement rules. Other sections can include keyboard preferences, speech profiles, server addresses and custom prompts. Keep secrets out of text fields and server addresses. The file excludes recordings, saved dictations, recent context, logs, crash reports, permission decisions, private CA selections, the terminal review setting and update consent.

**Include API keys** is off by default. With **Recognition and post-processing** selected, you can turn it on for one export. The file then includes keys for all speech profiles that use key authentication, including inactive profiles, and the saved post-processing key. Custom server addresses may also contain credentials. **Anyone with the file can read and use these keys.**

Voice Keyboard does not upload the file. For an export with keys, the app requests local storage from Android. Your storage provider or a synced folder may still copy the file off your device. Choose a private location, transfer the file securely and delete copies you no longer need.

Review the confirmation before importing. It lists the servers and flags settings that can enable automatic recording, **Send after a pause** or **Use recent dictations as context**. The file can restore the context setting without containing the dictations themselves.

Importing only the dictionary or keyboard leaves existing keys in place. **Finish or discard pending server recordings before importing Recognition and post-processing.** This replaces all speech profiles and text provider settings and revokes permission to send on-device transcripts for editing. The new profiles have different identifiers, so recordings waiting for the old profiles cannot retry through the replacements, even at the same address.

An import of these connections restores keys from the file if included and clears the previous keys otherwise. Check each imported connection before use. Future dictations can send audio, text and credentials to those servers. The export excludes the dictation mode, on-device models and model choices. Importing profiles leaves the selected mode unchanged.

### Diagnostic log

The diagnostic log stays on your device unless you share it. Entries can include timestamps, device model, Android version, dictation mode, language, whether a key is set, recording duration, generated filenames and sizes, speech detection scores, transcript length and error codes. The app periodically trims the log to the latest 500 lines.

In **Other settings**, open **Logs** or **Tests and diagnostics**. **Save** writes a separate plain-text copy to the app’s folder in external storage. **Share** opens Android’s sharing menu. Clearing the private log leaves any copies you saved or shared.

**Versions through 1.20.6.** From 1.15.0 through 1.20.6, the app can log the receiving app’s package name and text field settings, even with automatic sending off. Logs carried over from before 1.11.0 can contain snippets of dictation. Versions before 1.13.0 could log exception messages. To collect fresh diagnostics, clear the log first, reproduce the problem and review the saved copy before sharing it.

**Starting with version 1.20.7.** The app starts a separate log after upgrading from 1.20.6 or earlier. New send events omit app names, package names and field settings. Save and Share use only the new log. The old private log is removed when you clear the log or when a scheduled trim finds at least 500 lines in the new one. New entries exclude audio, dictated or selected text, API keys, provider response bodies and exception messages.

### Crash reports

An uncaught Java or Kotlin exception can leave one pending report in private storage. It includes the time, app version, thread ID, device manufacturer and model, Android version, exception types and a limited number of stack frames. New reports exclude exception messages, including those from nested and suppressed exceptions. A pending report from before 1.13.0 can still include exception messages.

The next time you open settings, the app offers to save, share or dismiss the report. **Save** writes a plain-text copy to the app’s folder in external storage. **Share** opens Android’s sharing menu. The app deletes the pending file after you choose Save, Share or Dismiss. There is no automatic upload. Review any saved report before sharing it.

## Permissions

The following permissions apply to version 2.4.3. The [alpha.3 privacy policy](https://github.com/rustemar/voice-keyboard/blob/preview-2.0.0-alpha.3/PRIVACY.md) describes the earlier preview, which omitted voice input for other apps.

| Permission | Purpose |
|---|---|
| `RECORD_AUDIO` | To capture speech for keyboard dictation, a settings test, model comparison or an explicitly enabled Android speech-recognition request. Recording ends when you finish or cancel. Requests from other apps also stop after a pause or a time limit. |
| `QUERY_ALL_PACKAGES` | To let Android’s speech-service permission checks verify microphone grants for any requesting app. The app does not enumerate, store or transmit your installed-app list. |
| `INTERNET` | To contact providers for connection checks, server transcription and optional text editing. The app also uses it for model downloads and optional GitHub updates. |
| `ACCESS_NETWORK_STATE` | To check connectivity before sending queued recordings and retry when the network changes. |
| `REQUEST_INSTALL_PACKAGES` | To open the Android installer for a verified update you choose to download. You decide whether to allow installation from this source and whether to install the APK. |

The APK also declares and uses `com.tyraen.voicekeyboard.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`. This signature permission protects internal broadcast receivers. It grants no access to personal data.

The app requests no permissions to read contacts, SMS, location, photos or device identifiers. Import and export use Android’s document picker for the file you choose.

## Ads, analytics and tracking

- No analytics SDK (no Crashlytics, Firebase Analytics, Sentry, Amplitude, Mixpanel, etc.).
- No advertising. The app shows no ads and contains no ad SDK.
- No tracking. The app does not collect, sell or transmit advertising IDs or device identifiers.
- No account. The app has no sign‑up, no login, no user account.
- No telemetry. The app does not send usage reports to the developer.

### Network requests

Selecting a preset fills in connection details locally. When the keyboard connects, the service can see your IP address and the requested resource. Android may resolve custom server names through your network’s DNS service, including when checking whether a local server is reachable.

- **Speech provider** (default `api.groq.com`) for transcription, including retries. **Save and test connection** sends a short, generated silent WAV without using your microphone. The [microphone test](#audio) is separate.
- **Text provider** (default `api.anthropic.com`) for optional editing. In server mode, **Save and check key** sends a short test prompt. Enabling or disabling editing for on-device dictation sends no test request.
- **Hugging Face** and its delivery services for [model downloads](#on-device-dictation) you request.
- **GitHub** and its file hosts for [optional update checks and downloads](#updates).

Opening a web link passes the URL to another app, such as your browser. If Android cannot open the link, Voice Keyboard copies the URL to the system clipboard. You can also copy links in settings with a long press.

Every built-in address uses HTTPS. If you configure a plain `http://` address, your audio, text and any API key sent there travel unencrypted. The settings screen warns about plain HTTP except for localhost and loopback IP addresses.

For a custom HTTPS speech server, you can select one private certificate authority (CA) installed in Android. The app reads the certificates locally when you open the picker and checks the selected CA before each request. It stores the SHA-256 fingerprint and server address locally in the profile and with pending recordings. Only that CA can authenticate the chosen server in this profile. Removing it from Android blocks further requests using that selection. Built-in providers, text processing and GitHub updates keep Android’s normal system trust settings.

You can inspect the [shared source code](app/src/main) and the [model manager and speech engines](app/src/localPreview).

## Updates

**Stable builds** check for newer stable versions and skip previews. Automatic checks are **off by default**. Once you have acknowledged the microphone notice, the app can ask whether to check GitHub when you open settings. Turn on **Advanced settings** to change your choice with **Check GitHub for updates** or tap **Check for updates** manually.

The 2.0.0-alpha.3 preview made manual checks only. If you enabled automatic GitHub checks in an earlier stable version, the saved preference applies again when you install a stable version.

Each check requests `https://api.github.com/repos/rustemar/voice-keyboard/releases?per_page=100` and compares versions locally. GitHub and its file hosts can see your IP address and which release list or APK you request. Update requests include no recordings, transcripts or provider keys.

If an update is available, the app shows the release notes and explains that GitHub downloads come directly from the developer and bypass app store review. You decide whether to download the APK.

Cancelling or losing the connection may leave a partial APK in the app’s private cache. A new tap on **Update** can request just the missing bytes from GitHub or reuse a complete cached file. Android can clear this cache. Downloading a different release clears the old update files.

Before opening the Android installer, the app checks the full file against the size and SHA-256 published by GitHub. It verifies the package name, expected newer version and current signing certificates. Stable updates require a higher Android version code. Only a verified APK is shared with the Android installer.

[GitHub’s privacy policy](https://docs.github.com/en/site-policy/privacy-policies/github-general-privacy-statement) applies to these requests.

## Children

The app is not directed at children under 13. Recordings and text can contain personal information. Consider who may be heard in a recording before sending it to a provider.

## Changes to this policy

If this policy changes in a way that affects what data leaves your device, the change will be reflected in this file (`PRIVACY.md`) in the repository, and noted in the release that introduces the change.

## Contact

For questions, concerns or false-positive reports, [open an issue](https://github.com/rustemar/voice-keyboard/issues) or email <hukutu4.eth@gmail.com>. **GitHub issues are public.** Remove credentials, private text and other personal information from screenshots and logs before posting.
