# AGENTS.md

An Android phone reads a gamepad and sends the input as small UDP packets to a jailbroken iPad.
A daemon on the iPad hands them to a tweak inside RetroArch, which presents a fake MFi controller.
Ports and wire tokens have one source, `protocol.json`, generated into both sides.

Pointers: `README.md` (users), `docs/build.md` (toolchain), `AGENTS.local.md` (machine paths, gitignored).

## Rules

- **Do not commit or push on your own.** Leave changes in the working tree until asked. `git commit`,
  `git push`, tags, releases and uploaded assets each need an explicit go-ahead from the owner.
- **No secrets or machine paths in the repo.** Addresses, passwords, host keys and drive letters go in
  `AGENTS.local.md`, read by `test/localenv.py`; no templates or example values. A machine that signs
  sets `DSIPAD_KEYSTORE`, `DSIPAD_STORE_PASSWORD`, `DSIPAD_KEY_ALIAS`, `DSIPAD_KEY_PASSWORD`; without
  them the build uses the debug key.
- **Do not modify the iPad system.** Write only to the app directory, our two dylibs, our daemon
  directory and one temp directory. Back up with `cp x x.bak`. Ask before installing or removing
  packages, touching another tweak, or restarting SpringBoard.
- **English first.** Docs, commits, class and method names, comments, issues: English.
- **Chinese where it is read by a person.** Only `README.zh-CN.md`, `docs/INSTALL.zh-CN.md` and
  `TEST-PLAN.zh-CN.md`, with English code-block comments. Test function names and the `@Doc` /
  `@pytest.mark.description` line are Chinese on purpose: they name what the user sees and land in the
  report. Older Chinese comments move to English when the line is touched; do not add new ones.
- **Commits:** one line, imperative, capitalized, no trailing period, `scope: summary`, scope one of
  `android` `ios` `proto` `test` `ci` `docs` `build`. The body says why.
- **Scripts are Python.** No new `.ps1`, `.cmd`, `.bat`; delete existing ones. Only `android/gradlew`
  and `gradlew.bat` stay.
- **Inline code in prose:** commands, flags, paths, file names. Product names stay plain.
- **Protocol changes:** edit `protocol.json`, run `python test\gen_proto.py`, change both sides.
- **Never hand-edit generated files:** `core/Proto.java`, `ios/proto.h`, `ios/devices.h`, the theme art
  (`android/app/res/drawable-nodpi/t_*.jpg`, `ios/DsiPad/assets/bg_*.jpg`). Themes: edit
  `assets/themes/`, run `python scripts\make_themes.py`, commit source and art together.

## Commands

Python runs in a venv in the tree, built by `uv`:

```powershell
uv venv .venv --python 3.14
uv pip install -r test/requirements.txt
```

```powershell
python test\gate.py --level pre-commit     # static checks, compile, JVM cases, no device
python test\gate.py --level pre-push       # + APK/androidTest builds, AVD, iPad UI on the simulator; no phone, no Mac means the iPad sections are skipped
python test\gate.py --level pre-release    # + product checks and archive to dist/; no real device
python test\gate.py --level device         # the phone and the iPad only, run when the owner asks
python scripts\build_ios.py                 # cross-compile the three iPad binaries on the Mac
python scripts\install.py                  # the release onto both real devices
```

`scripts\install.py` is the only way a release reaches a device: the APK through `test/device_ui.py`,
the deb through `dpkg -i` over SSH. Never walk a phone's installer by looking at screenshots — if the
script cannot do it, the script is what gets fixed.

| Level | Time |
|---|---|
| `pre-commit` | ~40–60 s |
| `pre-push` | ~6 min |
| `pre-release` | ~5 min |
| `device` | ~25 min |

`fast`, `push`, `release` are the old names and still work; `real` is `device`. One gate at a time:
`gate.py` takes `out\gate.lock` and exits 3 naming the pid in `out\gate.pid`.

- The hooks try `$root/.venv`, then `DSIPAD_PYTHON`, then `python`, `python3`, `py` — the first that
  can `import pytest, pytest_bdd`. `git config core.hooksPath .githooks` once per clone.
