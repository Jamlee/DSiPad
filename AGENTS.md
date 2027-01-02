# AGENTS.md

An Android phone reads a gamepad and sends the input as small UDP packets to a jailbroken iPad. A
daemon on the iPad hands them to a tweak inside RetroArch or PPSSPP, and the tweak presents a fake
MFi controller.

Ports and wire tokens have one source, `protocol.json`, generated into both sides.

Pointers: `README.md` for users, `docs/build.md` for the toolchain, `.env` for machine values
(gitignored, keys in `.env.example`), `.agents/skills/` for the rules that need judgement at the
moment of work.

## 1 Rules

- **Do not commit or push on your own.** Leave the changes in the working tree until asked. A commit,
  a push, a tag, a release and an uploaded asset each need an explicit go-ahead from the owner.
- **Never commit on `main`.** Every change is committed on a branch and lands through a PR; `main`
  only moves from `origin`. `.githooks/pre-commit` refuses a commit while HEAD is `main`, and
  `test/test_contract.py` pins that refusal.
- **No secrets or machine paths in the repo.** Addresses, passwords, host keys and drive letters live
  in `.env` at the repo root, which `test/localenv.py` reads; `.env.example` holds the same keys with
  empty values, so a new machine copies it and fills in the blanks. A machine that signs sets
  `DSIPAD_KEYSTORE`, `DSIPAD_STORE_PASSWORD`, `DSIPAD_KEY_ALIAS` and `DSIPAD_KEY_PASSWORD` in `.env` or
  in the environment, which wins; without them the build uses the debug key.
- **Do not change the iPad system.** Write only to the app directory, our two dylibs, our daemon
  directory and one temp directory. Back up with `cp x x.bak`. What a run may do to a device is that
  device's lease's call (`phone`, `ipad`, `avd`, `mac`), not this file's: hold the lease and installing
  our own package, running a device gate and restarting what the run needs are all inside it; without
  the lease, none of them. The lease is the single answer to "may I test on real hardware" —
  `.agents/skills/resource-lock`.
- **English first.** Docs, commits, class names, method names, comments and issues are English.
- **Chinese only where a person reads it.** That is `README.zh-CN.md`, `docs/INSTALL.zh-CN.md` and
  `TEST-PLAN.zh-CN.md`, with code-block comments in English. Test function names and the `@Doc` /
  `@pytest.mark.description` line stay Chinese on purpose: they name what the user sees and they land
  in the report. An older Chinese comment moves to English when the line is touched. Do not add new
  ones.
- **Commit messages:** one line, imperative, capitalized, no trailing period, `scope: summary`, with
  scope one of `android` `ios` `proto` `test` `ci` `docs` `build`. The body says why.
- **Scripts are Python.** No new `.ps1`, `.cmd` or `.bat`, and delete the old ones. Only
  `android/gradlew` and `gradlew.bat` stay.
- **Inline code in prose:** commands, flags, paths and file names. Product names stay plain text.
- **Protocol changes:** edit `protocol.json`, run `python test\gen_proto.py`, change both sides.
- **Never hand-edit a generated file:** `core/Proto.java`, `ios/proto.h`, `ios/devices.h`, and the
  theme art (`android/app/res/drawable-nodpi/t_*.jpg`, `ios/DsiPad/assets/bg_*.jpg`). For themes: edit
  `assets/themes/`, run `python scripts\make_themes.py`, and commit source and art together.

## 2 Commands

Python runs in a venv in the tree, built by `uv`. Which tool comes from where — and in what order the
gate looks for Python, the JDK, the SDK, clang, an AVD and a Mac — is the Setup table in
`docs/build.md`. Nothing is required from the ambient environment; machine paths live in `.env`.

```powershell
uv venv .venv --python 3.14
uv pip install -r test/requirements.txt
```

```powershell
python test\gate.py --level pre-commit     # static checks, compile, JVM cases, no device
python test\gate.py --level pre-push       # + APK and androidTest builds, AVD, iPad UI; no phone
python test\gate.py --level pre-release    # + artefact checks, archive to dist/; no device
python test\gate.py --level device         # the phone and the iPad only, when the owner asks
python scripts\build_ios.py                # cross-compile the three iPad binaries on the Mac
python scripts\install.py                  # the release onto both real devices
```

