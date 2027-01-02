# AGENTS.md

An Android phone reads a gamepad and sends the input as small UDP packets to a jailbroken iPad. A
daemon on the iPad hands them to a tweak inside RetroArch or PPSSPP, and the tweak presents a fake
MFi controller. `protocol.json` is the single source for ports and wire tokens, generated into both
sides.

Pointers: `README.md` for users, `docs/build.md` for the toolchain and setup table,
`TEST-PLAN.zh-CN.md` for probe fields and the full test plan, `.env` for machine values (gitignored,
keys in `.env.example`), `.agents/skills/` for rules that need judgement at the moment of work.

## 1 Rules

- **Commit, push, tag, release and upload only with the owner's explicit go-ahead.** Workflow lives
  in `submit-pr`.
- **Never commit on `main`.** Every change is committed on a branch and lands through a PR; `main`
  only moves from `origin`. `.githooks/pre-commit` refuses a commit while HEAD is `main`, and
  `test/test_contract.py` pins that refusal.
- **No secrets or machine paths in the repo.** Values live in `.env`, read through
  `test/localenv.py`; `.env.example` lists the keys. Signing uses the four `DSIPAD_*` variables when
  set, otherwise the debug key. Details in `env`.
- **Do not change the iPad system.** Write only to the app directory, our two dylibs, our daemon
  directory and one temp directory; back up with `cp x x.bak`. What a run may do to a device is that
  device's lease's call (`phone`, `ipad`, `avd`, `mac`), not this file's: hold the lease and installing
  our own package, running a device gate and restarting what the run needs are all inside it; without
  the lease, none of them. The lease is the single answer to "may I test on real hardware" —
  `.agents/skills/resource-lock`.
- **English first.** Docs, commits, names and comments are English. Chinese stays only in
  `README.zh-CN.md`, `docs/INSTALL.zh-CN.md`, `TEST-PLAN.zh-CN.md` (code-block comments English),
  and test titles/`@Doc`/`@pytest.mark.description` text.
- **Commit messages:** one line, imperative, capitalized, no period, `scope: summary` with scope
  `android` `ios` `proto` `test` `ci` `docs` or `build`; body says why.
- **Scripts are Python.** No new `.ps1`, `.cmd` or `.bat`; only `android/gradlew.bat` stays.
- **Inline code in prose** for commands, flags, paths and file names; product names stay plain.
- **Never hand-edit generated files** (`core/Proto.java`, `ios/proto.h`, `ios/devices.h`, theme
  art). Edit `protocol.json` then `python test\gen_proto.py`; edit `assets/themes/` then
  `python scripts\make_themes.py`, and commit source and art together.

## 2 Commands

Setup: `uv venv .venv --python 3.14` then `uv pip install -r test/requirements.txt`; tool paths
come from `.env` and the Setup table in `docs/build.md`.

```powershell
python test\gate.py --level pre-commit     # static checks, compile, JVM cases, offline
python test\gate.py --level pre-push       # + APK/androidTest builds, AVD, iPad UI
python test\gate.py --level pre-release    # + artefact checks, archive to dist/
python test\gate.py --level device         # real phone and iPad only, when the owner asks
python scripts\build_ios.py                # cross-compile iPad binaries on the Mac
python scripts\install.py                  # release onto both real devices
```

`scripts\install.py` is the only way a release reaches a device: APK through
`test/device_ui.py`, deb through `dpkg -i` over SSH. Fix the script; never install by screenshots.
One gate at a time (`out\gate.lock`); shared devices use leases from `resource-lock`. Missing
dependencies exit 2 before the first case; no SKIP.

## 3 Tests

Sizes follow *Software Engineering at Google*, chapters 11–14. Layer mapping lives in
`test/conftest.py`; `test/floors.json` records the minimum count per level and layer.

| layer | What runs there |
|---|---|
| `unit` | JVM pure cases in `core/` |
| `contract` | `test_contract.py`, `test_docs.py`, tool/report/skill/lease guards |
| `loopback` | `test_fakeipad.py` daemon receive path |
| `bdd-single` / `bdd-cross` | one device / two devices with real packets |
| `bdd-module` | JVM BDD cases with `@Epic` on a `BDD · ` layer |
| `device-emulator` / `device-real` | simpad bench / attached phone and iPad |
| `build` | `test_apk.py`, `test_deb.py` |
| `ui` | 36 instrumented cases: texts and layout |
| `ui-ipad` | XCUITest simulator suite through `test/ipad_ui.py` |
| `release-smoke` | shipped APK installed on an AVD, read off its screen |

