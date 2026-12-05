# Build

Gradle builds Android. Python only drives the gate.

## Setup

Install `pytest`, `allure-pytest`, JDK 17+ and Android SDK `platforms;android-36`. Gradle needs
JDK 17+, but the code still targets Java 8, so no JDK 8 is required.

Paths go in `AGENTS.local.md` at the repo root. It is gitignored and `test/localenv.py` reads the
`ini` block: one `key = value` per line, dotted keys nest.

```ini
java_home_gradle = C:\Program Files\Java\jdk-21
sdk = C:\Users\me\AppData\Local\Android\Sdk
```

`java_home_gradle` wins over `JAVA_HOME`, which often points at an older JDK. `ANDROID_HOME` and
`ANDROID_SDK_ROOT` work too. Dependencies resolve through Gradle; `gate.py` downloads the Allure CLI
into `android/out/lib/`.

## Build

```sh
python test/gate.py --level pre-commit    # static checks + 71 unit cases, ~15s
python test/gate.py --level pre-push      # + APK in android/out/DSiPad.apk
python test/gate.py --level pre-release   # + artefacts, device, archive
```

Passing `pre-commit` proves the JDK, the SDK and the dependency graph are fine. The same two steps
by hand:

```sh
cd android
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

Debug builds are signed with `android/ds4ipad.jks`, so a new build upgrades the installed app
instead of adding a second package. CI runs `pre-commit` on Ubuntu
(`.github/workflows/test.yml`); the device suites need hardware. The iOS side has no toolchain here:
`ios/` compiles on the device, see `ios/DsiPad/README.md` and `ios/dsipadd/README.md`.

## Test

Two entry points, because the two kinds of device need opposite things from the installer:

| Device | Entry | Install |
|---|---|---|
| real phone | `python test\device_ui.py` | this script: only when the sha256 changed, through the ROM's own installer when the package is missing |
| emulator | `gradlew :app:connectedDebugAndroidTest` | AGP, freely; nothing blocks it there |

```sh
python test\device_ui.py                            # phone: build, install what changed, run
python test\device_ui.py --filter=MainScreenTest    # phone, one class
python -m pytest test/test_device.py                # iPad daemon, iPad reply, phone PING
```

The phone script starts the cases with `adb shell am instrument` instead of Gradle's
`connectedDebugAndroidTest`: AGP uninstalls and reinstalls both APKs before every run even when
the bytes are identical, and each of those is a fresh installer session to sit through. Started
directly, the package manager is untouched on a run that changed nothing (17 cases, about a
minute).

The emulator takes the plain Gradle task on purpose: there is no install guard to get past, and
AGP's own install keeps the run self-contained. Do not point the phone script at an emulator —
it exits 2 and says so.

Both device suites need the device keys in `AGENTS.local.md`. A missing device, a dark screen or a
blocked install reports SKIP with the reason. A skip is never a pass.

### The phone UI suite runs on one model

The device UI suite is verified on **OPPO R17 Pro, model `PBDM00`, ColorOS V7.1 (Android 10)** and
nowhere else. `test/device_ui.py` and `test/install_apks.py` both refuse any other model or
ColorOS build and exit 2 (absent environment) instead of hanging on screens they do not know.

The limit is the install automation, not the cases. The only path ColorOS allows is the phone's own
file manager, and that path is driven by this ROM's screens: its literal labels, its component names
(`com.coloros.filemanager`, `com.coloros.safecenter`, `com.android.packageinstaller`) and its button
geometry. None of that is guaranteed on another device or another ColorOS build, so the suite makes
no claim about any phone but this one.

On any other physical phone only the install layer is missing, the UI cases are still usable by
hand: `gradlew assembleDebug assembleDebugAndroidTest`, install both APKs from that phone's own
file manager, then run the instrumentation directly, because AGP's connected task would try to
install again:

```sh
adb shell am instrument -w \
  -e class com.jamlee.ds4ipad.ui.MainScreenTest \
  com.jamlee.ds4ipad.test/androidx.test.runner.AndroidJUnitRunner
```

Three things must hold before the UI cases run: the panel must be on (the script sends
`KEYCODE_WAKEUP` and gives up when it stays dark), the keyguard must be off, and the APKs must be
installable. ColorOS blocks the last one on every computer-initiated install, so
`test/install_apks.py` (also `gradlew installApks`) goes through the phone's own file manager:

| Step | Literal UI text | How it is handled |
|---|---|---|
| file manager tab | `安装包` | tapped by node text |
| confirm page | `安装`, drawn with no accessibility label | tapped at 88 % of the screen height, the only handle it has |
| completion page | `安装完成`, `完成` | the package is the ground truth; `HOME` leaves the page either way |

The test APK declares a launcher activity (`TestLauncher`, in `appTest/AndroidManifest.xml`), so the
"发现此应用无桌面图标 / 无视风险安装" page does not appear for it. The app APK has a real launcher
already. Both used to be a second tap-through on every first install.

The owner-identity prompt (`需要您验证身份后安装`) only appears on the adb path and wants the
lock-screen password, so a package that is not installed yet skips adb entirely and goes straight
to the file manager. An installed package is upgraded over adb, which the ROM does allow.

An APK whose sha256 equals the installed `base.apk` is not reinstalled at all, so a repeated run
leaves the phone untouched; `--force-install` overrides that. Nothing removes the APKs after a
run, so the next run is at worst an upgrade over adb, the one path the ROM allows.

## Report

```sh
python test/gate.py --level pre-commit --open
```

`gate.py` turns `android/out/allure-results` into `android/out/allure-report/`. Four views: Suites
and Packages are automatic, Behaviors comes from `@Epic`/`@Feature`, Categories from
`test/allure/categories.json`. On a green run Categories is empty.

## Problems

| Symptom | Fix |
|---|---|
| `Gradle requires JVM 17 or later` | set `java_home_gradle` in `AGENTS.local.md`, and `JAVA_HOME` for a hand-run Gradle |
| `Could not unzip ... error in opening zip file` | a mirror answered with an HTML bot-check page and HTTP 200. Delete the half-written directory under `~/.gradle/wrapper/dists/` and retry with the official URL |
| Dependencies fail to resolve | repository list is in `android/settings.gradle` (Aliyun mirror first) |
| Report is blank | `file://` does not work, use `--open` |
| Every UI case red | screen off, phone locked, or the install was blocked |

The wrapper pins Gradle 9.4.1 by official URL plus `distributionSha256Sum`. The first run downloads
about 130 MB; do not swap in a regional mirror to save time.
