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
- The wire is described by `protocol.json` (tokens), `test/golden/pad_frame.txt` (bytes) and the
  cases that assert them. There is no prose copy to drift.

## Commands

Toolchain setup is in `docs/build.md`. Machine paths go in `AGENTS.local.md`.

The Python side runs in a venv in the tree, built by `uv` from `test/requirements.txt`:

```powershell
uv venv .venv --python 3.14
uv pip install -r test/requirements.txt
.venv\Scripts\Activate.ps1      # once per shell; the hooks do not need it
```

```powershell
# static checks + JVM unit cases, no device
python test\gate.py --level pre-commit

# + APK build -> out\DSiPad.apk
python test\gate.py --level pre-push

# + artefacts, device suites, archive, report
python test\gate.py --level pre-release

# one suite alone; the gate counts the same merged results
python -m pytest test\test_contract.py
python -m pytest test\test_device.py

# iPad UI cases on the Mac's simulator: zips, pushes, runs xcodebuild, writes the rows
python test\ipad_ui.py

# put four known defects back one at a time; each must turn its own cases red
python test\mutate.py --check
python test\mutate.py --check --only 2

# after editing protocol.json
python test\gen_proto.py
```

`.githooks/pre-commit` and `pre-push` take `.venv` first, then `DSIPAD_PYTHON`, then `python`,
`python3`, `py` — the first that can `import pytest, pytest_bdd`, so a hook never runs on an
interpreter the requirements were not installed into. `git config core.hooksPath .githooks` once per
clone.

One gate at a time: runs share `out\test-results`, so `gate.py` takes `out\gate.lock` and exits 3,
naming the pid in `out\gate.pid`, while another run holds it. The OS releases the lock when the
process dies, so a killed run leaves nothing to clean up.

| Level | Runs | Time |
|---|---|---|
| `pre-commit` | static checks, compile, unit and behaviour cases | ~1 min |
| `pre-push` | + APK and androidTest builds (instrumented cases reach the compiler), mutation check, iPad UI cases on the Mac's simulator | ~5 min |
| `pre-release` | + device suites, archive, report | ~25 min |

`fast`, `push` and `release` are the old names and still work.

## Before a device run

Three things decide whether a device run means anything, and none of them are code: the phone
stays awake, the app is not left on the English language slot, the iPad is unlocked. A sleeping
phone screenshots black, and the instrumented cases then fail on text that is on screen; `en` in
`shared_prefs/ds4ipad.xml` makes eighteen of them look for Chinese labels that are not there; a
locked iPad suspends the app, so every theme scenario skips.

- Phone: *Settings → Developer options → Stay awake* while charging. Not a volume key, not a
  script that pokes the screen.
- Pad input: *Settings → Accessibility → DSiPad* switched on. The bus only listens from two places
  — the activity's window while it is in front, and `PadAccessibilityService` when it is not. A
  reinstall drops the registration, and the failure looks like a code bug: the card says online
  (the heartbeat keeps going) while every button does nothing. No `adb` command can set it on
  ColorOS; it is a switch a person flips. An AVD allows it, and `test/preflight.py` and the BDD
  `ready()` step set it there — that is a reason to develop on an AVD, not a difference in product
  behaviour.
- Language: `lang` is `auto` or `zh` in `shared_prefs/ds4ipad.xml`.
- iPad: unlocked, *Settings → Display & Brightness → Auto-Lock → Never*.

`python test\preflight.py` reads what can be read remotely — phone on `adb`, `mWakefulness`,
`stay_on_while_plugged_in`, the accessibility service, the `lang` slot, the iPad replying `HERE`
to `WHOAMI` on 9000, and the
iPad's log heartbeat (the app probes the phone every 5 s, so a log that stopped growing means a
sleeping screen or a locked iPad, whichever the reason). The gate runs it before the device layer
and, while any item is not ready, records those steps as SKIP naming that item instead of spending
ten minutes discovering it. The iPad's *Auto-Lock* is the one setting no probe can read; when the
heartbeat is dead, that is where to look.

`am kill` is refused on this phone: the shell uid has no `KILL_BACKGROUND_PROCESSES`, and the
command prints the `SecurityException` as ordinary output while the app keeps running. Use
`am force-stop` and check `pidof` — and note that force-stop clears the app's accessibility
service, so anything that kills the app leaves the switch for a person to flip back.

## Release stages

