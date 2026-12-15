v1.20.3 — Safer connections and resumable updates

- Changing the server, port or HTTP/HTTPS scheme clears the API key field. Speech and text requests no longer follow redirects. If you use a custom server, enter its final URL.
- Turning off post-processing stops new text requests for queued recordings.
- The microphone test in settings now cancels without sending audio if you leave the screen or reach one minute.
- Review terminal dictation before inserting it. Terminal input blocks line breaks and control characters. The clipboard bar hides sensitive previews.
- For future in-app updates, tap Update again after a cancellation or interruption to resume the download. Voice Keyboard checks the entire APK, its version and its signing certificates before opening the installer. Issue #14 tracks the Google Play Protect warning.