Gradle keeps its daemon between runs: `:app:testDebugUnitTest` takes 16–20 s warm against 37–48 s
with `--no-daemon`, and the daemon idles out after five minutes (`android/gradle.properties`).
`DSIPAD_NO_DAEMON=1` turns it off on a machine that cannot spare the memory.

`scripts\install.py` is the only way a release reaches a device: the APK through `test/device_ui.py`,
and the deb through `dpkg -i` over SSH. Never install a phone by reading screenshots. If the script
cannot do it, fix the script.

| Level | Time |
|---|---|
| `pre-commit` | ~35 s warm, ~60 s from cold |
| `pre-push` | ~7 min |
| `pre-release` | ~7 min |
| `device` | ~25 min |

`fast`, `push` and `release` are the old names and still work. `real` is `device`.

One gate at a time. `gate.py` takes `out\gate.lock` and exits 3 with the pid from `out\gate.pid`
written on the console.

- The hooks try `$root/.venv`, then `DSIPAD_PYTHON`, then `python`, `python3` and `py`, and take the
  first that can `import pytest, pytest_bdd`. Run `git config core.hooksPath .githooks` once per
  clone.
- The gate stamps `DSIPAD_RUN`, and each suite writes `pytest-<run>.jsonl`. A pytest started by hand
  writes `pytest-manual.jsonl`, which `merge()` skips and names on the console.
- `require_env()` runs before the first case and exits 2 with no results when a dependency is missing.
  `pre-commit` wants python, Gradle/JDK, the SDK and clang, because the loopback suite compiles
  `fakeipad` for Windows. `pre-push` adds the AVD named by `ANDROID_SERIAL` (else `EMULATOR_SERIAL`
  in `.env`), never a physical phone, and a Mac with Xcode. `pre-release` adds the four `DSIPAD_*`
  signing variables; `--skip-archive` drops the signing demand. `device` wants the phone, the iPad,
  Gradle and the SDK, because the `ui` section builds both debug APKs itself, and no AVD.
- A Mac is not an optional dependency: missing one is the same exit 2 as a missing AVD, at `pre-push`
  and at `pre-release`. `--skip-ipad-ui` drops the two iPad sections and the Mac with them.
- **One artefact.** `out/DSiPad.apk` is the package this level is about. `pre-release` stages
  `app-release.apk` there, judges that file and archives it. Every other level stages
  `app-debug.apk`. Nothing is copied into `dist/` by hand.
- **The .deb is judged too.** `test_deb.py` opens `dist/v<version>/dsipad_<version>_iphoneos-arm.deb`
  and asserts the three binaries, every theme image, the install scripts and the control version. A
  version bump without a Mac building the package is red at `pre-release`, because nothing else
  notices a `.deb` that ships the binaries alone and leaves the old art on the device.

## 3 Tests

Sizes follow *Software Engineering at Google*, chapters 11–14. The `layer` field says what a case
needs to run.

| layer | Size | Where |
|---|---|---|
| `unit` | small | JVM: one key to the bytes, one tick, booking, 8-way stick |
| `contract` | small | `test_contract.py`, `test_hook.py`, `test_junit_xml.py` |
| `loopback` | medium | `test_fakeipad.py`: the daemon's receive path against a fake socket |
| `bdd-single` | small | one device, one side: `*_local.feature` |
| `bdd-module` | medium | JVM cases with `@Epic` on a `BDD · ` layer, `Transport` fake |
| `bdd-cross` | medium | two devices, real packets: `*_cross.feature` |
| `device-emulator` | medium | `test_uipad.py`: the simpad `uinput` pad the kernel sees |
| `device-real` | large | the attached phone and iPad answer |
| `build` | medium | `test_apk.py` (package, version, key) and `test_deb.py` (what the .deb carries) |
| `ui` | large | 36 instrumented cases: texts and layout |
| `ui-ipad` | medium | `ios/DsiPadUITests` on the simulator through `test/ipad_ui.py` |
| `release-smoke` | large | `test/release_smoke.py`: the artefact installed on an AVD, read off its screen |