- The gate stamps `DSIPAD_RUN`; each suite writes `pytest-<run>.jsonl`. A pytest started by hand
  writes `pytest-manual.jsonl`, which `merge()` skips and names on the console.
- `require_env()` runs before the first case and exits 2 with no results: `pre-commit` wants python,
  Gradle/JDK, SDK and clang (the loopback suite compiles `fakeipad` for Windows); `pre-push` adds the
  AVD named by `ANDROID_SERIAL` and never a physical phone; `pre-release` adds the Mac with Xcode and
  the four `DSIPAD_*` signing variables (`--skip-archive` drops the signing demand); `device` wants the
  phone and the iPad and compiles nothing. No Mac is the one exemption: `pre-push` names the two iPad
  sections as skipped and runs the rest.
- **One artefact.** `out/DSiPad.apk` is the package this level is about: `pre-release` stages
  `app-release.apk` there and judges and archives that file, every other level stages
  `app-debug.apk`. Nothing is copied into `dist/` by hand.
- **The .deb is judged too.** `test_deb.py` opens `dist/v<version>/dsipad_<version>_iphoneos-arm.deb`
  and asserts the three binaries, every theme image, the install scripts and the control version. A
  version bumped without a Mac building the package is red at `pre-release` — deliberately, because
  nothing else notices a `.deb` that ships the binaries alone and leaves the old art on the device.

## Tests

Sizes follow *Software Engineering at Google* ch. 11–14. `layer` says what a case needs to run.

| layer | Size | Where |
|---|---|---|
| `unit` | small | JVM: one key to the bytes, one tick, booking, 8-way stick |
| `contract` | small | `test_contract.py`, `test_hook.py`, `test_junit_xml.py` |
| `loopback` | medium | `test_fakeipad.py`: the daemon's receive path against a fake socket |
| `bdd-single` | small | one device, one side: `*_local.feature` |
| `bdd-module` | medium | JVM cases with `@Epic` a `BDD · ` layer, `Transport` fake |
| `bdd-cross` | medium | two devices, real packets: `*_cross.feature` |
| `device-emulator` | medium | `test_uipad.py`: the simpad `uinput` pad the kernel sees |
| `device-real` | large | the attached phone and iPad answer |
| `build` | medium | `test_apk.py`: package, version, key; `test_deb.py`: what the .deb carries |
| `ui` | large | 35 instrumented cases: texts and layout |
| `ui-ipad` | medium | `ios/DsiPadUITests` on the simulator via `test/ipad_ui.py` |
| `release-smoke` | large | `test/release_smoke.py`: the artefact installed on an AVD, read off its screen |

- **No SKIP.** A missing dependency is exit 2 before the first case or a red step; `pytest.skip` is
  written as a failure. `--skip-build` / `--skip-ipad-ui` / `--skip-archive` drop a section and say so
  on the console.
- **Floors are recorded, not typed.** `test/floors.json` holds one count per level and layer; a level
  writes its own entry with `--update-floors` on a green run, and every later run of that level is
  red below the recorded number. Deleting a case means updating the file in the same commit.
  `test_contract.py` checks the file parses and names real levels and layers.
- **A case that hangs fails under its own name.** `pytest-timeout` gets `--timeout` per case
  (`CASE_TIMEOUT` 90 s, device suites the same); the suite timeout is only a backstop for pytest
  itself never starting.
- **The real devices are their own level.** `--level device` is the only run that touches the phone or
  the iPad; `pre-release` never asks for them and names the four layers it cannot cover. Run it when
  the devices are free, not as part of cutting an artefact. `out/test-results/run.json` records
  `layers_not_run` on every other level, and the release note says what was never exercised.
- **The artefact gets a run, on an AVD.** Every probe reads `files/page.json` through `run-as`, so only
  a debuggable package can be inspected: `release-smoke` installs the release APK and reads the screen
  instead. It runs at `pre-release` right after the bench suite, on the AVD that level already asks
  for — an AVD is disposable, so it replaces whatever it had without asking. On a real phone the app's
  data is not disposable, and there `--replace` is what says it may go: uninstalling clears the
  accessibility switch, the bound address and every saved map.
