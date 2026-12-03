# DSiPad

**Play arcade games on a 10-year-old jailbroken iPad with a real PS4 / Xbox controller — without buying an MFi pad.**

English | [简体中文](README.zh-CN.md)

[![Platform](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android)](https://developer.android.com)
[![iOS](https://img.shields.io/badge/iOS-12.x%20jailbroken-000000?logo=apple)](https://checkra.in)
[![License](https://img.shields.io/badge/license-MIT-blue)](LICENSE)

> ⚠️ **This project is written entirely by AI.** No one has reviewed every line, there is no QA team, and there is no warranty. Every time you play a game on it, you are testing it. It has been run on real hardware (see *Requirements*), but treat it as a toy you are helping to shake out — if something breaks, please open an issue.

> Video walkthrough: https://www.youtube.com/watch?v=hHJ2rTVEriU&t=21s (Chinese narration) · [Bilibili mirror](https://www.bilibili.com/video/BV1cD1aztEXS/)

![Overview](docs/images/overview.png)

## The problem

iOS 12 only accepts *official MFi* controllers over Bluetooth. A DualShock 4 needs iOS 13+. So an iPad mini 2 running 12.5.8 is stuck: the emulator works, the screen and speakers are great, and there is no way to plug in a normal controller.

DSiPad routes around it. The pad plugs into an **Android phone**, the phone turns its input events into tiny UDP packets, and a **jailbreak tweak inside RetroArch** presents them as an MFi controller. The emulator never knows the pad is on another device.

The phone does no rendering and no screen mirroring — it is a protocol translator. Latency depends only on the local Wi-Fi hop.

## How it works

![Architecture](docs/images/architecture.png)

```
DS4 (Bluetooth)  ─┐
                  ├─▶ Android: ds4net ──UDP 9000──▶ iPad: dsipadd ─┬─▶ 9003 rdmfi ─▶ RetroArch
Xbox 360 (USB)   ─┘    + DSiPad app                  (daemon)      └─▶ 9009 DsiPad UI
```

| Piece | Where | Role |
|---|---|---|
| `ds4net` | Android (adb, no root) | Reads `/dev/input/event*`, resolves a stable device id, assigns ports P1–P4, sends frames |
| `DSiPad` app | Android | Bind the iPad address, port/mapping UI, pull-to-refresh |
| `dsipadd` | iPad (LaunchDaemon) | Owns UDP 9000, fans out to `9003` (tweak) and `9009` (UI) |
| `rdmfi` | iPad (injected into RetroArch) | Fakes a `GCController`, plus an on-screen latency bar |
| `DsiPad.app` | iPad | Shows which pads are live, their port and RTT |

Full packet formats and the control port are specified in [`docs/protocol.md`](docs/protocol.md).

## Features

- **Up to 4 pad sources → P1..P4**, physical or on-screen virtual pads, mixed freely.
- **Stable identity**: DS4 resolved by Bluetooth MAC (`EVIOCGUNIQ`), Xbox 360 falls back to its device name; two pads of the same model get `#2`. Unplug, replug, move port — it is still the same pad, with the same mapping.
- **No accidental output**: nothing is sent unless an iPad address is bound. The UI state and the wire state are the same thing.
- **No start/stop button**: plug in, play. Pull down to re-scan pads.
- **Per-port muting ("P empty")** and a 12-entry button remap, applied on the phone.
- **Screen stays clean**: no overlay buttons drawn over the game; the injected controller is invisible to the emulator's UI.
- Works with **no root** on the phone, and keeps sending after the phone screen turns off.

## Requirements

| | |
|---|---|
| iPad | iOS 12.x, **jailbroken** (tested: iPad mini 2 / iPad4,4 / 12.5.8 / Chimera 1.6.5) |
| Emulator | RetroArch iOS (tested 1.22.2 build 497), FBNeo core |
| Phone | Android 8.0+, **no root required** (tested: OPPO R17 Pro) |
| Pads | DualShock 4 (Bluetooth) and/or Xbox 360 (USB OTG); anything exposing a Linux evdev gamepad node with a usable name |
| Network | Both devices on the same LAN. No internet needed |

## Install

Step-by-step, both sides: **[docs/INSTALL.md](docs/INSTALL.md)** (English) · **[docs/INSTALL.zh-CN.md](docs/INSTALL.zh-CN.md)** (中文)

Short version:

```sh
# iPad (over SSH, as root) — the .deb route
dpkg -i dsipad_2.7.0_iphoneos-arm.deb

# Android
adb install -r DSiPad.apk
# rooted phones: the APK carries ds4net and starts it as root — skip the next two lines
adb push ds4net /data/local/tmp/ && adb shell chmod 755 /data/local/tmp/ds4net
adb shell "cd /data/local/tmp && (setsid nohup ./ds4net > ds4net.log 2>&1 </dev/null &)"
```

Then: open DSiPad on the phone → **Scan for iPad on the LAN** → tap your iPad → connect the pad over Bluetooth or OTG. The card appears, and RetroArch sees a controller.

## Repository layout

```
android/
  app/            DSiPad Android app (Java, no Gradle — build.ps1 drives aapt/javac/d8)
  native/         ds4net.c — the only native source, cross-compiled with the NDK
  build.ps1       builds out/DSiPad.apk
ios/
  DsiPad/         the on-device UI app (Objective-C, build.sh compiles on device)
  dsipadd/        the UDP fan-out daemon (C, LaunchDaemon plist included)
  rdmfi.m         the tweak: fake GCController + latency HUD
  install_v5.sh   builds and installs the tweak
  install_ipad.sh installs the daemon, tweak and app in one shot
packaging/
  DEBIAN/         control + postinst/prerm for the jailbreak .deb
  build_deb.py    packs the iPad binaries into dsipad_<ver>_iphoneos-arm.deb
tools/
  make_icons.py   regenerates every launcher icon from assets/icon-source.png
docs/
  protocol.md     authoritative packet + control-port spec
  INSTALL*.md     installation manual
  troubleshooting.md
CHANGELOG.md
AGENT.md          build commands, commit/release rules, legacy vs current notes
```

## FAQ

**Does it need a jailbreak?** Yes, on the iPad. The tweak has to run inside RetroArch's process. The phone needs no root.

**Why not just use Bluetooth on the iPad?** iOS 12 has no DS4 driver. Only MFi-certified pads work, and those cost more than the iPad is worth.

**Will the delay be noticeable?** It is one Wi-Fi hop plus a 30–60 Hz packet stream. In testing it sits in single-digit to low-tens of milliseconds on a clean 5 GHz network. Contention on 2.4 GHz is what hurts, not the phone's CPU.

**Can I use it outside RetroArch?** The tweak is filtered to RetroArch only. Other apps would need their own filter and a controller-API shim.

**Multiplayer?** Yes — up to four sources. The second player can be the on-screen pad on the phone.

More in [`docs/troubleshooting.md`](docs/troubleshooting.md).

## Changelog & releases

See [`CHANGELOG.md`](CHANGELOG.md). Release artefacts and notes live under **Releases**.

## License

MIT — see [LICENSE](LICENSE).

Not affiliated with Sony, Microsoft, Apple, or the RetroArch project. Controller and product names are trademarks of their owners, used here only to describe compatibility.