- **No SKIP.** A missing dependency is exit 2 before the first case, or a red step. `pytest.skip` is
  written as a failure. `--skip-build`, `--skip-ipad-ui` and `--skip-archive` drop a section and say
  so on the console.
- **Floors are recorded, not typed.** `test/floors.json` holds one count per level and layer. A level
  writes its own entry with `--update-floors` on a green run, and every later run of that level is red
  below the recorded number. A level with no entry yet is named on the console, not red. Deleting a
  case means updating the file in the same commit. `test_contract.py` checks that the file parses and
  names real levels and layers.
- **A case that hangs fails under its own name.** `pytest-timeout` gets `--timeout` per case
  (`CASE_TIMEOUT` 90 s; the device suites the same). The suite timeout is only a backstop for pytest
  itself never starting.
- **The real devices are their own level.** `--level device` is the only run that touches the phone or
  the iPad. `pre-release` never asks for them, and names the four layers it cannot cover. Run it when
  the devices are free, not while cutting an artefact. `out/test-results/run.json` records
  `layers_not_run` at every other level, and the release note says what was never exercised.
- **One device window, every device question.** The phone and iPad are lent for a moment, not parked
  on the desk for the task: one `--level device` run answers everything they can (install,
  `device-real`, `bdd-single`, `bdd-cross`, all 36 UI cases) under one `device` lease. Do not add or
  use a narrower entry (a class preset, `--filter`) to check sooner; ask the offline layers first, and
  bring what is left to that single pass.
- **The artefact gets a run, on an AVD.** Every probe reads the app's files through `test/phone.py`,
  which asks for root once per machine: `adb root` on a userdebug image, a shell already at uid 0, or
  the binary `test/rootshell.py` finds. A machine that cannot give root reads "" and writes False, so
  only a root-capable image can be inspected. `release-smoke` installs the release APK, puts the
  accessibility switch back and reads the screen. It runs at `pre-release` right after the bench
  suite, on the AVD that level already asks for. An AVD is disposable, so it replaces whatever it had
  without asking; a machine that cannot put the switch back exits 2 instead of reading through the
  dialog. On a real phone the app's data is not disposable, and `--replace` is the flag that says it
  may go: with root that costs the package, because the preferences are read before the uninstall and
  written back after.
- **A broken environment fails fast.** `offline`, `unauthorized`, a service that is down or a binary
  that is missing is a red step or exit 2 within seconds. Do not wait it out, retry it, reload it or
  relax the case to get past it. Fix the machine. A retry that turns red into green is the one change
  that never ships.
- Every case carries `@Doc` / `@pytest.mark.description`: premise, expectation, consequence. Use
  public entry points only and assert on state. The name is the claim; the failure shows expected and
  actual.
- `core/Transport` is the only seam. Anything that decides to send is a pure class taking a `Transport`
  and a timestamp, so it is a JVM case. `PadBus` supplies UDP and the clock. Fakes, never mocks, and a
  fake follows the real wire format.
- No loops or conditionals inside a case. Eight directions is eight cases. Two pads are separated by
  `deviceId`. No coverage threshold.
- `test/golden/pad_frame.txt` is the one place where the wire bytes are frozen. Both ends read it. The
  iPad suite prints `ok N/M` per area, and `test_ipad_small.py` holds `EXPECTED` per area, so deleting
  a check fails instead of shrinking both numbers.
- To move a case, move its annotation: `test/conftest.py` maps a module to a layer,
  `test/bdd/conftest.py` sets `bdd-single` or `bdd-cross`, and `JvmResults` derives it from `@Epic`.

**Probes.** `Documents/state.json` on the iPad; `files/state.json`, `vpad.json`, `acc.json` and
`page.json` on the phone; `Documents/tap.json` into `tap.out.json` for the self-tap. Field names are a
contract: change them together with `test/bdd/domain.py`, because `test_contract.py` pins both files.
On the phone the files and the accessibility switch both go through `test/phone.py`, read and written
as root; nothing is read through `run-as` any more. The full field list is `TEST-PLAN.zh-CN.md`
section 1.3.