Versions are SemVer 2.0.0: `0.2.0-beta.1`, not `0.2.0beta1`. `test/contract.json` is the only place
the number is written; the manifest and `build.gradle` are checked against it, and every artefact
takes its own `versionCode` — a beta does not reuse the code of the build before it.

| Stage | Who runs it | To move on |
|---|---|---|
| alpha | my machine only | `--level pre-commit`; starts, does not crash |
| beta | handed to other people | `--level pre-push`; feature-complete, known issues listed, core paths work |
| rc | code frozen | `--level pre-release` on the phone; blockers only, no features |
| release | the rc artefact | promote it, do not rebuild |

The stage rule comes from Humble & Farley, *Continuous Delivery* (2010): a deployment pipeline, and
"build once, deploy many". An rc that passes is published as it is — rebuilding means the file users
get was never the one that was tested.

alpha and beta go up as GitHub Pre-releases, so `releases/latest` keeps pointing at the last stable
version.

One bump touches all of these, in the same commit: `test/contract.json`, `android/app/AndroidManifest.xml`,
`android/app/build.gradle`, `CHANGELOG.md`, the `dpkg -i dsipad_<version>_iphoneos-arm.deb` line in
`README.md`, `README.zh-CN.md`, `docs/INSTALL.md` and `docs/INSTALL.zh-CN.md`, and the version label
plus download link on both site pages. The gate checks the manifest and the deb names in those docs;
`scripts/build_deb.py` takes its default version from `contract.json`.

## Site

`site/`, published to Cloudflare Pages as `dsipad`, live at <https://dsipad.pages.dev/>.

```powershell
npx wrangler pages deploy site --project-name dsipad --branch main --commit-dirty=true
```

Two pages, `site/index.html` and `site/zh/index.html`, changed in the same edit. Rules that hold for
any project page — no "what's new" section, version label matching the download, deploy needs a
go-ahead — live in the shared spec (《AI 共用项目规范》, section 网站), not here.

## Tests

Sizes are named after *Software Engineering at Google* chapters 11–14; where a case falls is our
own boundary (see "Report"), decided by what it needs to run.

| Size | Covers | Where |
|---|---|---|
| small | one function or class, plus static checks (ports, versions, image sizes) | `android/test/*Test.java`, `test/test_contract.py` |
| small | one physical key code through to the line that leaves the phone: key code, bit order, mapping table, bitmask, `DS4P` packet | `android/test/KeyWireTest.java` |
| small | what one tick puts on the wire, in order: the frame, the beat after 200 ms, `GONE` before the new slot's frame, nothing at all for `P空` | `android/test/PadTxTest.java` |
| small | booking after delivery: a dropped `GONE` is retried next tick, a dropped frame books nothing, `P空` keeps retrying, a released slot re-used sends no `GONE` | `android/test/PadBookTest.java` |
| small | the layout of a test result itself: how a failed, a skipped and a never-run case are written | `test/test_junit_xml.py` |
| small | the iPad's tap hook answers, read as a verdict: control missing, covered, or with no handler | `test/test_hook.py` |
| small | the iPad's own arithmetic and string work, compiled and run on a Mac (device as fallback) | `ios/test/LogicTest.m` over `test/test_ipad_small.py` |
| small | one interaction on one machine: theme switch, background repaint, restart persistence, all 13 skins repaint with their own art | `test/bdd/features/theme_local.feature` |
| small | settings on the iPad alone: the gear opens the page, the language segment rebuilds and persists | `test/bdd/features/settings_local.feature` |
| small | settings on the iPad alone: the relay switch survives a round trip, "clear" drops the event stream to zero, "close" really closes | `test/bdd/features/settings_more.feature` |
| small | the phone's own screen: the port dialog lists P1–P4 and applies a pick, the blackout layer blocks taps and exits on a 2 s hold, the skin page repaints and goes back to default, a virtual pad comes and goes, the settings page and its log page open and return, the mapping page switches tabs and saves (or drops) an edit, a card closes and is restored, tapping a card promotes it | `test/bdd/features/phone_ui.feature` |
| small | the phone's card list across a cable: a pad appears with a slot chip, its card and chip go when it is detached, a second pad keeps its own slot | `test/bdd/features/pad_hotplug.feature` over `android/simpad` |
| medium | module behaviour with the transport faked: report cadence, frame cadence, "nothing sent when unbound" | `android/test/HelloBeaconTest.java`, `FrameCadenceTest.java` |
| medium | two machines: the theme reaches the phone, a cold-started or restarted end is re-adopted through HELLO, a pick made in the background is caught up | `test/bdd/features/theme_cross.feature` |
| medium | two machines: a card turns grey when the phone app dies, lights up again when it is back, and only an already-offline card can be thrown away with its ✕ | `test/bdd/features/devices_cross.feature` |
| medium | two machines: reset drops the link (and stops sending), the scan finds the iPad again and binds it | `test/bdd/features/phone_cross.feature` |
| medium | the iPad's own screen under a real touch: the gear opens the settings sheet, the theme page lists every theme as a tappable tile | `ios/DsiPadUITests`, run by `test/ipad_ui.py` |
| medium | package installs and boots on the lab AVD | `test/test_emulator.py`, `test/test_apk.py` |
| large | the hardware answers: daemon alive, port replies, the phone runs this build | `test/test_device.py` |
| large | pixels and texts on a real screen | `test/device_ui.py`, `android/app/appTest` |
| manual | HUD placement, numbers, colours, dragging | release checklist |

