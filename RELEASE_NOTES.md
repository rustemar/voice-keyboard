v1.20.4 — Dictation from SwiftKey and other apps

- When an app requests offline recognition, the dictation window now explains why a provider is needed. Tap Use provider once to send audio to your saved provider or Cancel to leave without recording. This addresses the SwiftKey report in #24.
- To skip the prompt for all apps that open the window, enable Use the speech provider for offline requests in Advanced settings. It is off by default and resets when you disable Voice input for other apps.
- Direct offline requests to the Android speech service are still declined. Voice Keyboard needs a connection to your provider to transcribe audio.
