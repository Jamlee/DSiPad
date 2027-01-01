# Install

One command on the iPad, one on the phone. Then pair them.

## 1 Before you start

- iPad: iOS 12.x, jailbroken, root over SSH.
- RetroArch or PPSSPP installed (RetroArch 1.22.2 build 497; PPSSPP 1.19.3).
- Phone: Android 8.0 or newer (minSdk 26), USB debugging on.
- Both on the same Wi-Fi.

An iPad mini 2 on iOS 12 knows neither an Xbox pad nor a DualShock 4. Pair the pad with the phone, never
with the iPad.

## 2 iPad

```sh
dpkg -i dsipad_0.4.2_iphoneos-arm.deb
```

This installs the daemon, the tweak and the UI app, then signs and starts them. Sileo and Filza work
too: open the same file.

```sh
launchctl list | grep dsipadd    # a pid means it runs
dpkg -r com.jamlee.dsipad        # uninstall
```

## 3 Phone

```sh
adb install -r DSiPad.apk
```

A ROM with an install guard refuses the first `adb install` with `Failure [-99]` (ColorOS does). Copy
the APK to the phone and open it once from the file manager; later upgrades over `adb` are allowed.

Open Settings → Accessibility → Downloaded services → DSiPad and turn it on. Pads are read through the
accessibility service, so there is no root and no second daemon. An update clears the switch, so turn it
on again after every install.

## 4 Pair

1. Open DSiPad and scan the LAN.
2. Pick your iPad. The dot turns green.
3. Connect a pad (DS4 over Bluetooth, Xbox 360 over OTG). Its card appears.
4. Open RetroArch or PPSSPP and load a game.

Nothing is sent before you bind an iPad, so no phantom pads appear there. Tap *reset* to disconnect.

The `P1` chip picks the slot. `P空` (short for "slot unused") keeps that slot off the iPad while the phone
still uses the pad.

Build and environment problems: [build.md](build.md).
