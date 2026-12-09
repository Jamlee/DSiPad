# Install

One command on the iPad, two on the phone.

## Before you start

- iPad: iOS 12.x, jailbroken, root over SSH
- RetroArch installed (tested: 1.22.2, build 497)
- Phone: Android 10+, USB debugging on
- Both on the same Wi-Fi

The iPad's system (iPad mini 2, iOS 12) supports neither an Xbox pad nor a DualShock 4. Pair the pad
with the phone, never with the iPad.

## iPad

```sh
dpkg -i dsipad_0.2.0-beta.1_iphoneos-arm.deb
```

This installs the daemon, the tweak and the UI app, then signs and starts them. Sileo and Filza
work too — open the same file.

```sh
launchctl list | grep dsipadd    # a pid means it is running
dpkg -r com.jamlee.dsipad        # uninstall
```

## Phone

```sh
adb install -r DSiPad.apk
```

If the ROM refuses a first install (ColorOS does, with exit 99), copy the APK to the phone and open
it from the file manager. Once the app is installed, upgrading over `adb` is allowed.

Open Settings → Accessibility → Downloaded services → DSiPad and turn it on. Pads are read through
the accessibility service, so there is no root and no side daemon. Updating the app clears the
switch — turn it on again after every install.

## Pair

1. Open DSiPad, scan the LAN.
2. Pick your iPad. The dot turns green.
3. Connect a pad (DS4 over Bluetooth, Xbox 360 over OTG). Its card appears.
4. Open RetroArch and load a game.

Nothing is sent before you bind an iPad, so no phantom pads appear there. Tap *reset* to disconnect.

The `P1` chip picks the slot. `P空` ("slot unused", the literal UI text) keeps that slot off the iPad while the phone still uses the pad.

## Problems

| Symptom | Cause | Fix |
|---|---|---|
| iPad not in the scan | daemon down, or another subnet | `launchctl list \| grep dsipadd` |
| Card flaps online/offline | pad grabbed by another app, or Wi-Fi | close other apps, check Wi-Fi |
| Card shows, game ignores it | tweak not loaded | `input_joypad_driver = "mfi"` in `retroarch.cfg` |
| Stick only reacts at the end | old pad, not ±32768 | read the range with `PROBE` |
| Screen goes dark | vendor power saving | the app uses pseudo screen-off only |

Build and environment problems: [build.md](build.md).
