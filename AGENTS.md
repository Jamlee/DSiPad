# AGENTS.md

Notes for anyone — human or AI — changing this repository. User-facing docs live in `README.md`.

An Android phone reads a gamepad and sends the input as small UDP packets to a jailbroken iPad.
A daemon on the iPad hands them to a tweak inside RetroArch, which presents a fake MFi controller.
Ports and wire tokens have exactly one source, `protocol.json`, generated into both sides.

## Rules

- **Do not commit on your own.** Leave changes in the working tree until asked. Tags, releases and
  uploaded assets need an explicit go-ahead.
- **No secrets or machine paths in the repo.** Addresses, passwords, host keys and drive letters go
  in `AGENTS.local.md`, which is gitignored and read by `test/localenv.py`. No templates or example
  values either.
- **Do not modify the iPad system.** Write only to the app directory, our two dylibs and our own
  daemon directory, plus one temp directory. Back up with `cp x x.bak` first. Ask before installing
  or removing system packages, touching another tweak, or restarting SpringBoard.
- **Language: English first.** Code, comments, identifiers, commits, issues, docs and test
  descriptions are English. Chinese is allowed only in `README.zh-CN.md` and
  `docs/INSTALL.zh-CN.md`, and code-block comments stay English even there. Ask before adding another
  Chinese document.
- **Commits:** one line, imperative, capitalized, no trailing period. The body explains why, not
  what. Format `scope: summary`, scope one of `android` `ios` `proto` `test` `ci` `docs` `build`.
  Example: `android: read pad nodes without root`.
- **Scripts are Python.** No new `.ps1`, `.cmd` or `.bat`, and remove existing ones. The only
  exception is Gradle's own `android/gradlew` and `gradlew.bat`.
- **Inline code in prose.** Every command, flag, tool name used as a command, path and file name is
  written as inline code: `javac`, `aapt2`, `d8`, `apksigner`, `adb install -r`, `dpkg -i`,
  `./gradlew :app:assembleDebug`, `AGENTS.local.md`. Product names stay plain (RetroArch, Gradle,
  iOS).
  Multi-line commands go in a fenced block with the language set.
- **Protocol changes:** edit `protocol.json`, run `python test/gen_proto.py`, then change both
  sides. Ids must mean the same thing on both.
- `docs/protocol.md` describes current behaviour only, never plans.

## Commands

Toolchain setup is in `docs/build.md`. Machine paths go in `AGENTS.local.md`.

```powershell
# static checks + JVM unit cases, no device
python test\gate.py --level pre-commit

# + APK build -> android\out\DSiPad.apk
python test\gate.py --level pre-push

# + artefacts, device suites, archive, report
python test\gate.py --level pre-release

# and open the report (Allure serves it; file:// renders blank)
python test\gate.py --level pre-commit --open

# one suite alone; the gate builds the report from the same directory
python -m pytest test\test_contract.py --alluredir android\out\allure-results
python -m pytest test\test_device.py   --alluredir android\out\allure-results

# after editing protocol.json
python test\gen_proto.py
```

| Level | Runs | Time |
|---|---|---|
| `pre-commit` | static checks, compile, unit and behaviour cases | ~15 s |
| `pre-push` | + APK build and artefact checks | ~25 s |
| `pre-release` | + device suites, archive, report | ~60 s |

`fast`, `push` and `release` are the old names and still work.

## Tests

Taken from *Software Engineering at Google*, chapters 11–14. Nothing here is our own invention.

| Layer | Covers | Where |
|---|---|---|
| Unit | one function or class, plus static checks (ports, versions, image sizes) | `android/test/*Test.java`, `test/test_contract.py` |
| Integration | capture → encode → dispatch → HUD state machine, fake clock and transport | `android/test/BehaviorTest.java` |
| End-to-end | real phone, real iPad, real RetroArch | `test/test_device.py`, `test/device_ui.py` |
| End-to-end (lab) | emulator booted over its API, real APK, no ColorOS in the way | `test/test_emulator.py`, `android/app/appTest` |
| Manual | HUD placement, numbers, colours, dragging | release checklist |

What the cases follow:

- Public entry points only. Never private members or call order (ch. 12).
- Assert state, not interactions: the bytes sent and the HUD state, not "called twice" (ch. 12).
- Real > fake > stub > interaction check. Transport and clock get fakes, never mocks (ch. 13).
  A fake follows the real wire format and has its own cases.
- No loops, no conditionals inside a case. Eight directions is eight cases. DAMP over DRY (ch. 11, 12).
- The name is the claim; the failure message shows expected and actual (ch. 12).
- Every case carries a description (`@Doc` in Java, `@allure.description` in Python): premise,
  expectation, consequence.
- Each case is self-contained: no ordering, no shared state (ch. 11).
- Refactoring does not change tests. A bug fix adds a regression case naming the symptom (ch. 12).
- End-to-end cases go take → seed → act → verify, and each names the risk it guards (ch. 14).
- Two controllers at once are separated by `deviceId`, never merged.
- No coverage threshold (ch. 11). No cases written to hit a ratio.
- A missing device is a SKIP with the reason. Manual checks are manual. Neither is a pass.

Book: <https://qiangmzsx.github.io/Software-Engineering-at-Google/>

