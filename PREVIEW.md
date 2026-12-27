# Voice Keyboard 2.0.0-alpha.3

This optional Android 10+ ARM64 preview combines local dictation, speech servers
and a letter keyboard with gesture typing. The [stable release](https://github.com/rustemar/voice-keyboard/releases/tag/v1.21.0)
remains available for Android 7.0 and later.

## Before you install

- Open the **Signed keyboard preview** run for `test-builds/keyboard-2-preview`
  in [GitHub Actions](https://github.com/rustemar/voice-keyboard/actions?query=branch%3Atest-builds%2Fkeyboard-2-preview).
  Download the **signed-preview** artifact while it is available and
  extract it. The workflow retains this bundle for seven days. It includes
  `VoiceKeyboard-2.0.0-alpha.3.apk`, its SHA-256 checksum and the source archive.
- The signed APK can update Voice Keyboard 1.21.0, 2.0.0-alpha.1 or 2.0.0-alpha.2
  in place if the signing certificates match and your installer allows the same
  version code. Finish queued work and back up your settings first.
  Store any export securely. The separate Voice Keyboard Local app keeps its
  own settings and downloads.
- Upgrading from 1.21.0 keeps a configured active server selected. Check
  the mode at the top of settings before dictating. To set up offline
  dictation, choose **On this phone** in the wizard and select a model.
- This preview omits the Android speech recognition service for other
  apps. Some settings are still in English.

## What changed since alpha.2

**One small icon shows the dictation mode.** Look below the timer on the
voice keyboard or in the status row on the compact terminal panel. A phone
means on-device dictation. A cloud means server dictation.

Tap the icon to open a menu with **On this phone** and **On a server**.
The menu marks the current mode. Tap the other option to switch or open
setup if that mode is unavailable. The icon is disabled during recording.

## What changed since alpha.1

**Switch modes in settings.** The main settings screen still has two labeled
buttons. Once you have selected an installed model and verified your server
profile, tap either button to choose a mode. Downloading a model or saving a
server profile does not switch modes. The switch affects new recordings.
Earlier server jobs can still upload or retry, and earlier on-device
recordings stay local. See the [privacy policy](PRIVACY.md#queued-recordings-and-retries).

**Check for updates manually.** Tap **Check for updates** on the main
settings screen. The preview checks GitHub Releases only when you tap
the button. It can offer newer 2.0.0 previews and stable versions from
2.0.0 onward. Stable builds ignore previews. This alpha.3 build is available
only through GitHub Actions, so it won't appear in the update list. You
choose whether to download an APK and confirm installation in Android.

## What changed since 1.21.0

- Download verified speech models or import them from a file. Try TinyASR
  for a compact download, GigaAM v4 for Russian and English, or a supported
  multilingual model. The three Whisper sizes appear last under each
  language. Large v3 Turbo can take longer than the recording itself.
- Compare installed models on the same recording and check speed offline.
  GigaAM v4 can process parts of long recordings while you speak and inserts
  the final text after Stop. A failed local job stays on its local route.
- Switch between configured dictation languages directly on the keyboard.
  [Gesture typing](tools/glide/README.md) includes sentence capitalization.
- Use guided setup, grouped settings and search. Server profiles, backup
  routing and optional remote text processing remain available in server mode.

## Returning to 1.21.0

Finish or remove pending local jobs. Remove any downloads you no longer need
while the model manager is available. Disable automatic recording and check
the server profile, backup and text processing settings. Install the original
[signed 1.21.0 APK](https://github.com/rustemar/voice-keyboard/releases/download/v1.21.0/VoiceKeyboard.apk)
over the preview. Both use version code 92. A particular installer or device
policy may still refuse replacement. Uninstalling clears private app data.

Check the server profile again **before recording**. Version 1.21.0 sends new
dictations to a server and does not check the preview's profile verification
status. It cannot run local models or manage their files. Recheck Android's
voice input service if you use it in other apps.

## License and corresponding source

Copyright © 2026 rustemar and contributors. This preview combines Voice
Keyboard with the TinyASR engine. The combined program is free software
distributed under the [GNU General Public License, version 3](COPYING),
without warranty, including implied warranties of merchantability or fitness
for a particular purpose. You may use, modify and redistribute it under those
terms, including for a fee. When distributing the combined program or a
modified version, preserve notices, mark changes and provide the corresponding
source as required by the GPL.

The original Voice Keyboard code remains separately available under the
[MIT License](LICENSE). TinyASR uses [GPL version 3 or later](app/src/localPreview/assets/third_party/tinyasr-NOTICE.txt).
The [other components and downloadable models](app/src/localPreview/assets/third_party/)
and [gesture dictionaries](app/src/glidePreview/assets/glide/NOTICE.txt) retain
their licenses and credits. The APK contains the engines. Users can obtain
speech packs separately from their publishers.

The **signed-preview** artifact includes `source.tar.gz` alongside the APK.
It contains application and native sources, notices and
[build instructions](tools/local-asr/README.md). The
[build workflow](.github/workflows/keyboard-preview.yml) records the source
revision in each run. To install your own build, sign the
unsigned APK with your own Android key and use a test device or emulator
without a differently signed Voice Keyboard installation.
