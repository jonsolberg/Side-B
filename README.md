# Side B (Android)

An eight-track portastudio for catching musical ideas on your phone. Record from your pedalboard or audio
interface over USB-C, or with the phone's microphone – then overdub, punch in, edit and mix down.
No accounts, no network, no ads.

<p align="center">
  <img src="docs/screenshot-main.png" width="200" alt="The tape with eight tracks, locators and the transport">
  <img src="docs/screenshot-eq.png" width="200" alt="The mixer on the EQ page, playing">
  <img src="docs/screenshot-light.png" width="200" alt="Light theme">
</p>

## Features

- **Eight tracks** (48 kHz, 32-bit float, up to 30 min each) with virtual takes, and a desk showing four strips at a time
- **Record** from USB audio devices or the mic, several tracks at once; count-in, metronome, monitoring,
  punch-in, loop, latency compensation, tuner and varispeed
- **Mix** with fader, pan, 3-band EQ, compressor, reverb and delay sends, cue mix and automation;
  master with balance, mono check and limiter
- **Edit on the tape:** select, move, copy, cut and paste sound; stretch it to a length and quantize it to the grid
- **Bounce** tracks, **import** audio files, 25-step undo
- **Foot switch and MIDI** control, MIDI clock out
- **Tactus:** tempo, time signature and play/stop go to [Tactus](https://github.com/jonsolberg/tactus) on a Garmin watch – feel the click on your wrist
- **Export** the mix or separate tracks as WAV or M4A; projects with backups
- Dark and light theme, English and Swedish, and a full manual in the app

## Download

**[Download the latest APK](https://github.com/jonsolberg/Side-B/releases/latest/download/SideB.apk)** –
Android 8.0 or later; USB recording needs USB host (OTG) support. Allow *install unknown apps* when Android asks.

## Building

Push to GitHub and the workflow builds the APK, signed with the key in the repository secrets
(`SIGNING_KEYSTORE_B64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`), and
publishes it as a release. Pushing to the `screenshots` branch takes new screenshots in an emulator.
Or open the folder in Android Studio and build there.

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

Additional permission under GNU GPL version 3 section 7: if you modify this program, or any covered
work, by linking or combining it with the Garmin Connect IQ Mobile SDK (or a modified version of that
library), containing parts covered by the terms of the Connect IQ SDK license, the licensors of this
program grant you additional permission to convey the resulting work.
