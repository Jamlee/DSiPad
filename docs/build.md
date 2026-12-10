# Build

Gradle builds Android. Python only drives the gate.

## Setup

Install JDK 17+ and Android SDK `platforms;android-36`. The Python side lives in a `uv` venv built
from `test/requirements.txt`; the hooks and the gate find it themselves.

```powershell
uv venv .venv --python 3.14
uv pip install -r test/requirements.txt
```

Gradle needs JDK 17+, but the code still targets Java 8, so no JDK 8 is required.

Paths go in `AGENTS.local.md` at the repo root. It is gitignored and `test/localenv.py` reads the
`ini` block: one `key = value` per line, dotted keys nest.

```ini
java_home_gradle = C:\Program Files\Java\jdk-21
sdk = C:\Users\me\AppData\Local\Android\Sdk
```

`java_home_gradle` wins over `JAVA_HOME`, which often points at an older JDK. `ANDROID_HOME` and
`ANDROID_SDK_ROOT` work too. Dependencies resolve through Gradle and `test/requirements.txt`.

## Build

```sh
python test/gate.py --level pre-commit     # static checks + unit and behaviour cases
cd android
./gradlew :app:assembleDebug               # the APK alone
```

The three levels, their times and what each adds are in `AGENTS.md`. Passing `pre-commit` proves the
JDK, the SDK and the dependency graph are fine.

The keystore is not in the repo. Without `DSIPAD_KEYSTORE`, `DSIPAD_STORE_PASSWORD`,
`DSIPAD_KEY_ALIAS` and `DSIPAD_KEY_PASSWORD` in the environment, both build types fall back to the
debug key: enough to install and run the cases, not enough to ship. A build signed with the debug key
cannot upgrade an install made with the release key, so uninstall first when switching.
CI runs `pre-commit` on Ubuntu and builds the APK on a tag
(`.github/workflows/test.yml`); the device suites need hardware.

### iOS

All three iPad binaries are built on a Mac. Nothing compiles on the iPad — no `clang` on the device,
no SDK there, and a build that only exists on a jailbroken iPad cannot be reproduced.

```sh
python scripts/build_ios.py            # DsiPad, rdmfi.dylib, dsipadd -> dist/ipad/
python scripts/build_ios.py app        # one product only: app / tweak / daemon
```

The app target is built with `xcodebuild` (`iphoneos`, Release, signing off); the tweak and daemon
are built with `xcrun --sdk iphoneos clang`. The project has signing switched off, so the app
target produces an unsigned `DsiPad`; `ldid` signs it at the final path on the device. The three
products go in `dist/ipad/` as `DsiPad`, `rdmfi.dylib` and `dsipadd`, and `python scripts/build_deb.py`
packages them together with the art and the daemon plist. `python scripts/ipad.py tweak install` ships
`dist/ipad/rdmfi.dylib` alone to a device that is already installed.

`ios/DsiPad.xcodeproj` also builds the UI cases, which run on a Mac's simulator (`test/ipad_ui.py`).

## Install on the devices

One command for both real devices, from the archive of the current version:

```sh
python scripts/install.py            # phone + iPad, version from test/contract.json
python scripts/install.py phone      # the phone only, --force to reinstall the same bytes
python scripts/install.py ipad       # the iPad only
```