- **A broken environment fails fast.** Missing dependency or device is exit 2 with a reason; never
  skip, retry red into green, or relax a case to get past it. `--skip-build`, `--skip-ipad-ui` and
  `--skip-archive` drop a section and say so.
- **Floors only rise on green.** `--update-floors` writes them; deleting a case updates the file in
  the same commit. A hanging case fails under its own name via per-case `--timeout`.
- **One device window, every device question.** `--level device` is the only run that touches the
  phone or iPad, and it answers everything they can (install, `device-real`, `bdd-single`,
  `bdd-cross`, all 36 UI cases) under the `phone` and `ipad` leases; `out/test-results/run.json`
  records `layers_not_run` everywhere else. Do not add or use a narrower entry (a class preset,
  `--filter`) to check sooner; ask the offline layers first, and bring what is left to that pass.
- **Phone probes** go through `test/phone.py` and `test/rootshell.py`; `release-smoke` replaces
  packages on a disposable AVD, while a real phone needs `--replace` and keeps its shared prefs.
- **Every case carries `@Doc` / `@pytest.mark.description`**: premise, expectation, consequence.
  Public entry points only, assert state, no loops or conditionals inside a case.
- **Pure logic owns decisions.** `core/Transport` is the only seam; anything deciding to send is a
  pure class taking a clock/timestamp. Fakes follow the real wire format; no mocks.
- **Golden and expectation counts:** `test/golden/pad_frame.txt` freezes wire bytes;
  `test_ipad_small.py` holds per-area `EXPECTED` against the suite's `ok N/M`.
- **Probe names** (`files/state.json`, `vpad.json`, `acc.json`, `page.json`; iPad
  `Documents/state.json`; `tap.json` -> `tap.out.json`) are pinned with `test/bdd/domain.py` by
  `test_contract.py`; full field list is `TEST-PLAN.zh-CN.md` section 1.3.
- **BDD:** feature per interactive behavior in `test/bdd/features/`; steps speak verbs defined in
  `test/bdd/domain.py` and `test/bdd/steps/`; `test_contract.py` guards dead/duplicate/missing
  steps. **iPad UI:** case list repeats in `DsiPadUITests.m` and `ipad_ui.py`; taps use the
  self-tap hook (`themeBtn`, `gear`, `tile:<themeKey>`); logic lives in `ios/DsiPad/dslogic.h`.

```sh
xcodebuild test -project ios/DsiPad.xcodeproj -scheme DsiPad \
  -destination 'platform=iOS Simulator,name=iPad (8th generation)'
```

## 4 Devices

- **Phone:** stay awake while charging, Accessibility → DSiPad on, root. Lab install and probes go
  through `test/device_ui.py`, `test/phone.py` and `test/rootshell.py`; never hand-install from
  screenshots. Missing root exits 2. Machine-specific ROM and root notes live outside the repo in
  gitignored local notes.
- **iPad:** unlocked, Auto-Lock Never; `lang` is `auto` or `zh` in `shared_prefs/ds4ipad.xml`.
- **AVD:** named by `ANDROID_SERIAL`, else `EMULATOR_SERIAL` in `.env`; never guessed. A locally
  started emulator (`emulator-…`) is refused. `test\uipad.py prep` cuts it off the LAN; a fresh image
  needs `persist.sys.locale` `zh-CN`, and a red pixel case on an AVD is not a product defect.
- **UI suite:** pixel cases assert the real handset screen; another model, or a named AVD, is driven
  the same way. `test\preflight.py` checks the phone and iPad heartbeat; Auto-Lock is manual.
- **simpad bench:** `python test\uipad.py prep`, then `run "attach 1 ds4; down 1 cross"` and read
  `files/simpad.json`; key codes come from `test/golden/keylayout/` via `scripts/gen_pad_codes.py`.

## 5 Release

SemVer 2.0.0 (`0.2.0-beta.1`); `test/contract.json` is the only version source. One bump touches
every owner in one commit; the exact checklist lives in `changelog`. `scripts/build_deb.py`
defaults to `contract.json`.

| Stage | Who runs it | To move on |
|---|---|---|
| alpha | my machine only | `--level pre-commit`; starts, does not crash |
| beta | other people | `--level pre-push`; feature-complete, known issues listed |
| rc | code frozen | `--level pre-release`, then `--level device` when owner asks; blockers only |
| release | the rc artefact | promote, do not rebuild |

