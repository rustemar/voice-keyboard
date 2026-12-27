# Voice Keyboard 2.0.0-alpha.1

This optional Android 10+ ARM64 preview combines local dictation, speech servers
and a letter keyboard with gesture typing. The [stable release](https://github.com/rustemar/voice-keyboard/releases/tag/v1.21.0)
remains available for Android 7.0 and later.

## Before you install

- The signed APK updates Voice Keyboard 1.21.0 in place if its signing
  certificate matches. Finish queued work and back up your settings first.
  Store any export securely. The separate Voice Keyboard Local app keeps its
  own settings and downloads.
- A configured server stays active on upgrade. To switch, run the setup
  wizard, choose **On this phone**, select a model and finish setup.
  Check the mode at the top of settings before dictating. Previous server
  jobs can still use the network. See the [privacy policy](PRIVACY.md).
- This preview omits automatic APK updates and the Android speech recognition
  service for other apps. Some settings are still in English.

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

Get **VoiceKeyboard-2.0.0-alpha.1-source.zip** alongside the APK on the
[preview release page](https://github.com/rustemar/voice-keyboard/releases/tag/preview-2.0.0-alpha.1).
It includes application and native sources, pinned inputs, notices and
[build instructions](tools/local-asr/README.md). The source revision and build
workflow also appear in the Git tag. To install your own build, sign the
unsigned APK with your own Android key and use a test device or emulator
without a differently signed Voice Keyboard installation.
