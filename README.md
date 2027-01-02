# DSiPad

Play RetroArch and PPSSPP on a jailbroken iPad with a PS4 or Xbox pad.

An iPad mini 2 on iOS 12 knows neither pad. So the phone reads the pad and sends every change to the
iPad over the LAN. A daemon on the iPad hands the packets to a tweak, and the tweak reports an
ordinary MFi pad to the game.

English | [简体中文](README.zh-CN.md)

> Written by AI, unreviewed.

**Current build: `v0.4.2`.** Known issues are in [CHANGELOG.md](CHANGELOG.md).

Video: [YouTube](https://www.youtube.com/watch?v=hHJ2rTVEriU&t=21s) · [Bilibili](https://www.bilibili.com/video/BV1cD1aztEXS/)

## 1 Screenshots

<div style="display: flex; justify-content: center; align-items: center; gap: 20px; margin: 20px 0;">
  <img src="docs/images/app-android.png" alt="DSiPad on Android" height="300" style="border-radius: 8px; box-shadow: 0 4px 8px rgba(0,0,0,0.1);">
  <img src="docs/images/app-ipad.png" alt="DsiPad on iPad" height="300" style="border-radius: 8px; box-shadow: 0 4px 8px rgba(0,0,0,0.1);">
</div>

## 2 How it works

Pad → phone (UDP) → iPad daemon → tweak → RetroArch or PPSSPP.

The phone only translates input. It never renders or mirrors the game.

```
DS4 (Bluetooth) --+
                  +--> Android: DSiPad --UDP 9000--> iPad: dsipadd (daemon) --+
Xbox 360 (USB)  --+
                                                                              |
                                                                              +--> 9003 rdmfi --> RetroArch
                                                                              +--> 9004 rdmfi --> PPSSPP
                                                                              +--> 9009 DsiPad UI
```

Ports and wire tokens have one source, `protocol.json`. One frame's bytes are frozen in
`test/golden/pad_frame.txt`, and a case on each side parses that file.

## 3 Requirements

- iPad: iOS 12.x, jailbroken. RetroArch iOS 1.22.2 (build 497) with the FBNeo core, PPSSPP 1.19.3.
- Phone: Android 8.0 or newer (minSdk 26). No root. Tested on Android 10, ColorOS V7.1, OPPO R17 Pro.
- Pads: DualShock 4 over Bluetooth, Xbox pads, Xbox 360 over USB OTG, any evdev pad.
- Network: one LAN. No internet needed.

## 4 Install

Steps: [docs/INSTALL.md](docs/INSTALL.md) · [中文](docs/INSTALL.zh-CN.md). Packages: [Releases](https://github.com/Jamlee/DSiPad/releases).

```sh
dpkg -i dsipad_0.4.2_iphoneos-arm.deb   # iPad, SSH as root
adb install -r DSiPad.apk               # phone
```

Then turn on the DSiPad accessibility service, scan for the iPad and tap it, and connect the pad.

## 5 Development

You need JDK 17+, the Android SDK, and `uv` for the Python side. Machine paths and device addresses go
in `.env`, copied from `.env.example`; see [docs/build.md](docs/build.md).

```sh
python test/gate.py --level pre-commit    # static checks + unit cases, no device
python test/gate.py --level pre-push      # + APK and androidTest builds, AVD, iPad UI
python test/gate.py --level pre-release   # + artefact checks, archive to dist/
```

A gate checks what its level needs before the first case. If something is missing it refuses to
start with exit 2. Nothing is recorded as skipped.

## 6 Controllers

| Pad | Connection | Android | State |
|---|---|---|---|
| DualShock 4 (CUH-ZCT1/ZCT2) | Bluetooth, USB | 10+ | In daily use on a real pad |
| Xbox 360 wired | USB + OTG | 9+ | In daily use on a real pad |
| Xbox Wireless (One S/X, Series X\|S) | Bluetooth, USB | 9+ | Simulated with a fake pad |
| Switch Pro (HAC-013) | Bluetooth | 10+ | Simulated with a fake pad |
| Joy-Con 1st gen, single | Bluetooth | 9+ | Simulated with a fake pad |
| Joy-Con 1st gen, pair | Bluetooth | 9+ | Simulated with a fake pad |
| Joy-Con 2, Switch 2 Pro, NSO GameCube Controller | Bluetooth LE, private protocol | 9+ | In-app BLE client, not verified on a real pad |
| Xbox One (2013) | USB + OTG only | 9+ | Simulated with a fake pad |
| Xbox Elite Wireless 2 | Bluetooth, USB | 9+ | Simulated with a fake pad |
| DualSense (PS5) | Bluetooth, USB | 12+ | Simulated with a fake pad |
| DualSense Edge | Bluetooth, USB | 14+ | Simulated with a fake pad |

The `Android` column is the version where the system starts to recognise that pad. It is not this
app's floor: the app is `minSdk 26`, so it installs on Android 8.0.

`Simulated with a fake pad` means `android/simpad` builds a pad with the same ids and sticks, and the
whole path runs through the app. Details in [docs/CONTROLLERS.md](docs/CONTROLLERS.md).

The BLE pads speak a private protocol. No fake pad can copy it. The app decodes them itself, on no
real pad yet, so the first real one may need a constant changed. The USB-only Xbox pads need an OTG
adapter, and some phones do not see them.

## 7 FAQ

- **Jailbreak?** iPad yes, inside the target app. Phone: no root.
- **Lag?** 7–8 ms over one Wi-Fi hop. The first packets after the phone's Wi-Fi sleeps are slower:
  that is power saving, not the link.
- **Other apps?** The tweak targets RetroArch and PPSSPP.
- **Multiplayer?** Up to four sources, physical and on-screen mixed.

## 8 License

MIT. Not affiliated with Sony, Microsoft, Apple or RetroArch. [CHANGELOG](CHANGELOG.md).