What the cases follow:

- Public entry points only. Never private members or call order (ch. 12).
- Assert state, not interactions: the bytes sent and the HUD state, not "called twice" (ch. 12).
- Real > fake > stub > interaction check. Transport and clock get fakes, never mocks (ch. 13).
  A fake follows the real wire format and has its own cases.
- The wire has exactly one seam: `core/Transport`. Anything that "decides to send" (a frame every
  200 ms, a HELLO every 5 s, a GONE when a port moves) is a pure class that takes a `Transport`
  and a timestamp, so its behaviour is a JVM case, not a bench session. `PadBus` only supplies the
  real UDP implementation and the clock.
- No loops, no conditionals inside a case. Eight directions is eight cases. DAMP over DRY (ch. 11, 12).
- The name is the claim; the failure message shows expected and actual (ch. 12).
- Every case carries a description (`@Doc` in Java, `@pytest.mark.description` in Python): premise,
  expectation, consequence.
- Each case is self-contained: no ordering, no shared state (ch. 11).
- Refactoring does not change tests. A bug fix adds a regression case naming the symptom (ch. 12).
- End-to-end cases go take → seed → act → verify, and each names the risk it guards (ch. 14).
- Two controllers at once are separated by `deviceId`, never merged.
- No coverage threshold (ch. 11). No cases written to hit a ratio.
- A missing device is a SKIP with the reason. Manual checks are manual. Neither is a pass. The gate
  refuses to print 通过 at any level while a step or a case is a SKIP — `pre-push` included, because
  that is the last gate before a build is handed to someone else: no Mac takes 9 iPad cases away, no
  clang takes 25 loopback cases away, and the run still used to say 通过. `--allow-skip` is the
  explicit waiver; it prints what it let through, and the reason goes in the commit message.
- Cases that pass prove the code runs, not that the cases guard anything. `test/mutate.py` puts a
  known defect back, requires the named cases to go red, restores, and requires them green again
  (`pre-push`). Seven mutations now: four on the phone side (Gradle), two on the iPad's C logic (over
  SSH to the Mac, ~10 s each). A mutation whose `find` string no longer appears exactly once has
  itself expired and fails — a stale mutation is silent green otherwise.
- `test/golden/pad_frame.txt` is the one place the wire bytes are frozen, and both ends read it: the
  state columns are produced by `PadState.of` (not typed by hand), the Android case compares each
  line byte for byte, and the iPad's `wire` group parses the same file and compares field by field.
  Two hand-kept literals are how a field reorder stays green on both sides while `rdmfi` reads `l2`
  as `hx` — on hardware that looks like "the trigger does nothing".
- The iPad suite prints one `ok N/M` per area and `test/test_ipad_small.py` holds the `EXPECTED`
  count per area; deleting a check in `LogicTest.m` therefore fails instead of shrinking N and M
  together. The `wire` count is derived from the golden file's row count, so the file itself is the
  second source.
- Every interactive feature gets a BDD scenario in `test/bdd/features/`, phrased as the user sees
  it ("pick a theme, the background follows"), steps driving real hardware over `plink`/`adb`.
  Steps speak in verbs (`pad.pick`, `phone.applied`); the vocabulary lives in `test/bdd/domain.py`,
  the device plumbing in `test/bdd/paddev.py`. No step builds a command string or greps a log line
  by hand, and log wording a scenario depends on is a constant in `domain.py`. A step line in a
  `.feature` must match a definition in `test/bdd/conftest.py`; `test_contract.py` checks that
  statically, because pytest-bdd only complains when the scenario finally runs on hardware.