alpha and beta are GitHub Pre-releases so `releases/latest` stays on the last stable.

## 6 Site

`site/` is Cloudflare Pages project `dsipad` at <https://dsipad.pages.dev/>; `site/index.html` and
`site/zh/index.html` change together.

```powershell
npx wrangler pages deploy site --project-name dsipad --branch main --commit-dirty=true
```

## 7 CI

`.github/workflows/test.yml`, all Ubuntu: `gate` on every push/PR (`pre-commit`, debug APK +
`test_apk.py`, Android 10 emulator instrumented cases minus `@RealScreen`); `emulator` on main/tags
(API 30–36 instrumented cases only); `ipad-ui` only when repo variable `DSIPAD_MACOS=1`. Real-device
suites never run there.

## 8 Code style

- Java 8, plain `javac` against `android.jar`; no `BuildConfig`, only JUnit 5.
- One class, one job in `core/`; pure functions with no `android.*` imports. UI touches widgets but
  calls `core/` for protocol decisions.
- `PascalCase` classes, `camelCase` methods, `SCREAMING_SNAKE` constants; comments explain why.
- Results use `test-results/v1`: one JSON object per line in `out/test-results/*.jsonl`, merged to
  `merged.json` and `junit.xml`; malformed/duplicate rows or empty `description` fail the gate.

## 9 Map

`protocol.json` and `devices.json` generate both sides; `android/app/src/**/core/` is pure logic,
the rest is UI; `android/simpad/` is the bench app and `android/adbkeep/` keeps adbd on TCP; neither
is part of `:app`. `test/` holds gate, runners and BDD; `dist/v<version>/` is the release archive.
Every iPad binary (`DsiPad`, `rdmfi.dylib`, `dsipadd`) is cross-compiled on a Mac and packaged by
`scripts/build_deb.py` with each theme's `assets/*.jpg`; art and the code naming it ship together.

## 10 Product behaviour

- Sticks pass analog values (-1..1), clamped; an optional fixed-origin dead-zone band (global
  default 0.10 in `Cfg.DEFAULT_BAND`, per-pad override) zeroes idle samples and passes outside values
  unchanged; no centering or 8-way snapping.
- Full-scale assist is on by default (`full`, one switch for every pad, on the settings page).
  `core/StickFull` learns the reach a pad really has, per channel and per side of travel, and scales
  that reach to 1.0, so a worn stick whose rim reads 0.86 still arrives as a full push; it then holds
  full at the rim until the sample falls back under 0.88, which is what keeps a run from dropping
  when the contact flickers at the end of travel. The sides are measured apart because a pot wears
  where it is used and its ends never read the same number; one shared measurement would take the
  larger side and leave the run side short. Nothing is lifted until a pad pushes past 0.75; a pad that
  reaches 1.0 lands on a gain of 1.0, so mid-travel passes through untouched, and the rim hold still
  snaps samples at or above 0.97 of the learned reach to full. Off sends the raw value. The learned
  reach belongs to one pad and is reset when the slot changes hands.
- Combos are L1/R1 + four face buttons: R1 right, L1 left, both right; modifier read from physical
  shoulder; off by default, combos page holds the only switch.
- HUD latency: under 10 ms green, up to 16 ms yellow, above red; phone does not read `PONG`.
- Themes sync both ways; switching also changes font colours.
- Mapping is per controller (`map@<owner id>`, e.g. `phys:hw:...`) and survives moving pads; slot
  without owner falls back to `map<n>`. Twelve comma-separated targets are read at send time; press
  and release share the table. Slot-level `map<n>`/`dz<n>` is dropped once owned.
- A pad id is its input descriptor (`core/PadKey`), not the reusable Android device id; legacy
  `phys:hw:<number>` keys are renamed on first sight.
- Mapping page saves on pick (and on save), lights 「已保存」, layout in `files/page.json`.
- Accessibility off shows a bar under the intro opening the system page. UI uses plain text buttons,
  no borders or fills. The board ends with the installed build version and FAQ link (`core/Faq`,
  in-app WebView; pages `site/faq.html`, `site/zh/faq.html`).
- No start/stop. Mute label is `P空`. Closing a pad drops its slot and reports `GONE`; the key path
  refuses a card-closed device. Before an address is bound, no packet leaves the phone.
