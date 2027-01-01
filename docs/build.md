# Build

Gradle builds Android. Python runs the tests, cross-compiles the iPad binaries and packages the deb.

## 1 Setup

Nothing here is required from the ambient environment. Each tool is looked up in a fixed order, the
machine paths live in `.env`, and a tool that cannot be found stops the gate before the first case and
names itself with its fix.

| Tool | Needed by | Looked up in this order |
|---|---|---|
| Python 3.14 with `pytest`, `pytest_bdd`, `pytest_timeout` | the gate and every suite | `<repo>/.venv/Scripts/python.exe` (or `.venv/bin/python`), `DSIPAD_PYTHON`, `python`, `python3`, `py` — each candidate must import all three modules, so a PATH interpreter without them is skipped (`.githooks/pre-commit`) |
| `uv` | building that venv, at setup time only | `PATH` |
| JDK 17 or later | Gradle only; the sources stay Java 8 | `JAVA_HOME_GRADLE`, then `JAVA_HOME` but only when it really is 17+, then `JDK17`, `JDK21`, Android Studio's `jbr`, the usual install roots (`test/device_ui.py`) |
| Gradle 9.4.1 | the build | `android/gradlew.bat` or `android/gradlew` alone: the wrapper pins the version and its `sha256`, so a Gradle on `PATH` is never used |
| Android SDK with platform 36 | Gradle (`compileSdk 36`) and every `adb` call | `ANDROID_HOME`, then `ANDROID_SDK_ROOT`, `%LOCALAPPDATA%\Android\Sdk` (`test/device_ui.py`) |
| `clang` | the loopback suite, which compiles `ios/test/fakeipad.c` into a program for this machine | `CLANG`, then `clang`, then `C:\Program Files\LLVM\bin\clang.exe` (`test/test_fakeipad.py`) |
| an AVD | `--level pre-push` | `ANDROID_SERIAL` for one run, else `EMULATOR_SERIAL`. With neither the gate exits 2 rather than picking one, and an AVD started on this machine is refused even when named (`test/device_ui.py`) |
| a Mac | the iPad sections of `pre-push`, and `pre-release` | `MAC_HOST`, `MAC_PORT`, `MAC_USER`, plus `MAC_KEY` for OpenSSH or `MAC_PASSWORD` and `MAC_HOSTKEY` for PuTTY; `MAC_SIMULATOR` for the UI cases (`test/machost.py`) |
| the phone and the iPad | `--level device` | `PHONE_SERIAL`, `IPAD_IP`, `IPAD_HOSTKEY`; `ADB` overrides the SDK's own `adb` (`test/preflight.py`) |

The venv is built once per clone:

```powershell
uv venv .venv --python 3.14
uv pip install -r test/requirements.txt
```

Gradle needs JDK 17+ to run, but the code still targets Java 8, so you do not need a JDK 8. The
wrapper and `test/requirements.txt` are the only dependency declarations; nothing is vendored and no
lockfile is carried. The NDK (`28.2.13676358`) belongs to `android/simpad`, which no level builds.

Machine paths go in `.env` at the repo root. It is gitignored, `test/localenv.py` reads it, and
`.env.example` lists every key with an empty value — copy that file and fill it in.

```sh
JAVA_HOME_GRADLE=C:\Program Files\Java\jdk-21
ANDROID_HOME=C:\Users\me\AppData\Local\Android\Sdk
```

`JAVA_HOME_GRADLE` wins over `JAVA_HOME`, which often points at an older JDK. `ANDROID_HOME` and
`ANDROID_SDK_ROOT` do the same job when exported rather than written down. Dependencies come from
Gradle and `test/requirements.txt`.

## 2 Build Android

```sh
python test/gate.py --level pre-commit     # static checks + unit and behaviour cases
cd android
./gradlew :app:assembleDebug               # the APK alone
```

The four levels, their times and what each one adds are in `AGENTS.md`. Passing `pre-commit` proves the
JDK, the SDK and the dependency graph are fine.

The keystore is not in the repo. Without `DSIPAD_KEYSTORE`, `DSIPAD_STORE_PASSWORD`,
`DSIPAD_KEY_ALIAS` and `DSIPAD_KEY_PASSWORD` in the environment, both build types fall back to the debug
key. That is enough to install and run the cases, not enough to ship. A build signed with the debug key
cannot upgrade an install made with the release key, so uninstall first when you switch.

CI runs `pre-commit` on Ubuntu and builds the APK on every push and PR (`.github/workflows/test.yml`).
The device suites need hardware, so they never run there.

## 3 Build iOS

All three iPad binaries are built on a Mac. Nothing compiles on the iPad: there is no `clang` and no SDK
on the device, and a build that exists only on a jailbroken iPad cannot be repeated.

```sh
python scripts/build_ios.py            # DsiPad, rdmfi.dylib, dsipadd -> dist/ipad/
python scripts/build_ios.py app        # one product only: app / tweak / daemon
```

The app target goes through `xcodebuild` (`-target DsiPad`, `iphoneos`, Release, signing off). The
`-target` route builds against the iPhoneOS SDK bundled with Xcode; the scheme route would also
require the downloadable iOS platform, which only `test/ipad_ui.py` needs. The tweak and the daemon
go through `xcrun --sdk iphoneos clang`. The project has signing switched off, so the app target
produces an unsigned `DsiPad`, and `ldid` signs it at the final path on the device.