## Emulator lab

The AVDs on the lab machine are a device the suite can borrow instead of waiting for hardware.
`test/emutray.py` is the client for the service that owns them (`list`, `status`, `start`, `stop`,
`ensure`); `test_emulator.py` boots one, installs the built APK, and checks the first screen. The
address lives in `AGENTS.local.md` as `emulator.url`; with no address the lab counts as absent and
those cases skip.

- The UI cases are the instrumentation suite, run on that device with
  `:app:connectedDebugAndroidTest`. Gradle installs both APKs itself, so the ColorOS install
  workaround is not involved.
- A fresh AVD is en-US and the UI cases assert Chinese text: `persist.sys.locale` must be `zh-CN`,
  or eighteen cases go red for a reason that has nothing to do with the code.
- `device_ui.py` stays phone-only. Its tap targets are one ROM's screens, and an emulator is not
  that ROM. The suite says so and exits 2.
- A full run on the lab AVDs lands at 20–21 of 23, and the misses cluster: the accessibility
  prompt covers the first screen after a reinstall, the immersive insets do not read like the
  phone's, and the pull gesture does not arm reliably. `test/emulator_matrix.py` runs the suite
  across the AVDs and writes `android/out/emulator-matrix.json`. Treat the lab as a smoke and
  version sweep, not as the release verdict — that stays with the phone.

## Report

Two adapters write into `android/out/allure-results` (`allure-junit5`, `allure-pytest`), and the
Allure CLI generates `android/out/allure-report`. We do not draw HTML or reskin it.

Four views, `auto` means nothing to maintain:

| View | Source |
|---|---|
| Suites | test class or file, auto |
| Behaviors | `@Epic` / `@Feature` labels, must be explicit |
| Categories | `test/allure/categories.json`, copied in by `gate.py` |
| Packages, Timeline | auto |

Business labels — change them here when features change, do not invent a fifth naming scheme:

| Epic | Feature |
|---|---|
| Input | stick, key bitmap, key dedupe |
| Protocol | iPad packets |
| Behaviour | combos, stick, dual delivery, theme sync, keepalive |
| Delivery | cross-side consistency, APK |
| Device | device reply, UI cases |

Categories are ordered, first match wins: cross-side drift, environment absent, device absent
(skipped, not a pass), behaviour mismatch as fallback.

`gate.py` writes `environment.properties`, which fills the Environment panel. A skip is always
recorded as skipped, never as passed.

CI is `.github/workflows/test.yml`: Ubuntu, `--level pre-commit`, report to gh-pages. Device suites
never run there.

The device UI suite runs on one phone: OPPO R17 Pro, `PBDM00`, ColorOS V7.1 (Android 10). Its
installer taps that ROM's own screens, so any other model or ColorOS build exits 2 with a message
instead of guessing. Do not "generalise" the tap targets to make another phone work without that
phone in hand.

## Code style

- Java 8. No third-party dependencies except JUnit 5 for tests. Nothing Gradle-only such as
  `BuildConfig`; the code must compile with plain `javac` against `android.jar`.
- One class, one job in `core/`. Pure functions, no `android.*` imports — that is what lets unit
  tests run on the desktop.
- The UI may touch widgets but never decides protocol details; it calls `core/`.
- Generated files (`core/Proto.java`, `ios/proto.h`, `ios/devices.h`, `t_*.jpg`, `bg_*.jpg`,
  reports) are never
  hand-edited and never committed. Change the source and regenerate.
- Naming: `PascalCase` classes, `camelCase` methods, `SCREAMING_SNAKE` constants. Wire tokens live
  only in `protocol.json`.
- Comments explain why — what broke, what was tried — not what the line does. No dead code, no
  commented-out blocks.

## Map

```
protocol.json          ports and wire tokens, generated into both sides
devices.json           device identifier -> market name (iPad/iPhone/iPod), generated into ios/devices.h
android/build.gradle   Gradle project: app, androidTest, JVM unit tests
android/app/src/**/core/   pure logic: stick, protocol, key dedupe
android/app/src/**/        UI: PadBus, pages, themes, accessibility service
android/test/              unit and integration cases
ios/DsiPad/                UI app (UIKit, port 9000, theme images)
ios/rdmfi.m                RetroArch tweak
ios/proto.h                generated, do not hand-edit
ios/devices.h              generated, do not hand-edit
assets/themes/             theme sources: <key>.android.jpg, <key>.ios.jpg
test/                      gate.py, test_contract.py, test_device.py, test_apk.py, device_ui.py,
                           install_apks.py, localenv.py, emutray.py, test_emulator.py
dist/v<version>/           release archive
```

Themes: edit `assets/themes/` and run `python scripts/make_themes.py`. Never edit the generated images.

## Product behaviour

- Sticks are 8-way. No easing, no analog output.
- Combos bind L1 plus the four face buttons. Holding R1 changes direction, left by default. L2 is unused.
- HUD latency colours: under 10 ms green, up to 16 ms yellow, above 16 ms red.
- Themes sync both ways; switching one changes the font colours too.
- Android UI uses plain text buttons, no borders, no fills.
- There is no start or stop. Muting a slot is labelled `P空` ("slot unused", the literal UI text). Before an address is bound, not one
  packet may leave the phone.
