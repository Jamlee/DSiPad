# Installation Guide (English)

For a first-time setup. No internet access to this project is needed — both devices just need to be on the same router.

- Time: 30–45 minutes (most of it goes to jailbreaking and installing RetroArch)
- You touch: iPad (jailbreak + one command) and an Android phone (install APK + start a background binary)
- You do **not** need: phone root, a developer account, or Xcode

---

## 0. Check prerequisites first

| Check | Requirement | How to verify |
|---|---|---|
| iPad OS | iOS 12.x | Settings → General → About |
| Jailbreak | Root SSH works | `ssh root@<ipad-ip>` |
| Emulator | RetroArch installed | Icon on the home screen, launches |
| Phone | Android 8.0+, USB debugging on | `adb devices` lists it |
| Network | Same subnet | both can ping each other |

> The jailbreak is not provided by this project. DSiPad only runs on an **already jailbroken** device.

---

## 1. iPad side

### 1.1 Tools

A jailbroken environment normally ships `clang`, `ldid` and `uicache`. If anything is missing, install it from Cydia/Sileo:

```sh
which clang ldid uicache sbreload
```

### 1.2 Install RetroArch

**Tested with the App Store build of RetroArch 1.22.2 (build 497).** Other versions usually work, but the tweak injection path or the MFi driver name may differ — if something misbehaves, align to this version first.

The easiest route is the App Store. If the device is too old for that, take the `apple/ios-arm64` IPA from the official buildbot, unpack it to `/Applications/RetroArch.app`, sign it with `ldid -S` and register it with `uicache --path /Applications/RetroArch.app`.

Two gotchas:

- `uiopen` cannot start a GUI app from an SSH session — **tap the icon on the home screen** once.
- On first launch check Settings → Video / Audio so you know sound and fullscreen work before debugging anything else.

### 1.3 Option A: install the .deb (recommended)

A jailbroken device already has `dpkg`. Copy `dsipad_2.6.0_iphoneos-arm.deb` to the iPad and run:

```sh
dpkg -i dsipad_2.6.0_iphoneos-arm.deb
```

The package lays down all three components and, in its `postinst`, re-signs the binaries, starts `dsipadd` and refreshes the home screen icon. Jump to 1.5 to verify.

Remove it with:

```sh
dpkg -r com.jamlee.dsipad
```

You can also open the same file in Sileo or Filza and install it from there.

### 1.4 Option B: install with the script

Use this if you want to swap in your own binaries or see every step.

Copy the release tarball (`dsipad-ipad-*.tar.gz`) to the iPad, unpack it and run:

```sh
mkdir -p /var/root/dsipad && cd /var/root/dsipad
tar xzf dsipad-ipad-v2.6.0.tar.gz
cd dsipad-ipad-v2.6.0
sh install_ipad.sh
```

| Component | Installed to | Role |
|---|---|---|
| `dsipadd` + `com.jamlee.dsipadd.plist` | `/chimera/demo/dsipadd`, `/Library/LaunchDaemons/` | Resident daemon, owns UDP 9000 |
| `rdmfi.dylib` + `rdmfi.plist` | `/usr/lib/TweakInject/` | Injected into RetroArch, presents a fake MFi pad |
| `DsiPad` + `Info.plist` | `/Applications/DsiPad.app/` | Card UI |

Manual equivalent, if the script fails:

```sh
cp dsipadd /chimera/demo/dsipadd && chmod 755 /chimera/demo/dsipadd
ldid -S -S/chimera/demo/ent3.plist /chimera/demo/dsipadd   # must sign at the final path
cp com.jamlee.dsipadd.plist /Library/LaunchDaemons/
launchctl unload /Library/LaunchDaemons/com.jamlee.dsipadd.plist 2>/dev/null
launchctl load -w /Library/LaunchDaemons/com.jamlee.dsipadd.plist

cp rdmfi.dylib rdmfi.plist /usr/lib/TweakInject/
ldid -S /usr/lib/TweakInject/rdmfi.dylib

mkdir -p /Applications/DsiPad.app
cp DsiPad Info.plist /Applications/DsiPad.app/
ldid -S /Applications/DsiPad.app/DsiPad
uicache --path /Applications/DsiPad.app
```

### 1.5 Verify the iPad side

```sh
launchctl list | grep dsipadd        # must show a pid
tail -5 /chimera/demo/dsipadd.log    # expect "开始监听 UDP 9000"
```

The daemon answers discovery probes. From any other machine:

```sh
printf 'WHOAMI' | nc -u -w1 <ipad-ip> 9000    # expect HERE iPad mini 2 · iOS 12.5.8
```

---

## 2. Android side

### 2.1 Install the app

```sh
adb install -r DSiPad.apk
```

Open it: the home card shows *iPad address · scan the LAN*.

### 2.2 Push the native relay

