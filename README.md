# DSiPad

Use a PS4 / Xbox controller on a jailbroken iPad — no MFi pad.

English | [简体中文](README.zh-CN.md)

> Written by AI, unreviewed.

Video: [YouTube](https://www.youtube.com/watch?v=hHJ2rTVEriU&t=21s) · [Bilibili](https://www.bilibili.com/video/BV1cD1aztEXS/)

## Screenshots

<div style="display: flex; justify-content: center; align-items: center; gap: 20px; margin: 20px 0;">
  <img src="docs/images/app-android.png" alt="DSiPad on Android" height="300" style="border-radius: 8px; box-shadow: 0 4px 8px rgba(0,0,0,0.1);">
  <img src="docs/images/app-ipad.png" alt="DsiPad on iPad" height="300" style="border-radius: 8px; box-shadow: 0 4px 8px rgba(0,0,0,0.1);">
</div>

## How it works

Pad → Android phone (UDP) → iPad daemon → RetroArch tweak fakes an MFi controller. The phone only translates input; it never renders or mirrors the game.

```
DS4 (Bluetooth)  ─┐
                  ├─▶ Android: DSiPad ──UDP 9000──▶ iPad: dsipadd ─┬─▶ 9003 rdmfi ─▶ RetroArch
Xbox 360 (USB)   ─┘                         (daemon)               └─▶ 9009 DsiPad UI
```

Packet formats: [docs/protocol.md](docs/protocol.md).

## Requirements

- iPad: iOS 12.x, jailbroken; RetroArch iOS + FBNeo
- Phone: Android 8.0+, no root. Tested on 8.0, 8.1, 9, 10 and 11
- Pads: DualShock 4 (Bluetooth), Xbox 360 (USB OTG), any evdev pad
- Network: same LAN, no internet

## Install

Guide: [docs/INSTALL.md](docs/INSTALL.md) · [中文](docs/INSTALL.zh-CN.md). Binaries: [Releases](https://github.com/Jamlee/DSiPad/releases).

```sh
dpkg -i dsipad_0.1.0_iphoneos-arm.deb   # iPad, SSH as root
adb install -r DSiPad.apk               # Android
```

Then: enable the DSiPad accessibility service, scan for and tap the iPad, connect the pad.

## Development

JDK 17+, Android SDK, `pytest`. Paths go in `AGENTS.local.md` (see [docs/build.md](docs/build.md)).

```sh
python test/gate.py --level pre-commit    # static checks + unit cases
python test/gate.py --level pre-push      # + APK build
python test/gate.py --level pre-release   # + device, archive, report
```

Device-off steps report SKIP with a reason; they are not a pass.

## FAQ

- **Jailbreak?** iPad yes, inside RetroArch. Phone: no root.
- **Lag?** One Wi-Fi hop, 30–60 Hz. Low tens of ms on clean 5 GHz.
- **Other apps?** The tweak targets RetroArch only.
- **Multiplayer?** Up to four sources, physical and on-screen mixed.

## License

MIT. Not affiliated with Sony, Microsoft, Apple or RetroArch. [CHANGELOG](CHANGELOG.md).
