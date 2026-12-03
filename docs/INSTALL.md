# Installation Guide (English)

One command on the iPad, two on the phone.

## 0. Prerequisites

- iPad: iOS 12.x, **already jailbroken**, root SSH works
- RetroArch installed (verified: **App Store build 1.22.2 / build 497**)
- Phone: Android 8.0+, USB debugging on
- Both on the same Wi-Fi

## 1. iPad: install the deb

Copy `dsipad_2.6.0_iphoneos-arm.deb` to the iPad and run:

```sh
dpkg -i dsipad_2.6.0_iphoneos-arm.deb
```

It installs the daemon, the RetroArch tweak and the card UI in one go, then re-signs and starts everything. Opening the same file in Sileo or Filza works too.

```sh
launchctl list | grep dsipadd        # a pid means it is running
dpkg -r com.jamlee.dsipad            # uninstall
```

## 2. Phone: install the app and start the relay once

```sh
adb install -r DSiPad.apk
adb push ds4net /data/local/tmp/ && adb shell chmod 755 /data/local/tmp/ds4net
adb shell "cd /data/local/tmp && (setsid nohup ./ds4net > ds4net.log 2>&1 </dev/null &)"
```

On a rooted phone the last two lines are unnecessary: the APK carries `ds4net` and starts it as root when the app opens.

Why a non-rooted phone can't skip that step: pads are read through `/dev/input/event*`, which is `root:input 660`, and a normal app uid isn't in the `input` group.

Re-run the start command after a reboot.

## 3. Pair

1. Open DSiPad → **scan the LAN for your iPad**
2. Pick the iPad; the dot turns green
3. Connect a pad (DS4 over Bluetooth, Xbox 360 through an OTG cable) — its card appears
4. Open RetroArch on the iPad and load a game

**Nothing is sent to the iPad before a binding exists**, so no phantom pads show up there. Tap *reset* to disconnect.

The `P1` chip on a card changes its slot; `P空` keeps that slot off the iPad while the phone still uses the pad.

## 4. When something breaks

| Symptom | Cause | Fix |
|---|---|---|
| iPad never appears in the scan | daemon not running / different subnet | `launchctl list \| grep dsipadd` |
| Card flaps online and offline | pad stolen by another process / flaky Wi-Fi | check `/data/local/tmp/ds4net.log` |
| Card shows, game ignores it | tweak not loaded | set `input_joypad_driver = "mfi"` in `retroarch.cfg` |
| Stick only registers at the end | old pad, non-±32768 range | read the range with `PROBE` (`EVIOCGABS`) |
| Dies when the phone locks | vendor power saving | whitelist DSiPad from battery optimization |

More in [`troubleshooting.md`](troubleshooting.md).
