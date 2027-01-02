# Upgrading from a Voice Keyboard 2.0 preview

See [the setup and upgrade guide](README.md#upgrading-to-250) and
[the release source and build instructions](SOURCE.md) for 2.5.0.
The stable APK supports server dictation on Android 7.0 and later.
Offline speech requires 64-bit ARM and Android 10 or later.

## Before you install

Finish pending recordings and back up your settings. Store the export
securely. The original signed previews and 1.21.0 used version code 92.
Versions 2.0.0 through 2.0.2 use codes 93 through 95. Versions 2.1.0, 2.2.0,
2.2.1 and 2.2.2 use codes 96, 97, 98 and 99 respectively. Versions 2.3.0,
2.3.1, 2.3.2, 2.4.0, 2.4.1, 2.4.2 and 2.4.3 use codes 100 through 106 respectively.
Version 2.5.0 uses code 111.
Installing a newer version with the same signing key keeps your data.
Android normally blocks downgrades. Uninstalling clears private app data.

In 2.5.0, check the idle voice panel for your local model, provider or
**Custom server**. The optional [Transcribe 2.0 Nano](tools/local-asr/README.md#transcribe-20-nano)
download leaves your existing models available.

Review the active profile, backup and automatic recording before dictating.
Switching modes affects new recordings. Earlier server recordings can
still upload. The optional Android speech service for other apps works in
server mode with a verified connection. Review that choice and automatic
updates if you used them before trying the preview.

## Archived preview downloads

- [Alpha.3 APK, complete source ZIP and checksums](https://github.com/rustemar/voice-keyboard/releases/tag/preview-2.0.0-alpha.3)
- [Alpha.1 APK, complete source ZIP and checksums](https://github.com/rustemar/voice-keyboard/releases/tag/preview-2.0.0-alpha.1)

Use each preview's original source ZIP for that preview. Version 2.5.0
reuses only the [listed dependency files](tools/sources/files.tsv) from
the alpha.3 archive. The separate Voice Keyboard Local app has its own
settings and downloads.
