# Changelog

All notable changes to DSiPad are listed here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and versions follow
[Semantic Versioning](https://semver.org/spec/v2.0.0.html).

Versions start at 0.1.0, the first public release. That section lists everything up to it; later
sections list only what changed since the one before.

## [0.2.0-beta.1] - 2026-12-06

### Added

- BDD suite `test/bdd/`: one Gherkin feature per user-visible interaction, steps driving real hardware over `plink`/`adb`, wired into the pre-push and pre-release gates.
- 13 themes, synced both ways; switching one changes fonts and colours. The panel is a thumbnail grid instead of a button row.
- Combos ship as one package: L1 plus four face buttons, mirrored left/right while R1 is held. Fixed keys delivered twice by the dual path.
- Plain text buttons in the UI, no borders or fills. Black screen mode, and a long-press progress bar for screen-off.
- Added the PING/PONG reply, so the latency overlay in RetroArch has a number.

### Changed

- Read pads without root: the accessibility service is enough, no `adb shell` daemon, plus a keepalive channel.
- Sticks are arcade 8-way with no easing, and no dead zone either: RetroArch owns that setting, so the phone reports every bit off centre instead of filtering drift twice.
- Scan survives the lock screen and keeps the slot; OPPO phantom pads filtered out; the reply now carries iPad model and OS version.
- `protocol.json` is the single source for ports and wire tokens; theme images are generated from one source per theme.
- Tests and gate: every script rewritten in Python, JUnit 5 plus behaviour scenarios on the Java side; three gate levels, pre-commit / pre-push / pre-release; GitHub Actions runs pre-commit and keeps `out/test-results` as a workflow artifact for seven days.
- Device suites: an APK is reinstalled only when its sha256 differs from the installed one, and when ColorOS refuses `adb install` the script installs through the phone's own file manager, so no lock-screen password is involved. `gradlew deviceTest` is the single command for the loop. The PING case is budgeted against the link's measured ICMP floor instead of a fixed 200 ms.
- The device UI suite is bound to one phone model, OPPO R17 Pro `PBDM00` on ColorOS V7.1 (Android 10): the installer drives that ROM's screens, so any other model exits 2 with the reason instead of tapping blind. `docs/build.md` gives the by-hand route for another phone.

### Fixed

- UI cases: a capture taken on the first frame made two different pages look identical. Screenshots now wait for the page to settle, and the P1/P2 threshold matches the measured difference of the profile number alone.
- File-manager install: the confirm button on the ROM's install page is drawn and has no accessibility label, so no text tap reached it and the install waited for a human. It is now tapped by position, and the package on the phone decides when the install is done.
- iPad theme index is stored in `Documents/dsipad.theme` as well as defaults. `NSUserDefaults` does not persist on this device, so a picked theme was read back as the old one and the background never followed the pick.
- Rebuilding the root screen after a theme or language change goes through one `PadVC rebuildRoot` path instead of each caller's own window lookup. A second pick used to land on a controller that no longer owned a window: the index was saved, the screen was not repainted, which is what "switched the theme, the background stayed" looked like. Retired controllers now invalidate their timers in `dealloc`.
- The device table (and with it the phone IPs) survives an in-process rebuild, so a second pick still knows where to send `THEME`. It is only seeded once per launch.
- A phone that was in the background when the theme changed asks `THEME?` on return and the iPad answers with the current key, so both ends meet again without a restart.

## [0.1.0] - 2026-12-03 · first public release

### Added

- **Path**: pad (DS4 / Xbox) → evdev → UDP → fake MFi → RetroArch, which sees a native MFi controller.
- **Ports**: bind by name or Bluetooth MAC to P1–P4, same name returns to its slot; unbound pads take the lowest free slot.
- **Hot-plug**: scans `/dev/input` every 2 s, grabs on plug, releases on unplug, tells the iPad about a slot change immediately.
- **Buttons**: 12-bit bitmap (✕○△□ / L1 L2 R1 R2 / L3 R3 / START SELECT).
- **Virtual pad**: self-drawn, multi-touch, 60 Hz, full-screen landscape; D-pad, face buttons, L1/R1, SELECT/START.
- **iPad side**: `dsipadd` owns 9000 and fans out two ways (raw to rdmfi, mirror to the UI); a suspended app does not stop the stream.
- **UI**: card list, latency overlay (under 10 ms green, up to 16 ms yellow, above 16 ms red), LAN scan for the iPad.
- **Two languages**: follows the system language, or set by hand.
- **Deployment**: the APK shipped `ds4net` and started it when root was available; without root one `adb shell` was needed. Jailbroken iPad: one `dpkg -i`.
