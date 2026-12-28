# DSiPad

Use a PS4 / Xbox controller on a jailbroken old iPad — no MFi pad. An iPad mini 2 on iOS 12
supports neither an Xbox pad nor a DualShock 4, which is why the pad pairs with the phone and every
change is forwarded to the iPad.

English | [简体中文](README.zh-CN.md)

> Written by AI, unreviewed.

**Current build: `v0.3.1`** — features are in and the core paths work; known issues are in [CHANGELOG.md](CHANGELOG.md).

Video: [YouTube](https://www.youtube.com/watch?v=hHJ2rTVEriU&t=21s) · [Bilibili](https://www.bilibili.com/video/BV1cD1aztEXS/)

## Screenshots

<div style="display: flex; justify-content: center; align-items: center; gap: 20px; margin: 20px 0;">
  <img src="docs/images/app-android.png" alt="DSiPad on Android" height="300" style="border-radius: 8px; box-shadow: 0 4px 8px rgba(0,0,0,0.1);">
  <img src="docs/images/app-ipad.png" alt="DsiPad on iPad" height="300" style="border-radius: 8px; box-shadow: 0 4px 8px rgba(0,0,0,0.1);">
</div>

## How it works

Pad → Android phone (UDP) → iPad daemon → tweak fakes an MFi controller into RetroArch and PPSSPP. The phone only translates input; it never renders or mirrors the game.

```
DS4 (Bluetooth)  ─┐
                  ├─▶ Android: DSiPad ──UDP 9000──▶ iPad: dsipadd ─┬─▶ 9003 rdmfi ─▶ RetroArch
Xbox 360 (USB)   ─┘                         (daemon)               ├─▶ 9004 rdmfi ─▶ PPSSPP
                                                                  └─▶ 9009 DsiPad UI
```

Packet formats: `protocol.json` (tokens and ports), `test/golden/pad_frame.txt` (bytes, parsed by a
case on each side).

## Requirements

- iPad: iOS 12.x, jailbroken; RetroArch iOS 1.22.2 (build 497) with the FBNeo core, PPSSPP 1.19.3
- Phone: Android 10+, no root. Tested on Android 10 (ColorOS V7.1, OPPO R17 Pro)
- Pads: DualShock 4 (Bluetooth), Xbox wireless controller, Xbox 360 (USB OTG), any evdev pad
- Network: same LAN, no internet

## Install

Guide: [docs/INSTALL.md](docs/INSTALL.md) · [中文](docs/INSTALL.zh-CN.md). Binaries: [Releases](https://github.com/Jamlee/DSiPad/releases).

```sh
dpkg -i dsipad_0.3.1_iphoneos-arm.deb   # iPad, SSH as root
adb install -r DSiPad.apk               # Android
```

Then: enable the DSiPad accessibility service, scan for and tap the iPad, connect the pad.

ColorOS (the tested ROM) refuses a first install over `adb`; copy the APK to the phone and open it
from the file manager. Upgrades over `adb` work once the app is installed.

## Development

JDK 17+, Android SDK, and `uv` for the Python side. Paths go in `AGENTS.local.md` (see
[docs/build.md](docs/build.md)).

```sh
python test/gate.py --level pre-commit    # static checks + unit cases, no device
python test/gate.py --level pre-push      # + APK and androidTest builds, AVD, iPad UI
python test/gate.py --level pre-release   # + device suites, archive to dist/
```

A gate checks what its level needs before the first case and refuses to start (exit 2) when one is
missing: `pre-commit` wants python + Gradle/JDK + SDK, `pre-push` adds a rootable AVD and Xcode on
the Mac, `pre-release` adds the phone and the iPad. Nothing is recorded as skipped.

## FAQ

- **Jailbreak?** iPad yes, inside the target app. Phone: no root.
- **Lag?** 7–8 ms over one Wi-Fi hop. The first packets after the phone's Wi-Fi sleeps are slower: power saving, not the link.
- **Other apps?** The tweak targets RetroArch and PPSSPP.
- **Multiplayer?** Up to four sources, physical and on-screen mixed.

## License

MIT. Not affiliated with Sony, Microsoft, Apple or RetroArch. [CHANGELOG](CHANGELOG.md).