- Both ends expose a probe for tests: `Documents/state.json` on the iPad and `files/state.json` on
  the phone (read over adb as `run-as com.jamlee.ds4ipad cat files/state.json`), fields
  `theme` / `themeIdx` / `bg` / `langMode` / `source` / `ts` / `devices` / `phoneIps`, plus the
  view-layer pair `renderedTheme` / `cardGrey` — model fields say what the app decided, these two
  say what the screen was actually built with. Field names
  are a contract: change them together with `test/bdd/domain.py`, and `test/test_contract.py`
  fails when the two sides disagree. Logs stay for people; tests read
  the probe. `phoneIps` is the list of Android handsets that checked in over `HELLO`; a theme key
  goes to those as well as to the registered pads, otherwise a freshly restarted iPad has an empty
  device table and reports "THEME not sent".
  A second file, `files/acc.json` (`on`, `ts`), carries the app's own answer to "is my
  accessibility service on" — the top bar is drawn from it, so a scenario can hold it against
  `settings get secure` instead of trusting either one. `test/test_contract.py` pins both files.
  A behaviour that only lives in a unit case leaves regressions like "iPad switched, the phone did
  not follow" free to come back.
- A scenario on the real iPad reaches its buttons through a self-tap hook instead of a pointer
  (XCUITest needs USB and a signed runner; the device is jailbroken and has neither), so it drops
  `Documents/tap.json` (`{"id":"<identifier>"}`), the
  app reads it on its 3 s tick, finds the view by `accessibilityIdentifier`, converts the centre into
  window coordinates, `hitTest`s to prove nothing covers it, and calls
  `sendActionsForControlEvents:`. It writes `Documents/tap.out.json` — `found`, `landed`, `sent`,
  `point`, `topmost`, `topParent`, and, after the sheet has had time to settle, `modal` and `theme`.
  `found:0` means the name is wrong; `landed:false` means something sits on top; `sent:false` means
  the tap never happened. The search roots at the **topmost presented controller**, because the theme
  sheet is a full-screen modal and the pad's own view is out of the window while it is up.
  Identifiers in use: `themeBtn`, `gear`, `tile:<themeKey>`. A new interactive control gets one when
  its scenario is written; identifiers carry no layout meaning, so re-laying out the top bar does not
  break a scenario.
  The hook's own report is one source, not enough on its own: it lives on the same side as the
  accessibility tree, so a control whose handler does nothing answers `sent: true` and the screen
  looks fine. A tap that is supposed to change something passes `probe=("field", before)` to
  `Pad.tap`; the case then needs both the landing and a different value in the probe afterwards.
  `test/test_hook.py` pins both halves offline.