- **A broken environment fails fast.** `offline`, `unauthorized`, a service that is down or a binary
  that is missing is a red step or exit 2 within seconds. Do not wait it out, retry it, reload it or
  relax the case to get past it — fix the machine. A retry that turns red into green is the one change
  that never ships.
- Every case carries `@Doc` / `@pytest.mark.description`: premise, expectation, consequence. Public
  entry points only, assert state. The name is the claim; the failure shows expected and actual.
- `core/Transport` is the only seam. Anything that decides to send is a pure class taking a
  `Transport` and a timestamp, so it is a JVM case; `PadBus` supplies UDP and the clock. Fakes, never
  mocks, and a fake follows the real wire format.
- No loops or conditionals inside a case. Eight directions is eight cases. Two pads are separated by
  `deviceId`. No coverage threshold.
- `test/golden/pad_frame.txt` is the one place the wire bytes are frozen, read by both ends. The iPad
  suite prints `ok N/M` per area and `test_ipad_small.py` holds `EXPECTED` per area, so deleting a
  check fails instead of shrinking both numbers.
- Move a case by moving its annotation: `test/conftest.py` maps a module to a layer,
  `test/bdd/conftest.py` sets `bdd-single` or `bdd-cross`, `JvmResults` derives it from `@Epic`.

**Probes.** `Documents/state.json` on the iPad; `files/state.json`, `vpad.json`, `acc.json` and
`page.json` on the phone; `Documents/tap.json` into `tap.out.json` for the self-tap. Field names are a
contract: change them with `test/bdd/domain.py`, and `test_contract.py` pins both files. The full field
list is `TEST-PLAN.zh-CN.md` §1.3.

**BDD.** Every interactive feature gets a scenario in `test/bdd/features/`. Steps speak in verbs
(`pad.pick`, `phone.applied`) defined in `test/bdd/domain.py`; log wording lives there as constants,
never grepped in a step. Definitions live in `test/bdd/conftest.py` (fixtures, hooks, the vocabulary
both halves share) and in `test/bdd/steps/`, one module per page or machine — `mapping.py` for the two
drawn pages, `bench.py` for the pad bench. They register through the same decorators, so a step in
`steps/` counts exactly like one inline. `test_contract.py` checks every step line has a definition,
that no definition is registered twice across all of those files, and that no top-level function is
dead.

**iPad UI.** The case list lives twice on purpose — the method in `DsiPadUITests.m` and a row in
`ipad_ui.py` — so a disappearing case fails instead of shortening the run. A tap goes through the
self-tap hook, not a pointer: the test drops `Documents/tap.json` (`{"id":"..."}`) and the app answers
in `tap.out.json` with `found`, `landed`, `sent`. Identifiers: `themeBtn`, `gear`, `tile:<themeKey>`.
The iPad's pure decisions sit in `ios/DsiPad/dslogic.h`, compiled by the app and by
`ios/test/LogicTest.m` over `test/test_ipad_small.py`.

```sh
xcodebuild test -project ios/DsiPad.xcodeproj -scheme DsiPad \
  -destination 'platform=iOS Simulator,name=iPad (8th generation)'
```

## Devices

- Phone: *Stay awake while charging* on, *Accessibility → DSiPad* on. No `adb` command sets that
  switch on ColorOS, and every install or `am force-stop` clears it. `am kill` is refused on this
  phone; use `am force-stop` and check `pidof`.
- iPad: unlocked, *Auto-Lock → Never*. A locked iPad suspends the app and every theme case fails.
- `lang` is `auto` or `zh` in `shared_prefs/ds4ipad.xml`; `en` fails the cases that assert the app's
  own Chinese wording.
