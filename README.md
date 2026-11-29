# Side B (Android)

An Android portastudio and sonic sketch pad for musicians on the go. Four tracks, a little mixing desk
with EQ, reverb and delay, and the tape-machine workflow you know: arm, count in, record, overdub,
punch in, bounce and mix down. Record from your pedalboard or audio interface over USB-C (OTG adapter),
or with the phone's microphone when you want to sing an idea.

Everything runs on the phone – no accounts, no network, no ads.

<p align="center">
  <img src="docs/screenshot-main.png" width="200" alt="The tape with four tracks, locators and the transport">
  <img src="docs/screenshot-eq.png" width="200" alt="The mixer on the EQ page, playing">
  <img src="docs/screenshot-fx.png" width="200" alt="Reverb and delay settings">
  <br>
  <img src="docs/screenshot-export.png" width="200" alt="Export: mix, separate tracks or a project backup">
  <img src="docs/screenshot-manual.png" width="200" alt="The manual inside the app">
  <img src="docs/screenshot-light.png" width="200" alt="Light theme">
</p>

## Features

- **Four tracks**, 48 kHz / 32-bit float, up to 30 minutes per track, stored on disk (not in memory)
- **Inputs:** USB audio class devices (pedalboards such as the HX Stomp, interfaces) through a USB-C OTG
  adapter, or the phone microphone. Automatic switching when you plug in. Each track picks its input
  channel (1, 2, … or 1+2 summed), so you can record several tracks at once from a multi-channel device
- **Transport:** play, stop, record, return to start, bar-wise rewind/forward, tap the tape to locate
- **Recording:** arm one or more tracks (the round button on each lane of the tape, or R on the strip), count-in (off/1/2 bars), metronome (off/while recording/always,
  with accent and volume), input monitoring per track (MON), auto-arm of the first empty track
- **Punch in/out** between the IN and OUT locators, **loop** playback (also loop-recording), locators
  draggable on the ruler and snapping to beats
- **Latency compensation**, automatic from Android's stream timestamps or measured with a click test,
  so overdubs line up with what you heard
- **Undo/redo** of the last take, bounce, import or clear
- **Mixer:** per track fader, pan, 3-band EQ with sweepable mid (100 Hz shelf, 200 Hz–5 kHz peak,
  8 kHz shelf), low cut, reverb and delay sends, mute and solo, peak meters. Master fader with stereo meter
- **Effects:** a Freeverb-style reverb (size, tone, return) and a tape-style stereo delay (time in ms or synced
  to the tempo, feedback, tone, ping-pong, return)
- **Bounce (ping-pong)** any tracks onto another, with or without the effects, optionally clearing the sources
- **Import** an audio file (WAV, MP3, M4A, FLAC, OGG …) onto a track at the playhead
- **Export** the mix (WAV 16/24-bit or M4A/AAC), separate tracks (dry mono WAVs or processed stereo WAVs),
  the whole song or between the locators – save to a folder or share directly
- **Projects:** new, open, rename, duplicate, delete, autosave. Back up or move a project as a `.sideb` file
  (a zip with the settings and a WAV per track) and import it again
- Tempo and metre with tap tempo, bar/beat counter
- Dark, light or automatic theme, English and Swedish, and a full manual inside the app (⋮ → Manual)

## Tips

- Use the **MIX / EQ** tabs to switch the knobs on the channel strips. Double-tap any knob or fader to reset it.
- Long-press a lane on the tape (or tap a track name) for the track menu: rename, input, import, bounce, clear.
- Long-press **IN** or **OUT** to jump to that locator.
- Recording over existing audio replaces it, like tape. Undo brings it back.
- With the phone microphone, monitor in headphones (or leave MON off) to avoid feedback.
- If overdubs land early or late, run *Settings → Measure latency* once for your setup.

## Download

**[Download the latest APK](https://github.com/jonsolberg/Side-B/releases/latest/download/SideB.apk)** · [all releases](https://github.com/jonsolberg/Side-B/releases)

To install the APK, allow your browser or file manager to *install unknown apps* when Android asks.

Requires Android 8.0 or later. USB recording needs a phone with USB host (OTG) support.

## Building

Push to GitHub – the workflow builds the APK and publishes `SideB.apk` on the `apk` branch and as a release.
Or open the folder in Android Studio and choose *Build → Build APK(s)*.

The screenshots come from pushing to the `screenshots` branch: a workflow runs the debug build in an
Android emulator with a synthesized demo song and commits the captures to that branch.

Release builds are signed with the key in the repository secrets `SIGNING_KEYSTORE_B64`,
`SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS` and `SIGNING_KEY_PASSWORD`. Without them the workflow
still builds (debug-signed) but doesn't publish anything.

## Credits

The reverb is based on Freeverb by Jezar at Dreampoint (public domain). The EQ uses the filter formulas
from Robert Bristow-Johnson's *Audio EQ Cookbook*.

## Support

Side B is free, open source and has no ads. If you find it useful, you can
[support me on Ko-fi](https://ko-fi.com/jonsolberg) ❤️

[![Support me on Ko-fi](https://img.shields.io/badge/Ko--fi-support%20me-FF5E5B?logo=ko-fi&logoColor=white)](https://ko-fi.com/jonsolberg)

## License

Copyright © 2026 Jon Solberg

This program is free software: you can redistribute it and/or modify it under the terms of the
GNU General Public License as published by the Free Software Foundation, either version 3 of the
License, or (at your option) any later version.

This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without
even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
[GNU General Public License](LICENSE) for more details.