- The iPad's small cases are plain Objective-C:
  `ios/DsiPad/dslogic.h` holds the pure decisions as `static inline` (theme index from the saved
  text, key lookup, the probe's `bg` field, language mode, theme recipients), the app and
  `ios/test/LogicTest.m` compile the same header, and `test/test_ipad_small.py` compiles and runs
  it on the Mac over SSH (keys under `mac.*` in `AGENTS.local.md`). Nothing here touches the iPad;
  with no Mac answering the cases skip with that reason. Cases compile as a host binary because the
  header is C, not a bundle XCUITest could load — the arithmetic stays out of the UI tests.
- `ios/DsiPad.xcodeproj` builds the app for the simulator and runs `DsiPadUITests` there. It is the
  only part Xcode builds: `rdmfi.dylib` and the `dsipadd` daemon come from `clang` on the iPad
  (`ios/DsiPad/build.sh`), because Xcode has no product type for a jailbreak daemon and the device
  needs no Mac. The project carries `CODE_SIGNING_ALLOWED = NO`; the real iPad still gets its
  `ldid -S` from `ios/install_ipad.sh`.
- `test/ipad_ui.py` is the runner for that target, and the gate calls it at `pre-push`: it zips
  `ios/`, pushes it to the Mac, runs `xcodebuild test` and writes `out/test-results/ipad-ui.jsonl`
  in layer `ui-ipad`. The case list lives in two places on purpose — the method in
  `DsiPadUITests.m` and a row with its description in `ipad_ui.py` — so a case that disappears is a
  failure instead of a shorter green run. Exit 2 means the environment is absent (no Mac, no Xcode,
  no simulator named by `mac.simulator`), recorded as a SKIP that names it; `--skip-ipad-ui` is the
  explicit waiver for a gate run that cannot reach the Mac.

  ```sh
  xcodebuild test -project ios/DsiPad.xcodeproj -scheme DsiPad \
    -destination 'platform=iOS Simulator,name=iPad (8th generation)'
  python test\ipad_ui.py            # the same run, writing test-results/v1 rows
  ```

Book: <https://qiangmzsx.github.io/Software-Engineering-at-Google/>

## Emulator lab

The AVDs on the lab machine are a device the suite can borrow instead of waiting for hardware.
`test/emutray.py` is the client for the service that owns them (`list`, `status`, `start`, `stop`,
`ensure`); `test_emulator.py` boots one, installs the built APK, and checks the first screen. The
address lives in `AGENTS.local.md` as `emulator.url`; with no address the lab counts as absent and
those cases skip.

Which machine a run picks is a fixed order: a local AVD, then the phone, then the lab AVDs.
`ANDROID_SERIAL` overrides it. The order is about cost, not about what is real — an AVD resets in a
minute and lets the accessibility switch be set from `adb`, while the phone's install path is a
person tapping a ROM screen. Mapping, combos and packets are developed on the AVD; the phone keeps
the release verdict.

**An AVD stays off the LAN.** It carries the same saved iPad address the phone has and reaches
`192.168.31.x` through `eth0` (the qemu NAT), so a scenario running there sends `HELLO`, `THEME` and
`GONE` to the real iPad and restarts its app — while a person is using it. `python test\uipad.py
prep` therefore switches Wi-Fi and data off and turns airplane mode on; `adb` is unaffected, because
it travels the qemu pipe and not the emulator's network stack. Every case an AVD is allowed to run
reads the app's own probe or the screen's texts, and neither needs a socket. A scenario that needs
the network carries `pytest.mark.real` and is refused on an emulator by the BDD `autouse` fixture,
which is the second guard: the first can be undone by launching the emulator by hand.

- `test/device_ui.py` accepts an AVD: it installs with `adb install -r -t` there instead of the
  file-manager path (no ROM gate to survive), and runs the cases unchanged. A red pixel case on an
  AVD is not a product defect — the immersive insets, the pull gesture and the post-install
  accessibility prompt do not read like the phone's. The mapping, combo and packet cases are
  trustworthy there because they assert on `page.json` / `vpad.json`, not on pixels.
- The UI cases are the instrumentation suite, run on that device with
  `:app:connectedDebugAndroidTest`. Gradle installs both APKs itself, so the ColorOS install
  workaround is not involved.
- A fresh AVD is en-US and the UI cases assert Chinese text: `persist.sys.locale` must be `zh-CN`,
  or eighteen cases go red for a reason that has nothing to do with the code.
- The lab AVDs are a smoke and version sweep, not the release verdict — that stays with the phone.

## Simulated pads

`android/simpad/` is a separate app (`com.jamlee.simpad`) for testing pad handling without hardware.
Each of its four slots is a real `/dev/uinput` device, so Android classifies it by vendor and product
and applies the layout of the model it claims to be — `054c:09cc` gets Sony's layout, `045e:0b12` the
Xbox one, and the two disagree about nearly every button number. Nothing is shared with `:app`;
installing one does not touch the other.

- `python test\uipad.py prep` once per emulator boot: `adb root`, `/dev/uinput` world-writable,
  SELinux permissive. A retail phone cannot be prepared and is not a target.
- `python test\uipad.py run "attach 1 ds4; down 1 cross"` also exists as a broadcast
  (`-n com.jamlee.simpad/.SimReceiver -a com.jamlee.simpad.CMD`), which is what a case uses.
- Readback is `files/simpad.json`; assert there, not on the screen.
- Each device sets `UI_SET_PHYS` to `simpad/slot<n>`, which is Android's `Location` and part of the
  identifier an `InputDevice` is keyed on. Two pads of the same model differ by nothing else — with
  no `phys` the framework merges them, and four slots show up as two devices.
- The device numbers are asserted by `:simpad:testDebugUnitTest`, because a wrong one arrives as the
  wrong button and looks like a bug on the other end of the wire.
- Where those numbers come from: `test/golden/keylayout/` are verbatim copies of the layouts AOSP
  ships, `scripts/gen_pad_codes.py` generates `test/golden/pad_codes.txt` from them, and
  `PadCodesTest` holds the tables against it. Never type a code from memory into the table or into a
  case — a layout is what Android applies, and it is a file.
- A layout only names kernel codes; which code a physical pad produces is the driver's business.
  They disagree for the DS4: the layout's `0x131` = ✕ is the legacy `hid-sony` order, while
  `hid-playstation` reports ✕ as `0x130`. The tool reproduces the layout's numbering (an Android 10
  phone); `python test\uipad.py compare <event>` measures a real pad when one is at hand.