> **Why isn't the APK enough on its own?**
> The APK ships `ds4net` inside it, but reading a pad means opening `/dev/input/event*`, and those nodes are `root:input 660`.
> A normal app uid is not in the `input` group (measured: app uid 10283, groups are inet and friends; `shell` has 1004 input),
> so **on a non-rooted phone the relay has to be started once over `adb shell`** — the same limit every raw-input tool on Android hits.
> **On a rooted phone you can ignore all of this**: the app unpacks `ds4net` and starts it under root by itself, so a single APK really is enough.

The release ships a prebuilt `ds4net` (arm64, works on Android 8+):

```sh
adb push ds4net /data/local/tmp/
adb shell chmod 755 /data/local/tmp/ds4net
adb shell "cd /data/local/tmp && (setsid nohup ./ds4net > ds4net.out 2>&1 </dev/null &)"
adb shell pidof ds4net
adb shell tail -5 /data/local/tmp/ds4net.out
```

Expect `控制口 0.0.0.0:9101`, `扫描中`, and one `已独占 /dev/input/eventN` per controller.

**Build it yourself** (if you changed the code):

```powershell
$ndk = "$env:LOCALAPPDATA\Android\Sdk\ndk\21.4.7075529\toolchains\llvm\prebuilt\windows-x86_64\bin\aarch64-linux-android26-clang.cmd"
& $ndk -O2 -o ds4net android\native\ds4net.c
```

### 2.3 Auto-start (optional)

No system service is installed — after a reboot, re-run the command from 2.2. To automate it, add the same command as a boot action in Tasker or MacroDroid.

---

## 3. Pair and play

### 3.1 Connect a controller

**DualShock 4 (Bluetooth)**: hold `PS` + `Share` until the light bar double-flashes, pair from the phone's Bluetooth list. Android reports it as `Wireless Controller`.

**Xbox 360 (USB)**: plug it in through an OTG cable or a USB hub. It shows up as `Microsoft X-Box 360 pad`.

A card appears on the phone with the controller name and its slot label at the bottom-left.

### 3.2 Bind the iPad

1. Tap *scan the LAN*
2. Pick your iPad (`iPad mini 2 · iOS 12.5.8`)
3. The dot turns green — bound, and streaming has started

**Before a binding exists the phone sends nothing to the iPad**, so no phantom pads ever show up on the iPad. Tap *reset* to disconnect.

Manual entry works too: the iPad's LAN IP, port stays 9000.

### 3.3 Slots, mapping, and P空

Tap the `P1` chip to open the slot list:

| Choice | Meaning |
|---|---|
| `P1　空闲` | route this pad to player 1 |
| `P空　<name>` | this slot is not pushed to the iPad, but the phone still owns the pad |

`⚙ 映射` opens the 12-entry table, formatted `target ← source`, default `0..11`. Mapping applies on the phone and takes effect immediately.

### 3.4 Two players

*+ Virtual pad* claims a free slot; *open on-screen pad* on that card gives a fullscreen touch controller. One player on a physical pad, the other on the phone screen.

---

## 4. Post-install checklist

Stop at the first item that fails:

1. `launchctl list | grep dsipadd` shows a pid
2. `dsipadd.log` contains `开始监听 UDP 9000`
3. `adb shell pidof ds4net` shows a pid
4. A controller card appears on the phone, marked online
5. Scanning lists the iPad; selecting it turns the dot green
6. The same card appears in DsiPad on the iPad (name, P1, latency)
7. In RetroArch, `Start` pauses the game

---

## 5. Uninstall

```sh
dpkg -r com.jamlee.dsipad        # deb install

# or, for a script install:
launchctl unload /Library/LaunchDaemons/com.jamlee.dsipadd.plist
rm -f /Library/LaunchDaemons/com.jamlee.dsipadd.plist
rm -f /chimera/demo/dsipadd /chimera/demo/dsipadd.log
rm -f /usr/lib/TweakInject/rdmfi.dylib /usr/lib/TweakInject/rdmfi.plist
rm -rf /Applications/DsiPad.app
uicache && sbreload

# Android
adb shell pkill -f /data/local/tmp/ds4net
adb shell rm -f /data/local/tmp/ds4net /data/local/tmp/ds4ipad.conf
adb uninstall com.jamlee.ds4ipad
```

---

## 6. When it does not work

| Symptom | Likely cause | Fix |
|---|---|---|
| iPad never appears in the scan | `dsipadd` not running, or different subnet | `launchctl list`, `tail dsipadd.log` |
| Card flaps online/offline | another process is stealing the pad, or Wi-Fi is flaky | look for repeated `已独占` / `已释放` in `ds4net.out` |
| Card shows on iPad but the game ignores it | tweak not loaded, or RetroArch is not on the mfi driver | check `Documents/rd_mfi.log`; set `input_joypad_driver = "mfi"` in `retroarch.cfg` |
| Stick only registers at the very end | old pad with a non-±32768 range | read the range with `PROBE` (`EVIOCGABS`) |
| Slot keeps reverting | a stale slot is still cached on the phone | re-pick the slot in the dialog; don't hand-edit the config |
| Dies when the phone screen locks | vendor power saving freezes the app | whitelist DSiPad from battery optimization |

More in [`troubleshooting.md`](troubleshooting.md).
