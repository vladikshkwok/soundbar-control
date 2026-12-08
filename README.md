# soundbar-control

Bluetooth Classic (SPP) control for the **Samsung HW-Q600F** soundbar — no remote needed.

The core of this repository is the **Android app** (`android/`) — a native Java client over RFCOMM SPP, no Gradle. The **Windows CLI** (`soundbar.py`) is a secondary client for quick commands from a PC: Python + pyserial over the SPP virtual COM port (AF_BTH socket fallback).

**English** · [Русский](README.ru.md)

## What works over SPP

| Setting | Command | Notes |
|---|---|---|
| Sound mode | EE 04 | Standard, Surround Sound, Game Pro, Adaptive Sound, DTS Virtual:X |
| Woofer level | EE 05 | −12 and −6…+6; raw value = level + 12 |
| 7-band EQ | EE 06 | −6…+6 per band, packed as nibbles (nibble = level + 6) |
| DRC | EE 0x13 | 0 = off, 1 = on; the soundbar echoes the frame back |

Everything else — volume, tone (treble/bass), channel levels, toggles (Voice/Night/Grouping/Private Rear/Virtual), SYNC — is **remote-only** on the HW-Q600F: there is no SPP set command for them. The volume state frame EE 02 stays constant `6E 07 03 00 00` no matter what. The Android app covers tone/channel/toggle changes with sound profiles that emulate remote key presses.

Master volume is controlled by the device: the Windows volume slider (AVRCP absolute volume) for the CLI, system volume for the app.

## Android app

The main client — everything below works on the soundbar over SPP, plus remote key emulation for the remote-only settings.

- Auto-selects and auto-connects to the soundbar by name (name contains "soundbar" / "q-series" / "q600" — the MAC changes on re-pairing, the name does not).
- Bottom navigation: **Home** (sound mode, woofer, DRC, sound profiles), **Equalizer** (7 bands, presets Ровный/Диалоги/Кино/Музыка, reset), **Journal** (frame log, EE command scan, DRC reset).
- Sound profiles (Кино / Игры / Музыка / Ночной) apply mode + channel/tone levels + woofer + toggles in one tap via remote key emulation.
- Every SPP frame is logged to `/sdcard/Android/data/com.vladikshkwok.soundbarcontrol/files/spp.log` with timestamps.

Build (needs JDK 17+ and Android SDK with build-tools 36 and platform android-35; Gradle is not required):

```powershell
powershell -ExecutionPolicy Bypass -File android\build-apk.ps1
adb install -r android\soundbar-control.apk
```

Output: `android/soundbar-control.apk`, debug-signed with a stable `android/debug.keystore` (gitignored), minSdk 23 / target 35.

## Windows CLI

Requires Windows with Bluetooth Classic, Python 3 and pyserial.

```sh
pip install -r requirements.txt
python soundbar.py <address> <command>
```

`<address>` is the soundbar's Bluetooth address in `XX:XX:XX:XX:XX:XX` format (e.g. `4A:D1:A5:10:52:68`). The soundbar must be in Bluetooth mode (or powered on in standby), otherwise the SPP service is inactive.

| Command | Description |
|---|---|
| `read` | Current state (mode, woofer, equalizer) |
| `modes` | List of available sound modes |
| `mode <name>` | Set mode |
| `woofer-range` | List available woofer levels |
| `woofer <value>` | Set woofer level |
| `eq <l0> <l1> <l2> <l3> <l4> <l5> <l6>` | Set 7-band EQ (−6…+6): 150 Hz, 300 Hz, 600 Hz, 1.2 kHz, 2.5 kHz, 5 kHz, 10 kHz |
| `drc <0\|1>` | DRC: 0 — off, 1 — on |

Examples:

```sh
python soundbar.py 4A:D1:A5:10:52:68 mode "Game Pro"
python soundbar.py 4A:D1:A5:10:52:68 woofer -3
python soundbar.py 4A:D1:A5:10:52:68 eq 0 0 0 0 0 0 0
python soundbar.py 4A:D1:A5:10:52:68 drc 1
```

## Protocol (briefly)

- Frame: `FF <marker ED|EE> <length> <command> <payload>`; frame size = length + (4 if EE, else 3).
- Identify: `ff ed 02 ee 00` → model `HW-Q600F`.
- State: request `ff ee 05 01 00 00 00 00 00`; the reply contains frames for commands 2 (status), 4 (mode), 5 (woofer), 6 (EQ), 0x13 (DRC), 0x14 and 0x15 (end marker).
- Remote key emulation: F3 key frames (pages 0x34 CH LEVEL / 0x35 TONE / 0x36 SYNC / 0x37 woofer / 0x3c EQ, value up/down 0x1b/0x1c, next/prev band 0x0c/0x42, commit 0x40) and F5 frames (menu items, e.g. 0x19 settings menu).
- On Windows the SPP COM port is found by BTHENUM hwid (reversed MAC + `1101`); it can change after reconnects.
- Protocol decoded from firmware (`research/samsung-hw-q600f` in the parent workspace) and confirmed live over SPP.

## Tests

```sh
python -m unittest test_soundbar
```

Unit tests need no Bluetooth. Hardware smoke test (soundbar on, BT mode):

```sh
python soundbar.py 4A:D1:A5:10:52:68 read
```

### If the voice or the center disappears after a burst of test commands

A batch of rapid SPP set commands can leave the soundbar's DSP in a transient state that is invisible in the settings: channel levels read 0, mode Standard — but the center channel processing is muted, and only the low end of the voice reaches the woofer. Changing mode or levels does not help; a full reset does — hold **+** and **−** on the soundbar.

The usual trigger is the speaker test from older app builds: it opened the service monitor (`F5 0x47`, which does not fire on the device) and then blindly walked 9 menu items forward + Up + Enter, toggling whatever it landed on. A single such "blind" tap was enough to mute the center channel processing. The current build has no speaker test.

## Community & related projects

- [ha_samsung_soundbar_local](https://github.com/V4n1X/ha_samsung_soundbar_local) — Home Assistant integration with local control of Wi-Fi Samsung soundbars: HTTP/XML API on port 56001, woofer −12…+6, 7-band EQ presets, sound mode. Same control domain as this project but a different transport (LAN vs SPP); the HW-Q600F has no Wi-Fi, so it is SPP-only.
- Reddit r/Soundbars: [owner impressions](https://www.reddit.com/r/Soundbars/comments/1oczmxc/anyone_own_the_samsung_q600f_need_your_thoughts/), [best settings](https://www.reddit.com/r/Soundbars/comments/1y17il7/best_settings_for_samsung_q600f/), [settings tips](https://www.reddit.com/r/Soundbars/comments/1y9njw0/samsung_q600f_settings/).
- [AVForums](https://www.avforums.com/threads/checking-currently-installed-firmware-on-samsung-soundbar.2307575) — Samsung soundbar threads (firmware, settings).
- [DNS-shop.ru](https://www.dns-shop.ru/product/opinion/8e1fddbb37afd582/saundbar-samsung-hw-q600f-cernyj) — customer reviews in Russian.