## Using the pads in a case

A case talks to `test/pads.py`, never to `adb` or to the broadcast, and it asserts what the system
reports rather than what the tool says it sent.

```python
import pads

with pads.lab().slot("ds4", 1) as pad:
    pad.press("cross")
    assert "BTN_EAST" in pads.lab().classify("ds4")["KeyState (pressed)"]
```

- `pads.lab()` raises `Absent` with a reason when there is no emulator, no root or no `/dev/uinput`;
  the fixture turns it into a skip that names the missing piece. Never a pass, never a hang.
- `with lab.slot(kind, n) as pad` attaches on entry and detaches in `finally`, so a failing case does
  not leave a ghost pad behind for the next one.
- `press`, `release`, `tap(hold=0.26)`, `stick`, `trigger`, `hat`, `reset` say what to do;
  `state()` reads the tool's own view, `classify(kind)` and the device's `KeyState` / `AbsState` read
  the system's. Only the second kind is evidence — `state()` proves bytes were written, nothing more.
- A device is found by vendor and product, not by input id: the id shifts between boots.
- Classify first. A device that is present but reported as `KEYBOARD` is a wrong layout, and every
  later assertion fails for a reason that has nothing to do with the code under test.
- `test/test_uipad.py` is the worked example (six cases). It is a bench tool's own suite, not part
  of the gate: run it by hand like the app's own unit cases.

The bench is also how hot-plug is tested on the product side: attaching and detaching a slot makes
a device appear and disappear exactly as a cable does, and `test/bdd/features/pad_hotplug.feature`
reads the home screen across it. A pad lives as long as the bench's process, so `pads.Lab` opens
the bench's own screen — a scenario has to put DSiPad back in front before reading the screen, and
the fixture detaches every slot first so a leftover pad cannot make "the card went away" pass for
the wrong reason.

```
.\gradlew.bat :simpad:testDebugUnitTest              # the key tables against the golden file
python -m pytest test\test_uipad.py                   # the system's view, on a prepared emulator
```

The gate stays out of both on purpose: `:simpad` is a tool that produces pads, and a pad suite that
needs an emulator must not decide whether the product ships.

## Report

Every runner writes one format, `test-results/v1`: one JSON object per line under
`out/test-results/*.jsonl`. JUnit 5 writes through `JvmResults`, pytest through
`test/conftest.py`, and the device scripts write their own file. `gate.py` merges them into
`merged.json` and validates every row. No runner owns a private format and no second report is
generated.

A record carries `id`, `case_id`, `name`, `title`, `description`, `status`, `duration_ms`, `layer`,
`mounts`, `labels`, `behaviors`, `scenarios`, `skip_reason`, `attempt`, `error` and `source`.
`status` is `passed / failed / skipped / pending`; a skipped row must carry `skip_reason`.
`case_id` is stable across runs and unique within one run, `id` names one execution. The merge is
strict: a malformed row, a duplicate id, an empty `description` or a suite id missing from
`test/behaviors.json` stops the gate instead of being filtered out. `merged.json` also carries
`spec_hash`, `level` and `started_at`, so a result can say which declaration and which gate it
was measured against.

Maintenance actions are not cases: a test that re-freezes a golden file carries `@Tag("opt-in")`
and Gradle excludes the tag, so it neither runs nor shows up as a skip. "Skipped" has one meaning
— this machine cannot run it.

Every run is also appended, outside the repo, to the directory named `history.dir` in
`AGENTS.local.md`: one SQLite row per case plus the raw JSON. Flakiness and "this case has never
failed" only exist across runs, so `python test\history.py --report` is where those questions are
answered. Recording a run never fails the gate.

`python test\deadcode.py` looks for two shapes, not one. `deadcode` counts members nobody reads;
`unwritten` counts fields that are read but never assigned — the shape a declared-but-never-created
view takes, where the compiler is silent and every caller checks `== null` and returns. `unwritten`
is reported and counted but does not fail `--check` yet; `--strict-writes` makes it fail. Items in that
list are decided one by one: either the code that assigned them is missing, or they go.