- **The AVD is the lab's, named, never guessed.** `ANDROID_SERIAL` names the machine the AVD sections
  drive; unset means exit 2, not whatever `adb devices` lists first. An emulator started on this
  machine (`emulator-…`) is refused even when named, with no override: it shares a userdata image with
  the lab's `Android10` and paints a different status bar, so its green is a verdict about neither the
  lab nor the phone. `AGENTS.local.md` names the machine.
- **An AVD stays off the LAN**: it carries the saved iPad address, so `test\uipad.py prep` turns Wi-Fi,
  data and airplane mode off. A scenario needing the network carries `pytest.mark.real`.
- A fresh AVD needs `persist.sys.locale` `zh-CN`. A red pixel case on an AVD is not a product defect;
  mapping, combo and packet cases assert on `page.json` / `vpad.json` and are trustworthy.
- The device UI suite runs on one phone: OPPO R17 Pro, `PBDM00`, ColorOS V7.1 (Android 10). Its
  installer taps that ROM's screens, so another model exits 2 instead of guessing.
- `test\preflight.py` reads the phone on `adb` and the iPad's heartbeat; `require_env()` runs it for
  `pre-release`. *Auto-Lock* is the one setting no probe can read.
- `android/simpad/` drives four real `/dev/uinput` pads; `python test\uipad.py prep` once per boot,
  then `run "attach 1 ds4; down 1 cross"` and read `files/simpad.json`. Key codes come from
  `test/golden/keylayout/` via `scripts/gen_pad_codes.py`, never typed from memory. Neither `simpad`
  nor `test_uipad.py` is in the gate.

## Release

SemVer 2.0.0 (`0.2.0-beta.1`, not `0.2.0beta1`). `test/contract.json` holds the only version; the
manifest and `build.gradle` are checked against it, and every artefact takes its own `versionCode`.

| Stage | Who runs it | To move on |
|---|---|---|
| alpha | my machine only | `--level pre-commit`; starts, does not crash |
| beta | handed to other people | `--level pre-push`; feature-complete, known issues listed |
| rc | code frozen | `--level pre-release`; then `--level device` when the owner asks for the real devices; blockers only |
| release | the rc artefact | promote it, do not rebuild |

alpha and beta go up as GitHub Pre-releases, so `releases/latest` keeps pointing at the last stable.

One bump touches, in the same commit: `test/contract.json`, `android/app/AndroidManifest.xml`,
`android/app/build.gradle`, `CHANGELOG.md`, the `dpkg -i dsipad_<version>_iphoneos-arm.deb` line in
`README.md` and `README.zh-CN.md`, `docs/INSTALL.md` and `docs/INSTALL.zh-CN.md`, the version label and
download link on both site pages. `scripts/build_deb.py` defaults to `contract.json`.

## Site

`site/`, Cloudflare Pages project `dsipad`, live at <https://dsipad.pages.dev/>. `site/index.html` and
`site/zh/index.html` change together. Page rules live in 《AI 共用项目规范》, section 网站.

```powershell
npx wrangler pages deploy site --project-name dsipad --branch main --commit-dirty=true
```

## CI

`.github/workflows/test.yml`, three jobs, all on Ubuntu:

- `gate` — every push and PR: `--level pre-commit`, then `:app:assembleDebug` + `test/test_apk.py`,
  then an Android 10 emulator running the instrumented cases (minus `@RealScreen`). `out/test-results`
  and the APK are kept as artifacts. The controller cases stay local: `prep` needs `adb root`, and
  root makes `uiautomator dump` answer an empty string.
- `emulator` — main and tags: API 30–36, instrumented cases only, minus `@RealScreen`.
- `ipad-ui` — off unless the repo variable `DSIPAD_MACOS` is `1`; this account gets no macOS runner.

Real-device suites never run there.

## Code style

- Java 8, plain `javac` against `android.jar`: no `BuildConfig`, no dependencies except JUnit 5.
- One class, one job in `core/`. Pure functions, no `android.*` imports — that is what lets the cases
  run on the desktop. The UI touches widgets but never decides protocol details; it calls `core/`.
