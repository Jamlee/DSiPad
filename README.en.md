# DSiPad · English

Bridge a real gamepad (PS4 DualShock 4 and friends) — or an on-screen virtual pad on your phone — into RetroArch on a jailbroken iPad. A tweak injected into the RetroArch process fabricates a **virtual MFi controller**, so the emulator core sees what looks like a native `GCController`. Real GameController input path, not coordinate tapping.

- [中文说明](README.zh-CN.md)
- Wire format: [docs/protocol.md](docs/protocol.md)
- Troubleshooting: [docs/troubleshooting.md](docs/troubleshooting.md)

## Contents

1. [What it does](#what-it-does)
2. [Architecture](#architecture)
3. [Repository layout](#repository-layout)
4. [Install](#install)
5. [Everyday usage](#everyday-usage)
6. [Config and protocol](#config-and-protocol)
7. [iPad side notes](#ipad-side-notes)
8. [FAQ](#faq)
9. [Development](#development)

---

## What it does

- Up to **4 pad sources → players 1..4**; each source is either a physical pad or the phone's on-screen pad.
- Port ownership (Px) is mutually exclusive and cached per device name: unplug and replug, and the pad returns to its old slot with its mappings.
- The native daemon `EVIOCGRAB`s the pad, so steering a game never leaks into the Android UI; pressing **Stop** releases the grab immediately.
- Keeps forwarding while the phone screen is off (foreground service holding a wake lock plus a high-performance Wi-Fi lock).
- Out of scope: direct Bluetooth pad pairing on iOS 13+, RetroArch netplay, screen streaming.

## Architecture

```
physical pad ──bluetooth──▶ /dev/input/eventN
                                 │
                                 ▼
  ds4net (native binary, runs as adb shell, no root)
  ├─ scans /dev/input every 2 s: hot-plug, grabs on sight with EVIOCGRAB
  ├─ parses evdev at 60 Hz: buttons / sticks / triggers / hat
  ├─ remaps into RetroPad bit positions
  └─ UDP ──▶ <iPad>:9000   "DS4P <port> <seq> <bits> ..."
                                            │
DSiPad app (com.jamlee.ds4ipad)             │
├─ pad-source cards (physical auto, virtual manual)
├─ port ownership P1–P4 + button mapping    │
├─ full-screen multitouch virtual pad       │
├─ BridgeService (foreground, screen-off)   │
└─ 127.0.0.1:9101 control channel           │
   (PING status / CONF config / LOG tail)   │
                                            ▼
             iPad: /usr/lib/TweakInject/rdmfi.dylib
             injected into RetroArch, creates 1–4 fake GCControllers on demand
                                            │
                                            ▼
             RetroArch 1.22.2 → mfi_joypad driver → core (FBNeo)
```

Why two halves: only the `shell`/`input` group can read `/dev/input`, while UI, mapping and the virtual pad belong in an app. They talk over loopback UDP, which avoids both the app sandbox and root.

## Repository layout

```
ds4ipad/
├─ README.md / README.zh-CN.md / README.en.md
├─ CHANGELOG.md · LICENSE · .gitignore
├─ docs/
│  ├─ protocol.md          wire format and control channel (canonical)
│  └─ troubleshooting.md   failure modes and fixes
├─ android/
│  ├─ build.ps1            one-shot APK build (aapt + javac + d8 + apksigner)
│  ├─ ds4ipad.jks          signing keystore (android/android, alias ds4ipad)
│  ├─ app/
│  │  ├─ AndroidManifest.xml
│  │  └─ src/com/jamlee/ds4ipad/
│  │     ├─ Cfg.java              config model (SharedPreferences → wire text)
│  │     ├─ Ui.java               dark card widget factory
│  │     ├─ PullRefresh.java      hand-rolled pull-to-refresh, no appcompat
│  │     ├─ MainActivity.java     pad cards / port ownership / mapping / log
│  │     ├─ BridgeService.java    foreground service, keeps CPU + Wi-Fi awake
│  │     ├─ PadView.java          virtual pad rendering and multitouch
│  │     └─ VirtualPadActivity.java full-screen landscape pad, 60 Hz
│  ├─ native/
│  │  └─ ds4net.c                 hot-plug daemon: scan / grab / forward / control
│  └─ out/                        build output (gitignored)
└─ ios/
   ├─ rdmfi.m                     v5: four virtual MFi controllers
   ├─ rdmfi.plist                 Filter: RetroArch only
   └─ install_v5.sh               compile + backup + install on device
```

The archived single-pad sources (`ds4net_v1.c`, `rdmfi_v4_working.m`) were removed from the working tree; recover them from the first commit with `git show <commit>:android/native/legacy/ds4net_v1.c`.

## Install

### 1. Android app

```powershell
cd android
powershell -ExecutionPolicy Bypass -File .\build.ps1
adb install -r out\DSiPad.apk
```

Requires JDK 8, Android SDK build-tools 30.0.3 and `platforms\android-32`; adjust `$Java` / `$Sdk` in the script for your machine.

### 2. Native forwarder on the phone

```powershell
adb push ds4net /data/local/tmp/ds4net
adb shell chmod 755 /data/local/tmp/ds4net
adb shell "cd /data/local/tmp && (setsid nohup ./ds4net > ds4net.log 2>&1 </dev/null &)"
```

It cannot auto-start (no root): after a reboot, an adb disconnect or a kill, just run it again — the config is already on disk.

### 3. Injection on the iPad

```sh
sh ios/install_v5.sh
sbreload; sleep 16; uiopen -b com.libretro.dist.RetroArch
```

`install_v5.sh` backs the old dylib up as `rdmfi.dylib.v4.bak`, then compiles, signs with `ldid -S` and installs.

## Everyday usage

### Pad sources

- **Physical**: appears as soon as the pad connects; the card title is the device name. Once gone for longer than *N seconds* (default 10, configurable), the card disappears — its binding stays cached.
- **Virtual**: "＋ 开启虚拟手柄" at the bottom claims a free port; tap "打开屏幕手柄" to enter the full-screen landscape pad.

### Port ownership

Tap the `Px` badge on a card to open the P1–P4 ownership list. One port belongs to exactly one card at a time; the previous owner yields immediately (a physical pad then finds another free slot).

### When does it actually push?

There is no start/stop. Plug the pad in and it works; the only thing that decides whether anything is sent is **whether the iPad address is bound**:

| UI state | Behaviour |
|---|---|
| "扫描局域网里的 iPad" or the manual address field is visible | nothing is sent at all, not even names |
| an iPad is bound | frames are pushed normally |
| "重设" pressed | stops immediately, status dot turns amber |

The dot follows the same rule: amber = no address bound (this phone is idle), green = bound and daemon alive, grey = bound but daemon not running.

### Forget a pad

✕ on a card sends `FORGET <id>` to Android: that record, its port slot and its mapping are deleted together. Reconnecting later registers a new pad. This is irreversible and different from "close for now".

### Mapping

Each card's `⚙ 映射` opens a 12-entry table: RetroPad target ← source. The default `0..11` is one-to-one; swapping ○ and △ means `0,2,1,3,...`. Mapping lives entirely on the phone side.

### Logs

⚙ → "查看运行日志" tails the last 40 lines kept in the daemon's ring buffer (one forwarding summary every 500 frames).

## Config and protocol

- Phone config: `/data/local/tmp/ds4ipad.conf` (`IP`, `PORT`, `TIMEOUT`, `RUN`, `BOUND`, `DEVnNAME`, `DEVnID`, `DEVnPORT`, `OFFn`, `MUTEn`, `MAPn`)
- Data port: `<iPad>:9000`, one text line per frame, `DS4P ...`
- Control port: `127.0.0.1:9101`, verbs `PING` / `CONF` / `LOG` / `SAVE` / `SCAN` / `PROBE` / `FORGET <id>`

Field-by-field details in [docs/protocol.md](docs/protocol.md).

## iPad side notes

RetroArch 1.22.2's `input/drivers_joypad/mfi_joypad.m` only takes the `extendedGamepad` branch below iOS 13, so a fake controller must:

- return a real object for `extendedGamepad` and `nil` for `microGamepad` / `gamepad` (otherwise it is treated as a Siri Remote)
- expose `leftThumbstickButton` / `rightThumbstickButton` (`@available(iOS 12.1)` reads `.pressed`)
- emit Start through `controllerPausedHandler` as a 100 ms pulse; Select uses the driver's "L1 + Menu" combo branch
- be a real `NSObject` subclass, never `NSProxy` (no ivar storage → garbage pointer → crash)

Required `Documents/RetroArch/config/retroarch.cfg` lines:

```
input_joypad_driver = "mfi"
input_overlay_enable = "false"          # hide the on-screen overlay (set true to bring it back)
input_player1_analog_dpad_mode = "1"    # sticks can act as a d-pad
input_player2_analog_dpad_mode = "1"
```

After editing the cfg: `sbreload` → wait 12–15 s → `uiopen`.

Injection log: `Documents/rd_mfi.log` (v5 lines start with `[v5]`); mode file `Documents/rdmfi_mode` (`off` / `probe` / `fake`).

## FAQ

**RetroArch's built-in on-screen buttons vanished.**
`input_overlay_enable = "false"` in `retroarch.cfg` disabled the overlay (that was deliberate early on, to keep the screen clean). Set it back to `"true"`, or toggle *On-Screen Overlay* in RetroArch's menu, then `sbreload`. The overlay config in use is `~/Documents/RetroArch/overlays/gamepads/arcade/arcade.cfg`.

**The pad still drags the Android home screen.**
The daemon is not holding the grab. Check the log for `已独占 /dev/input/eventN`; if it says forwarding is stopped, press Start in the app.

**The stick only registers near full deflection.**
The pad reports a range other than ±32768. `ds4net` reads the real range via `EVIOCGABS` and normalises; verify `X/Y/RX/RY` when swapping hardware.

**Players 2–4 do nothing on the iPad.**
`rdmfi` creates a fake controller only when it first receives a packet for that port — assign the card to that port and send once.

More in [docs/troubleshooting.md](docs/troubleshooting.md).

## Development

```powershell
# APK
cd android; .\build.ps1

# Cross-compile the daemon (the .cmd wrapper is mandatory)
$ndk="$env:LOCALAPPDATA\Android\Sdk\ndk\21.4.7075529\toolchains\llvm\prebuilt\windows-x86_64\bin\aarch64-linux-android26-clang.cmd"
& $ndk -O2 -o ds4net android\native\ds4net.c
```

```sh
# iPad side, on device (Chimera ships clang / ldid / iPhoneOS.sdk)
cd ios && sh install_v5.sh
```

Rollback: restore the on-device `rdmfi.dylib.v4.bak` and `sbreload`; for the phone daemon and the single-pad source, use `git log` to find the first commit and `git show <commit>:android/native/legacy/ds4net_v1.c` to bring it back, then rebuild; reinstall an older APK for the app.

## License

MIT — see [LICENSE](LICENSE).