**BDD.** Every interactive feature gets a scenario in `test/bdd/features/`. Steps speak in verbs
(`pad.pick`, `phone.applied`) defined in `test/bdd/domain.py`. Log wording lives there as constants and
is never grepped in a step. Definitions live in `test/bdd/conftest.py` (fixtures, hooks, the vocabulary
both halves share) and in `test/bdd/steps/`, one module per page or machine: `mapping.py` for the two
drawn pages, `bench.py` for the pad bench. They register through the same decorators, so a step in
`steps/` counts exactly like one inline. `test_contract.py` checks that every step line has a
definition, that no definition is registered twice across those files, and that no top-level function
is dead.

**iPad UI.** The case list lives twice on purpose: the method in `DsiPadUITests.m`, and a row in
`ipad_ui.py`. A disappearing case then fails instead of shortening the run. A tap goes through the
self-tap hook, not a pointer: the test drops `Documents/tap.json` (`{"id":"..."}`) and the app answers
in `tap.out.json` with `found`, `landed` and `sent`. Identifiers: `themeBtn`, `gear`, `tile:<themeKey>`.
The iPad's pure decisions sit in `ios/DsiPad/dslogic.h`, compiled by the app and by
`ios/test/LogicTest.m` over `test/test_ipad_small.py`.

```sh
xcodebuild test -project ios/DsiPad.xcodeproj -scheme DsiPad \
  -destination 'platform=iOS Simulator,name=iPad (8th generation)'
```

## 4 Devices

- Phone: *Stay awake while charging* on, *Accessibility → DSiPad* on, and root. `am force-stop` drops
  the service from the enabled list, which is the only kill this ROM allows — `am kill` is refused —
  and every install clears the switch too, so `phone.enable_accessibility` writes the entry back and
  reads it back. The root binary is searched for, not assumed: `test/rootshell.py` tries `su`,
  Magisk's two paths and `/data/local/tmp/su`, because this handset keeps it at the last of those and
  a bare `su` answers 127. The shape of the command line is asked for as well: a root manager takes
  `su -c cmd`, AOSP's own su refuses that flag and wants `su 0 sh -c cmd`. A phone without root cannot
  do this, and there the switch is the one thing a person has to flip.
- Phone install: one `pm install -r -t` as root against a copy in `/data/local/tmp`. `adb install` is
  refused by this ROM ("PC install attack detected", Failure [-99]), `pm install` from `/sdcard` is
  denied by SELinux, and the shell uid cannot write a package at all. The path takes about two seconds,
  leaves the accessibility switch alone and needs nothing tapped on the phone. A phone with no root
  exits 2 instead.
- **A package signed with another key.** `pm install -r` answers `INSTALL_FAILED_UPDATE_INCOMPATIBLE`,
  and `pm uninstall -k` does not clear it on this handset: the retained data keeps the old signing
  record, so the next install is refused in the same words. A plain `pm uninstall` clears it and takes
  the bound address, the maps and the macros with it. Copy `shared_prefs` out first (`test/rootshell.py`
  reads it as root) and put it back with the uid and group the fresh install was given.
- iPad: unlocked, *Auto-Lock → Never*. A locked iPad suspends the app and every theme case fails.
- `lang` is `auto` or `zh` in `shared_prefs/ds4ipad.xml`. `en` fails the cases that assert the app's
  own Chinese wording.
- **The AVD is the lab's, and it is named, never guessed.** `ANDROID_SERIAL` names the machine the AVD
  sections drive; unset means `EMULATOR_SERIAL` from `.env`. With neither it is exit 2, not whatever
  `adb devices` lists first. An emulator started on this machine (`emulator-…`) is refused even when
  named, with no override: it shares a userdata image with the lab's `Android10` and paints a different
  status bar, so its green says nothing about either the lab or the phone.
- **An AVD stays off the LAN.** It carries the saved iPad address, so `test\uipad.py prep` turns Wi-Fi,
  data and airplane mode off. A scenario that needs the network carries `pytest.mark.real`.
- A fresh AVD needs `persist.sys.locale` `zh-CN`. A red pixel case on an AVD is not a product defect.
  Mapping, combo and packet cases assert on `page.json` and `vpad.json`, so they are trustworthy.