- `PascalCase` classes, `camelCase` methods, `SCREAMING_SNAKE` constants. Comments explain why.
- Report format is `test-results/v1`: one JSON object per line in `out/test-results/*.jsonl`, merged
  into `merged.json` and `junit.xml`. A malformed row, a duplicate id or an empty `description` stops
  the gate. `status` is `passed` or `failed` only.

## Map

Only the non-obvious parts: `protocol.json` and `devices.json` are the sources generated into both
sides; `android/app/src/**/core/` is pure logic while the rest of the app is UI; `android/simpad/` is a
separate bench app, not part of `:app`; `test/` holds the gate, the runners and the BDD steps;
`dist/v<version>/` is the release archive.

Every iPad binary — `DsiPad`, `rdmfi.dylib`, `dsipadd` — is cross-compiled on a Mac and packaged by
`scripts/build_deb.py`, which ships each theme's `assets/*.jpg` inside the package: art and the code
naming it go out in one build, and a package with the binary alone leaves the previous art in place.

## Product behaviour

- Sticks send analog values (-1..1) as the device reports them, clamped to range. An optional
  fixed-origin dead-zone band zeroes idle samples near 0; it does not learn a per-handle rest
  baseline. The global band is 0.10 out of the box (`Cfg.DEFAULT_BAND`), because a resting pad
  reports a few thousandths and a band of 0 lets that walk the character; 0 turns it off. Each pad
  can set its own band, which overrides the global when set. Values outside the band pass through
  unchanged. No centering or 8-way snapping.
- Combos are L1 or R1 plus the four face buttons; R1 fires to the right, L1 to the left, both held
  fires right; L2 unused. The modifier is read from the physical shoulder, not from the mapped
  bitmap, so a saved map cannot disarm the combo. Off, every shoulder forwards as a plain button.
- HUD latency: under 10 ms green, up to 16 ms yellow, above red. The phone does not read `PONG`.
- Themes sync both ways; switching one changes the font colours too.
- Mapping is per controller, not per slot (`map@<owner id>`, owner as in `own<n>`, e.g.
  `phys:hw:a718a782…`), so moving a pad keeps its table; a slot without an owner falls back to
  `map<n>`. Twelve comma-separated targets are read at send time, and press and release share the
  table — mapping only the press leaves a bit lit. A slot-level `map<n>` / `dz<n>` predates per-pad
  tables and is dropped the moment the slot has an owner: it belongs to whichever pad held the slot
  back then and cannot be attributed, so reading it is how a pad shows a row nobody set.
- A pad's id is its input descriptor (`core/PadKey`), not the Android device id: that one is handed
  out again on every reconnect, which loses the port and the map and can pass them to another pad.
  Legacy `phys:hw:<number>` keys are renamed to the descriptor key the first time the pad is seen.
- The mapping page writes on the pick: a pick persists the twelve cells and lights 「已保存」; the save
  button does the same and closes. Layout in `files/page.json` (`rowY`, `keyXy`, `saveXy`).
- With the accessibility service off, a bar reading 需要开启无障碍接受手柄消息 sits under the one-line
  intro and opens the system page. Service off looks exactly like a dead pad, so this bar is the only
  thing that says it.
- Android UI uses plain text buttons, no borders, no fills.
- The board ends with the installed build, read from the package at start, so a report can name one.
  It is the only place on the phone that states the version.
- The same line carries the FAQ link (`core/Faq`), opened in an in-app `WebView` rather than a
  browser intent: the browser shipped on the test phone puts a safety interstitial in front of any
  site it does not know. The page holds the questions still open to the reader — today only the
  accessibility switch the ROM clears — and lives on the site (`site/faq.html`, `site/zh/faq.html`),
  so an answer is corrected by deploying, not by shipping a build. A question the code already
  answers does not go on the page.
- There is no start or stop. Muting a slot is labelled `P空`. Closing a pad from its card is not
  unplugging it: the kernel keeps delivering its keys, so closing drops the slot and says `GONE`,
  and the key path refuses a device the card closed. Before an address is bound, not one packet
  leaves the phone.