The three products land in `dist/ipad/` as `DsiPad`, `rdmfi.dylib` and `dsipadd`.
`python scripts/build_deb.py` packages them with the art and the daemon plist.
`python scripts/ipad.py tweak install` ships `dist/ipad/rdmfi.dylib` alone to a device that is already
installed.

`ios/DsiPad.xcodeproj` also builds the UI cases, which run on a Mac's simulator through
`test/ipad_ui.py`.

## 4 Install on the devices

One command for both real devices, from the archive of the current version:

```sh
python scripts/install.py            # phone + iPad, version from test/contract.json
python scripts/install.py phone      # the phone only, --force to reinstall the same bytes
python scripts/install.py ipad       # the iPad only
```

It reads `dist/v<version>/DSiPad.apk` and `dist/v<version>/dsipad_<version>_iphoneos-arm.deb`. Nothing in
it reads a screenshot or works the phone's installer by eye. The phone goes through
`test/device_ui.py`, which installs as root: sha256 against the installed package, then one
`pm install -r -t` from `/data/local/tmp`. The iPad takes `dpkg -i` over SSH, and the maintainer script
signs the three binaries.

Exit codes: 0 installed or already current, 2 environment absent (no phone on adb, no SSH to the iPad,
no archive), 1 anything else.

## 5 Test on a device

Two entry points, because the two kinds of device want opposite things from the installer:

| Device | Entry | Install |
|---|---|---|
| real phone | `python test/device_ui.py` | this script: only when the sha256 changed, and through the ROM's own installer when the package is missing |
| emulator | `gradlew :app:connectedDebugAndroidTest` | AGP, freely; nothing blocks it there |

```sh
python test/device_ui.py                            # phone: build, install what changed, run
python test/device_ui.py --install-only             # build and install, run nothing
python test/device_ui.py --filter=MainScreenTest    # phone, one class
python -m pytest test/test_device.py                # iPad daemon, iPad reply, phone PING
```

The phone script drives `adb shell am instrument` instead of Gradle's `connectedDebugAndroidTest`: AGP
reinstalls both APKs on every run even when the bytes are identical, and each one is a fresh installer
session to sit through. The emulator keeps the plain Gradle task. Do not point the phone script at an
emulator; it exits 2 and says so.

Both device suites need the device keys in `.env`. `test/gate.py` asks for them before the first case,
so a missing device, a dark screen or an install that cannot happen fails the step instead of recording
a skip.

### 5.1 The phone UI suite is read on one model

The pixel cases assert on OPPO R17 Pro `PBDM00`, ColorOS V7.1 (Android 10). The decision cases run
anywhere. Nothing refuses a phone by model any more: the install no longer goes through the ROM's own
screens, so the labels and button geometry that limit used to describe are gone.

The panel has to be on — the script sends `KEYCODE_WAKEUP` and gives up when the screen stays dark —
and the APKs have to be installable. Install is one command as root:

- `adb install` is refused by this ROM: `Failure [-99]` on the wire, `PC install attack detected` in
  logcat. `pm install` from `/sdcard` is denied by SELinux, and the shell uid cannot write a package at
  all, so the APK is pushed to `/data/local/tmp` and installed from there by uid 0.
- The root binary is searched for, not assumed: `test/rootshell.py` tries `su`, Magisk's two paths and
  `/data/local/tmp/su`. On this handset only the last one exists, and a bare `su` answers 127.
- Nothing on the phone is tapped, and the accessibility switch is left as it was. A phone with no root
  exits 2: there is no way to install from a computer then, and the APK has to go on by hand.
- An APK whose sha256 equals the installed `base.apk` is not reinstalled; `--force-install` overrides.
  Nothing removes the APKs after a run, so the next run is at worst a fresh install of the same bytes.

## 6 Report

`gate.py` stamps a run id, merges this run's writers under `out/test-results` into `merged.json`,
validates every row, and prints the verdict per layer. A pytest started by hand writes
`pytest-manual.jsonl`, which the merge names and leaves out. `python test/testresults.py` prints the rows
already on disk without running anything.

## 7 Problems

| Symptom | Fix |
|---|---|
| `Gradle requires JVM 17 or later` | set `JAVA_HOME_GRADLE` in `.env`, and `JAVA_HOME` for a Gradle you start by hand |
| `Could not unzip ... error in opening zip file` | a mirror answered with an HTML bot-check page and HTTP 200. Delete the half-written directory under `~/.gradle/wrapper/dists/` and retry with the official URL |
| Dependencies fail to resolve | the repository list is in `android/settings.gradle`, with the Aliyun mirror first. Set `DSIPAD_NO_MIRROR=1` to drop the mirror |
| Report is stale | rerun the gate; it wipes `out/test-results` at the start |
| Every UI case red | screen off, phone locked, or the install was blocked |

The wrapper pins Gradle 9.4.1 by official URL plus `distributionSha256Sum`. The first run downloads about
130 MB; do not swap in a regional mirror to save time.
