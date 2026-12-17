v1.20.5 — Starting dictation from SwiftKey

- Fixed a startup error that plbonneville tracked down in #24. When a keyboard asks to split speech at pauses, the dictation window now returns one transcript. Your choice about using a provider for offline requests still applies.
- SwiftKey can still leave the field empty after dictation on Android 17. If that happens, switch to Voice Keyboard from the Android keyboard list. Enable Auto-start recording and Return to previous keyboard after dictation to switch back automatically.
- Requests for external audio are rejected before recording. The window now explains when a request is unsupported so you can skip troubleshooting your provider settings.