Suite coverage reads `merged.json`. `test/behaviors.json` declares each test suite (id, name,
level, `decision`, optional `stage`, and the label values that join it); `test/behaviors.py` counts
cases per suite; `gate.py` prints the judgement to the console. Cases are never
listed by name: one joins by carrying a key as `epic`, `feature`, `story`, `suite` or `sub_suite`,
or an explicit `behavior` label equal to the id (the field name is legacy; its value is a suite id).
`decision` is `test` (needs a case), `accept` (decided not to) or `blocked` (waiting on hardware);
a `stage` later than the running gate is reported as `本阶段未执行`, not as a gap. Only `test` gaps
fail `pre-release`, because lower levels never run the device layers. `blocked` must carry an `until`
date — the day it passes, the entry counts as a gap again and `pre-release` fails, so the waiver cannot
become permanent by being forgotten. The report is automated only: manual checks are not a row and
never count as a pass.

There is one human-facing output: the `== 自动化测试 ==` block `gate.py` prints. No file, no HTML
page, no report framework. If a reader wants detail, `merged.json` is the detail.

Two machine-readable files are written beside it, both from the same merged rows and neither part of
the verdict. `out/test-results/junit.xml` is what CI and editors read: `failed` becomes `<failure>`,
a skip keeps its reason as the message, and a case with no result at all (`pending`, or a declared
behaviour this stage never reaches) goes into a `未执行` suite as `NOT_RUN`. Nothing is ever written
as a passing testcase to fill a gap. The console split `可离线 / 需在场` keeps the two denominators
apart — a green pre-commit says nothing about the device layers, and the count must not imply it does.

`behaviors.json` also carries `chain`: the causal path (key → outbound packet → daemon receive →
rdmfi injection → screen) crossed with the failure shapes that actually bit us, each cell naming the
suite that would catch it. The console prints it with a filled count, and an empty cell is a stated
risk rather than a missing detail. A suite that exists but has no case at this stage prints as
`·suite`, so "nobody guards this" and "not run yet" never look the same.

`layer` records what a case needs to run. It is a sort key, not a coverage claim.

| layer | Size | What runs there | Fake allowed |
|---|---|---|---|
| `unit` | small | JVM cases in `android/test/*.java`, no Android, no socket | yes, in memory |
| `contract` | small | `test/test_contract.py`, `test/test_hook.py`, `test/test_junit_xml.py`: generated artefacts, contrast, the shape of a result | n/a |
| `loopback` | medium | `test/test_fakeipad.py`, the daemon's receive path against a fake socket | yes, the socket |
| `bdd-single` | small | one device, one side of the wire, `-m small` | device only |
| `bdd-module` | medium | JVM cases whose `@Epic` is a `BDD · ` layer: a `Transport` fake stands in for UDP | yes, the wire |
| `bdd-cross` | medium | two devices, real packets, `-m medium` | no, the wire is the subject |
| `device-emulator` | medium | AVD boots, package install, cold start | AVD, not a phone |
| `device-real` | large | iPad daemon, port answers, phone version | no |
| `build` | medium | APK package and version checks | n/a |
| `ui` | large | 26 device UI cases, texts and layout | no, pixels are the subject |
| `ui-ipad` | medium | `ios/DsiPadUITests` on a simulator, driven by `test/ipad_ui.py`: a control is found, tapped, and the screen read back | no, a real tap |

`suite` is the machine (`iPad 12.5.8`, `PBDM00 / 10 (API 29) / <serial>`,
`Android 8.0.0 (API 26)`), and every case also carries a `device` parameter. `test/conftest.py`
maps a pytest module to its layer, `test/bdd/conftest.py` sets `bdd-single` or `bdd-cross`,
`JvmResults` derives the layer from `@Epic`, and the device scripts write it directly. Moving a
case between layers means moving the annotation or marker in the case, not editing `gate.py`.

The size names come from *Software Engineering at Google*, but the boundary here is our own
(project-defined): a case is small when it needs no device or exactly one, medium when it needs
two machines or a lab AVD, large when it asserts on pixels or on a device that has to be physical.
Google would file `bdd-single` as medium, since it still opens a socket to real hardware; the label
says "one machine", not "hermetic".

A skip is always recorded as skipped, never as passed. `gate.py` writes
`out/test-results/run.json` for the run's own metadata.

A suite writes those skips itself. `device_ui.py` with no phone on adb reads the `@Test` methods
off `android/app/appTest` and writes one skipped record per case, because a suite that writes
nothing is indistinguishable in the report from a suite nobody wrote cases for. `test/bdd/
test_phone_ui.py` declares its scenarios one at a time instead of through `scenarios()`: a phone
that is missing skips inside a step fixture, before `pytest_bdd_after_scenario` can stamp the
title and description, and a skipped row with neither cannot say what was skipped.

