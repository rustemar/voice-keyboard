# Upgrading from a Voice Keyboard 2.0 preview

See [the setup and upgrade guide](README.md#upgrading-to-200) and
[the release source and build instructions](SOURCE.md) for 2.0.0.
The stable APK supports server dictation on Android 7.0 and later.
Offline speech requires 64-bit ARM and Android 10 or later.

## Before you install

Finish pending recordings and back up your settings. Store the export
securely. The original signed previews and 1.21.0 used version code 92.
The 2.0.0 release uses 93. Installing it over an earlier version with the
same signing key keeps your data. Android normally blocks going back to
code 92 without uninstalling. Uninstalling clears private app data.

Check the dictation mode, active profile, backup and automatic recording
before dictating. Switching modes affects new recordings. Earlier server
recordings can still upload. The optional Android speech service for other
apps works in server mode with a verified connection. Review that choice
and automatic updates if you used them before trying the preview.

## Archived preview downloads

- [Alpha.3 APK, complete source ZIP and checksums](https://github.com/rustemar/voice-keyboard/releases/tag/preview-2.0.0-alpha.3)
- [Alpha.1 APK, complete source ZIP and checksums](https://github.com/rustemar/voice-keyboard/releases/tag/preview-2.0.0-alpha.1)

Use each preview's original source ZIP for that preview. The 2.0.0 release
reuses only the [listed dependency files](tools/sources/files.tsv) from
the alpha.3 archive. The separate Voice Keyboard Local app has its own
settings and downloads.