- The device UI suite runs on this handset: OPPO R17 Pro, `PBDM00`, ColorOS V7.1 (Android 10).
  Nothing is tapped to install it, so another model, or an AVD that was named, is driven the same
  way; the pixel cases are the ones that assert on this screen.
- `test\preflight.py` reads the phone on `adb` and the iPad's heartbeat, and `require_env()` runs it
  for `pre-release`. *Auto-Lock* is the one setting no probe can read.
- `android/simpad/` drives four real `/dev/uinput` pads. Run `python test\uipad.py prep` once per boot,
  then `run "attach 1 ds4; down 1 cross"` and read `files/simpad.json`. Key codes come from
  `test/golden/keylayout/` through `scripts/gen_pad_codes.py`, never typed from memory. Neither
  `simpad` nor `test_uipad.py` is in the gate.

## 5 Release

SemVer 2.0.0: `0.2.0-beta.1`, not `0.2.0beta1`. `test/contract.json` holds the only version. The
manifest and `build.gradle` are checked against it, and every artefact takes its own `versionCode`.

| Stage | Who runs it | To move on |
|---|---|---|
| alpha | my machine only | `--level pre-commit`; it starts and does not crash |
| beta | handed to other people | `--level pre-push`; feature-complete, known issues listed |
| rc | code frozen | `--level pre-release`, then `--level device` when the owner asks for the real devices; blockers only |
| release | the rc artefact | promote it, do not rebuild |

alpha and beta go up as GitHub Pre-releases, so `releases/latest` keeps pointing at the last stable.

One bump touches all of these in the same commit: `test/contract.json`,
`android/app/AndroidManifest.xml`, `android/app/build.gradle`, `CHANGELOG.md`, the
`dpkg -i dsipad_<version>_iphoneos-arm.deb` line in `README.md` and `README.zh-CN.md`,
`docs/INSTALL.md` and `docs/INSTALL.zh-CN.md`, and the version label and download link on both site
pages. `scripts/build_deb.py` defaults to `contract.json`.

## 6 Site

`site/`, Cloudflare Pages project `dsipad`, live at <https://dsipad.pages.dev/>. `site/index.html` and
`site/zh/index.html` change together. Page rules live in 《AI 共用项目规范》, section 网站.

```powershell
npx wrangler pages deploy site --project-name dsipad --branch main --commit-dirty=true
```

## 7 CI

`.github/workflows/test.yml`, three jobs, all on Ubuntu:

- `gate`: every push and PR. `--level pre-commit`, then `:app:assembleDebug` plus `test/test_apk.py`,
  then an Android 10 emulator running the instrumented cases minus `@RealScreen`. `out/test-results`
  and the APK are kept as artifacts. The controller cases stay local: `prep` needs `adb root`, and
  root makes `uiautomator dump` answer an empty string.
- `emulator`: main and tags. API 30–36, instrumented cases only, minus `@RealScreen`.
- `ipad-ui`: off unless the repo variable `DSIPAD_MACOS` is `1`. This account gets no macOS runner.

Real-device suites never run there.

## 8 Code style

- Java 8, plain `javac` against `android.jar`: no `BuildConfig`, no dependencies except JUnit 5.
- One class, one job in `core/`. Pure functions, no `android.*` imports, because that is what lets the
  cases run on the desktop. The UI touches widgets but never decides protocol details; it calls
  `core/`.
- `PascalCase` classes, `camelCase` methods, `SCREAMING_SNAKE` constants. Comments explain why.
- Report format is `test-results/v1`: one JSON object per line in `out/test-results/*.jsonl`, merged
  into `merged.json` and `junit.xml`. A malformed row, a duplicate id or an empty `description` stops
  the gate. `status` is `passed` or `failed` only.

## 9 Map

Only the parts you cannot guess: `protocol.json` and `devices.json` are the sources generated into both
sides; `android/app/src/**/core/` is pure logic while the rest of the app is UI; `android/simpad/` is a
separate bench app, and `android/adbkeep/` is a second one that keeps adbd on its TCP port while nobody
watches the phone. Neither is part of `:app`. `test/` holds the gate, the runners and the BDD steps;
`dist/v<version>/` is the release archive.