CI is `.github/workflows/test.yml`: Ubuntu, `--level pre-commit`, report to gh-pages. A second job
boots API 31 / 33 / 34 / 35 / 36 emulators and runs `InstallSmokeTest` only — package, version,
debuggable — because that is what an API bump breaks; the interaction cases need real hardware.
Real-device suites never run there.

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
- Generated files are never hand-edited. `core/Proto.java`, `ios/proto.h` and `ios/devices.h`
  stay committed because the iPad has no Python to regenerate them at install time; `t_*.jpg`,
  `bg_*.jpg` and reports are generated and not committed. Change the source and regenerate.
- Naming: `PascalCase` classes, `camelCase` methods, `SCREAMING_SNAKE` constants. Wire tokens live
  only in `protocol.json`.
- Comments explain why — what broke, what was tried — not what the line does. No dead code, no
  commented-out blocks.

## Map

```
protocol.json          ports and wire tokens, generated into both sides
devices.json           device identifier -> market name (iPad/iPhone/iPod), generated into ios/devices.h
android/build.gradle   Gradle project: app, androidTest, JVM unit tests
android/app/src/**/core/   pure logic: stick, protocol, key dedupe, outbound plan and booking
android/app/src/**/        UI: PadBus, pages, themes, accessibility service
android/test/              unit and integration cases
ios/DsiPad/                UI app (UIKit, port 9000, theme images)
ios/DsiPad.xcodeproj       app target plus DsiPadUITests; simulator only, see below
ios/rdmfi.m                RetroArch tweak
ios/proto.h                generated, do not hand-edit
ios/devices.h              generated, do not hand-edit
assets/themes/             theme sources: <key>.android.jpg, <key>.ios.jpg
android/simpad/            bench tool: four kernel-level pads through /dev/uinput, own package
test/                      gate.py, test_contract.py, test_device.py, test_apk.py, device_ui.py,
                           install_apks.py, localenv.py, emutray.py, test_emulator.py, uipad.py,
                           pads.py (case-facing facade), test_uipad.py
site/                      landing page, en and zh; published with wrangler, see Site
dist/v<version>/           release archive
```

Themes: edit `assets/themes/` and run `python scripts/make_themes.py`. Never edit the generated images.
`ios/DsiPad/build.sh` installs `assets/*.jpg` together with the binary, so the art on the iPad and
the code that names it come from one build; installing the binary alone leaves the previous art in
the bundle and picking a theme changes the colours but not the painting.

## Product behaviour

- Sticks are 8-way. No easing, no analog output.
- Combos bind L1 plus the four face buttons. Holding R1 changes direction, left by default. L2 is unused.
- HUD latency colours: the pill on the iPad shows under 10 ms green, up to 16 ms yellow, above
  16 ms red. The phone does not read `PONG`, so it shows no latency at all.
- Themes sync both ways; switching one changes the font colours too.
- Mapping is stored per controller, not per slot (`map@<owner id>`, owner being the `own<n>` entry
  such as `phys:hw:11`): moving a pad from P3 to P1 keeps its table, which is what the mapping page
  promises on screen. A slot with no owner yet falls back to `map<n>`, and reads fall back to that
  old key so an upgrade does not lose a table. Twelve comma-separated targets, read at send time:
  the physical button at index i sends bit `cur[i]`, and press and release go through the same
  table — mapping only the press leaves a bit lit after the finger is gone.
- The mapping page writes on the pick, not on the button: choosing a target persists the twelve
  cells immediately and lights 「已保存」. The save button does the same thing and then closes the
  page, so a user who edits and presses back does not lose the edit. That page also reports where
  its rows, chips and save button are in `files/page.json` (`rowY`, `keyXy`, `saveXy`), because its
  layout follows the window height and any coordinate written by hand goes stale.
- With the accessibility service off, the phone home screen keeps a bar reading 需要开启无障碍接受手柄消息
  under the one-line intro, and tapping it opens the system accessibility page. The bar comes after
  the intro on purpose: a task reads as a subtitle and gets skipped when it is above the explanation.
  `am force-stop` and every install clear that switch, so the bar is the only thing that says so:
  the service-off case looks exactly like a dead pad (cards green, heartbeat fine, no keys on the wire).
- Android UI uses plain text buttons, no borders, no fills.
- There is no start or stop. Muting a slot is labelled `P空` ("slot unused", the literal UI text). Before an address is bound, not one
  packet may leave the phone.



