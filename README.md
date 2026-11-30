# Side B (Android)

An Android portastudio and sonic sketch pad for musicians on the go. Eight tracks, a little mixing desk
with EQ, reverb and delay, and the tape-machine workflow you know: arm, count in, record, overdub,
punch in, bounce and mix down. Record from your pedalboard or audio interface over USB-C (OTG adapter),
or with the phone's microphone when you want to sing an idea.

Everything runs on the phone – no accounts, no network, no ads.

<p align="center">
  <img src="docs/screenshot-main.png" width="200" alt="The tape with eight tracks, locators and the transport">
  <img src="docs/screenshot-eq.png" width="200" alt="The mixer on the EQ page, playing">
  <img src="docs/screenshot-fx.png" width="200" alt="Reverb and delay settings">
  <br>
  <img src="docs/screenshot-export.png" width="200" alt="Export: mix, separate tracks or a project backup">
  <img src="docs/screenshot-manual.png" width="200" alt="The manual inside the app">
  <img src="docs/screenshot-light.png" width="200" alt="Light theme">
</p>

## Features

- **Eight tracks**, 48 kHz / 32-bit float, up to 30 minutes per track, stored on disk (not in memory), with
  **virtual takes** – keep several versions of each track and pick the best
- **Inputs:** USB audio class devices (pedalboards such as the HX Stomp, interfaces) through a USB-C OTG
  adapter, or the phone microphone. Each track picks its input channel (1, 2, … or 1+2 summed) and has its own
  input trim, so you can record several tracks at once from a multi-channel device. Built-in **tuner**
- **Transport:** play, stop, record, return to start, bar-wise rewind/forward, **markers** (tap a marker on the
  ruler to edit it, drag it to move it, long-press ⏪/⏩ to jump between them), optional autoreturn
- **Recording:** arm tracks on the tape or the strips, count-in, metronome, input monitoring, **soft punch-in/out**
  (short crossfades), **punch** and **loop** between IN and OUT (drag the flags freely, double-tap to snap to a bar),
  latency compensation (automatic or measured), and recording on with the screen off
- **Varispeed** ±12 % on a wheel by the counter, like the pitch control on a cassette portastudio
- **Mixer:** per track fader, pan, 3-band EQ with sweepable mid, one-knob compressor, low cut, reverb and delay
  sends, mute, solo, meters – four strips at a time, flip between 1–4 and 5–8; master (always on screen) with
  fader, balance, mono check and limiter
- **Automation** of fader, pan and mute (read / touch-write), drawn on the tape
- **Cue mix** with a CUE level per track – on the phone, or on outputs 3–4 of a four-output USB interface
- **Effects:** a Freeverb-style reverb and a tape-style stereo delay (free or synced, ping-pong)
- **Editing on the tape:** hold and drag on a lane to select sound, drag it to move it (to another lane too),
  copy, cut, paste and silence, **stretch** it to a length (keeping the pitch or tape-style) and **quantize** its hits to a grid
- **Editing** of the IN–OUT range: copy, cut, paste, silence, fade in/out; copy or swap whole tracks; 25-step undo
- **Bounce (ping-pong)** tracks onto another, and **import** audio files (WAV, MP3, M4A, FLAC, OGG …)
- **Foot switch and MIDI:** learnable MIDI or Bluetooth-keyboard pedal buttons for the transport, punch, undo and
  markers; MIDI clock and start/stop out to sync a drum machine or looper
- **Export** the mix (WAV 16/24-bit or M4A, optionally normalised with fades) or separate tracks (dry or processed),
  the whole song or between the locators – save to a folder or share directly
- **Projects:** new, open, rename, duplicate, delete, autosave, and `.sideb` backups (a zip with a WAV per track)
- Dark, light or automatic theme, English and Swedish (also selectable in the app), keep-screen-on setting, and a
  full manual inside the app (⋮ → Manual)

## Tips

- Use the **MIX / EQ** tabs to switch the knobs on the channel strips. Double-tap any knob or fader to reset it.
- Tap a track name (or long-press its lane on the tape) for the track menu: arm, rename, input, takes, edit, import, bounce, clear, automation.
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