Every iPad binary (`DsiPad`, `rdmfi.dylib`, `dsipadd`) is cross-compiled on a Mac and packaged by
`scripts/build_deb.py`, which ships each theme's `assets/*.jpg` inside the package. Art and the code
that names it go out in one build, and a package with the binary alone leaves the previous art in
place.

## 10 Product behaviour

- Sticks send analog values (-1..1) as the device reports them, clamped to range. An optional
  fixed-origin dead-zone band zeroes idle samples near 0; it does not learn a per-handle rest baseline.
  The global band is 0.10 out of the box (`Cfg.DEFAULT_BAND`, in thousandths), because a resting pad
  reports a few thousandths and a band of 0 lets that walk the character; 0 turns it off. Each pad can
  set its own band, which overrides the global when set. Values outside the band pass through
  unchanged. No centering, no 8-way snapping.
- Full-scale assist is on by default (`full`, one switch for every pad, on the settings page).
  `core/StickFull` learns the reach a pad really has, per channel, and scales that reach to 1.0, so a
  worn stick whose rim reads 0.86 still arrives as a full push; it then holds full at the rim until
  the sample falls back under 0.88, which is what keeps a run from dropping when the contact flickers
  at the end of travel. Nothing is lifted until a pad pushes past 0.75; a pad that reaches 1.0 lands
  on a gain of 1.0, so mid-travel passes through untouched, and the rim hold still snaps samples at
  or above 0.97 of the learned reach to full. Off sends the raw value. The learned reach
  belongs to one pad and is reset when the slot changes hands.
- Combos are L1 or R1 plus the four face buttons. R1 fires to the right, L1 to the left, both held
  fires right, L2 unused. The modifier is read from the physical shoulder, not from the mapped bitmap,
  so a saved map cannot disarm the combo. Off — the default — every shoulder forwards as a plain
  button and a face press under a held shoulder reaches the wire; the combos page holds the only
  switch, and it is on only after someone taps it.
- HUD latency: under 10 ms green, up to 16 ms yellow, above red. The phone does not read `PONG`.
- Themes sync both ways; switching one changes the font colours too.
- Mapping is per controller, not per slot (`map@<owner id>`, owner as in `own<n>`, e.g.
  `phys:hw:a718a782…`), so moving a pad keeps its table. A slot without an owner falls back to `map<n>`.
  Twelve comma-separated targets are read at send time, and press and release share the table; mapping
  only the press leaves a bit lit. A slot-level `map<n>` / `dz<n>` predates per-pad tables and is
  dropped the moment the slot has an owner: it belongs to whichever pad held the slot back then and
  cannot be attributed, so reading it is how a pad shows a row nobody set.
- A pad's id is its input descriptor (`core/PadKey`), not the Android device id: that one is handed out
  again on every reconnect, which loses the port and the map and can pass them to another pad. Legacy
  `phys:hw:<number>` keys are renamed to the descriptor key the first time the pad is seen.
- The mapping page writes on the pick. A pick persists the twelve cells and lights 「已保存」; the save
  button does the same and closes. Layout is in `files/page.json` (`rowY`, `keyXy`, `saveXy`).
- With the accessibility service off, a bar reading 需要开启无障碍接受手柄消息 sits under the one-line
  intro and opens the system page. Service off looks exactly like a dead pad, so this bar is the only
  thing that says it.
- Android UI uses plain text buttons, no borders, no fills.
- The board ends with the installed build, read from the package at start, so a report can name one. It
  is the only place on the phone that states the version.
- The same line carries the FAQ link (`core/Faq`), opened in an in-app `WebView` rather than a browser
  intent: the browser on the test phone puts a safety interstitial in front of any site it does not
  know. The page holds the questions still open to the reader, today only the accessibility switch the
  ROM clears, and lives on the site (`site/faq.html`, `site/zh/faq.html`), so an answer is corrected by
  deploying, not by shipping a build. A question the code already answers does not go on the page.
- There is no start or stop. Muting a slot is labelled `P空`. Closing a pad from its card is not
  unplugging it: the kernel keeps delivering its keys, so closing drops the slot and says `GONE`, and
  the key path refuses a device the card closed. Before an address is bound, not one packet leaves the
  phone.