It reads `dist/v<version>/DSiPad.apk` and `dist/v<version>/dsipad_<version>_iphoneos-arm.deb`. Nothing
in it reads a screenshot or taps the phone's installer by eye: the phone goes through
`test/device_ui.py`, which is the only path ColorOS allows (sha256 against the installed package, an
adb upgrade when the package is present, the ROM's file manager — scripted — for a first install), and
the iPad takes `dpkg -i` over SSH with the maintainer script signing the three binaries.

Exit codes: 0 installed or already current, 2 environment absent (no phone on adb, no SSH to the iPad,
no archive), 1 anything else. `test/install_apks.py` stays what it is — the debug APKs the UI suite
needs, not a release.

## Test

Two entry points, because the two kinds of device need opposite things from the installer:

| Device | Entry | Install |
|---|---|---|
| real phone | `python test/device_ui.py` | this script: only when the sha256 changed, through the ROM's own installer when the package is missing |
| emulator | `gradlew :app:connectedDebugAndroidTest` | AGP, freely; nothing blocks it there |

```sh
python test/device_ui.py                            # phone: build, install what changed, run
python test/device_ui.py --filter=MainScreenTest    # phone, one class
python -m pytest test/test_device.py                # iPad daemon, iPad reply, phone PING
```

The phone script drives `adb shell am instrument` instead of Gradle's `connectedDebugAndroidTest`:
AGP reinstalls both APKs on every run even when the bytes are identical, and each is a fresh installer
session to sit through. The emulator keeps the plain Gradle task — no install guard to get past. Do
not point the phone script at an emulator; it exits 2 and says so.

Both device suites need the device keys in `AGENTS.local.md`. `test/gate.py` asks for them before
the first case — a missing device, a dark screen or a blocked install fails the step instead of
recording a skip.

### The phone UI suite runs on one model

Verified on OPPO R17 Pro `PBDM00`, ColorOS V7.1 (Android 10), nowhere else: `test/device_ui.py` and
`test/install_apks.py` exit 2 on any other model or ColorOS build. The limit is the installer, not the
cases — ColorOS allows an install only through the phone's own file manager, driven by this ROM's
labels, component names and button geometry.

Panel on (the script sends `KEYCODE_WAKEUP` and gives up when it stays dark), keyguard off, APKs
installable. `test/install_apks.py` (also `gradlew installApks`) walks these screens:

| Step | Literal UI text | How it is handled |
|---|---|---|
| file manager tab | `安装包` | tapped by node text |
| confirm page | `安装`, drawn with no accessibility label | tapped at 88 % of the screen height, the only handle it has |
| completion page | `安装完成`, `完成` | the package is the ground truth; `HOME` leaves the page either way |

- The test APK declares a launcher activity (`TestLauncher`, in `appTest/AndroidManifest.xml`), so the
  "发现此应用无桌面图标 / 无视风险安装" page does not appear; the app APK has a real launcher.
- A package that is not installed yet skips adb entirely and goes to the file manager, because the
  owner-identity prompt (`需要您验证身份后安装`) wants the lock-screen password. An installed package is
  upgraded over adb, which the ROM does allow.
- An APK whose sha256 equals the installed `base.apk` is not reinstalled; `--force-install` overrides.
  Nothing removes the APKs after a run, so the next run is at worst an upgrade over adb.

On any other physical phone only the install layer is missing; the cases still run by hand:

```sh
gradlew assembleDebug assembleDebugAndroidTest   # install both APKs from that phone's file manager
adb shell am instrument -w \
  -e class com.jamlee.ds4ipad.ui.MainScreenTest \
  com.jamlee.ds4ipad.test/androidx.test.runner.AndroidJUnitRunner
```

## Report

`gate.py` stamps a run id, merges this run's writers under `out/test-results` into `merged.json`,
validates every row, and prints the verdict per layer. A pytest started by hand writes
`pytest-manual.jsonl`, which the merge names and leaves out. `python test/testresults.py` prints the
rows already on disk without running anything.

## Problems

| Symptom | Fix |
|---|---|
| `Gradle requires JVM 17 or later` | set `java_home_gradle` in `AGENTS.local.md`, and `JAVA_HOME` for a hand-run Gradle |
| `Could not unzip ... error in opening zip file` | a mirror answered with an HTML bot-check page and HTTP 200. Delete the half-written directory under `~/.gradle/wrapper/dists/` and retry with the official URL |
| Dependencies fail to resolve | repository list is in `android/settings.gradle` (Aliyun mirror first) |
| Report is stale | rerun the gate; it wipes `out/test-results` at the start |
| Every UI case red | screen off, phone locked, or the install was blocked |

The wrapper pins Gradle 9.4.1 by official URL plus `distributionSha256Sum`. The first run downloads
about 130 MB; do not swap in a regional mirror to save time.
