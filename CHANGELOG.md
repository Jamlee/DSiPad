# Changelog

All notable changes to DSiPad are listed here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and versions follow
[Semantic Versioning](https://semver.org/spec/v2.0.0.html).

Versions start at 0.1.0, the first public release. That section lists everything up to it; later
sections list only what changed since the one before.

## [0.4.2] - 2027-01-01

### Changed

- Combos now start off (`Cfg.combo()`), not on. With the macro armed, a shoulder is the combo modifier and a face press under it never reaches the wire: L1+△, the shortcut a game expects, came out as a macro call instead, and with nothing bound in that slot it came out as nothing at all — which reads as a broken L button. Almost nobody binds a combo, so a new install forwards every shoulder and every face press, and the combos page is the only place that turns the macro on. An install that never touched the switch has no stored key and lands on off too; one tap on the switch — `Combos: Off` on the English page, the matching Chinese switch on the Chinese one — brings the old behaviour back.

## [0.4.1] - 2026-12-30

### Changed

- The global stick dead-zone now starts at 0.10 (`Cfg.DEFAULT_BAND`) instead of 0. A pad at rest reports a few thousandths, and with the band off those went to the iPad and walked the character. 0.10 is below what a thumb pushes on purpose, so it costs no input; dragging the slider to 0 still turns the band off for a pad, and each pad's own band still overrides the global one.

### Fixed

- Closing a pad from its card now takes it off the wire. Closing used to remove only the card and its port: the slot stayed, the kernel kept delivering the pad's keys, and the next press built the slot again, so the game stayed playable on the iPad. Closing now releases the slot and says `GONE`, and the key, stick and touchpad paths refuse a device the card closed.
- Combos arm on R1 as well as L1. The modifier was read from the mapped bitmap, so R1 alone never armed a combo even though the mapping page says holding R1 switches the attack to the right. It is read from the physical shoulder now, which is also what the on-screen pad already did — a saved map that moves L1 or R1 can no longer disarm every combo on that pad.

## [0.4.0] - 2026-12-30

### Added

- A Joy-Con pair works as one pad. The two halves are separate Android devices; the left half writes the left stick and ZL, the right half writes the right stick and ZR, and both land in one slot with one port and one map. Losing one half leaves the other on its same port.
- With two right halves in range the pair's card offers a `Right` button to pick the right half: one player holds one left half, and which right half belongs to it is the user's call, not the sweep's. The choice is remembered per left half by stable id, so the same hand comes back after unplugging. Only a Joy-Con pair shows the button.
- A right Joy-Con half is half a controller: it is drawn as a quiet line (`Right half only`), never as the drawn card, and it shows no port chip. It holds no port whether it is waiting to be picked or alone in range, so the P row only ever lists real players. Unused right halves stay listed under every real card — hiding them made a connected controller look like one whose Bluetooth had failed — and the line cannot be promoted, take a port, or react to a tap.
- The pick-right sheet can clear the pick (`Clear the pick`). Clearing unpairs for real: the right half is released, the left half stays single and the sweep leaves it alone until a hand is picked by hand; in that state the same row reads `Pair automatically` and lets the sweep pair it. Deleting the remembered id alone re-paired the same hand on the next frame, which looked like the button did nothing.
- A single Joy-Con is admitted. It has one stick, and the old rule asked for two, so a half pad never appeared at all.
- Switch Pro Controller, Xbox One S/X, Series X|S and Elite 2 are recognised by vendor and product id, with the pad name as the fallback when Bluetooth reports `0`.
- `docs/CONTROLLERS.md`: what is read from a pad, the Android version each model needs, and the three layers of simulation.
- Both READMEs list the supported models in one table: connection, the Android level that model needs, and how the row was checked — in hand, simulated, or waiting on a report. The site's requirements box names the RetroArch and PPSSPP builds the setup was tested against.
- A Joy-Con half starts with △ and □ exchanged (`KeyMap.FACE_SWAP`, from `PadKind.defaultMap`). AOSP gives neither half a key layout, so the face buttons arrive on the generic layout's bits and the top button would be □. The table is a starting point: a saved map still wins, and the mapping page loads the same resolved table so the twelve cells show what the pad sends.
- `android/simpad` simulates every model the app knows, each with the vendor and product id the physical pad reports: DS4, DualSense, DualSense Edge, Xbox Wireless, the 2013 Xbox One, Elite 2, Switch Pro, Pro Controller 2, Joy-Con L/R and Joy-Con 2 L/R. Keys come from the key layout Android ships for that id, so a DualSense's ✕ lands on `0x130` while the DS4's is on `0x131` — the same table would swap ✕ and □. A slot also shows as a floating window: the chosen model's keys, a stepping d-pad, and a knob per stick that returns to centre on release.
- `android/simpad` keeps a pair in its generation: a Joy-Con 2 pair is built from `057e:2067` and `057e:2066`, not from the first generation's ids. `model <slot> <name>` sets a row without building it, which is what the screen's model button does, and `half <slot> <left|right> [model]` takes the model for a row that was never set.
- Joy-Con 2 and Switch 2 Pro are read over Bluetooth LE by the app itself, from the Bluetooth gamepad screen in Settings. Android has no driver for them, so they never become an `InputDevice`; the app scans for Nintendo advertising data, reads the stick calibration from the pad's flash, subscribes to the input characteristic and decodes the report into a normal slot, where ports, mapping tables and the HUD work as for any other pad. **Not verified on hardware**: the layout is public reverse engineering, and refused frames are logged with their report id and bytes.

### Changed

- The build floor stays Android 8.0 (`minSdk 26`, as shipped through 0.3.1) while `targetSdk` moves to 28 (Android 9), which is the behaviour the app is now compiled and tested against. A model's own requirement is separate and stays in `docs/CONTROLLERS.md`.

### Fixed

- `android/simpad` shows a Joy-Con pair as one player: one row, one P, and Split takes both halves down. A press is handed to the half that declares the control and each knob writes its own half, so R, ZR and the right stick stop being grey once the second half is built. The right half still occupies a slot — the kernel really does have two devices — but its row and its change-slot button are skipped.
- Each family's sticks and triggers are read from the axes its own key layout names, instead of one fixed pair for every pad. The old pair happened to read DS4 and Xbox correctly and would have read the Switch pads wrongly: on a Switch pad the right stick is `Z/RZ` and ZL/ZR are keys with no axis at all.
- A pad whose stick is not on X/Y is admitted. The right Joy-Con reports `Z/RZ` and no X axis at all, and the admission rule asked for a -1..1 X range, so that half never appeared and a pair never merged.
- A merged pair stays merged. Whether the other half is still there is now asked of the device table, not of the slot table; the merged half has no slot of its own, so the old check found it missing on every scan, split the pair, adopted it again and reset the port twice a second.
- One admission rule for all three entry points (`isPadDevice`, the device scan, `adopt`). A device can no longer be admitted by one path and dropped by another.
- `android/simpad`: a bare `reset` clears every pad. It has no slot argument, so reading the slot first threw on an empty argument list and skipped every verb after it — the scenario line `reset; half 1 left` stopped after `reset`.
- A card's 40 ms refresh clock no longer stops when its slot is empty. A card drawn before its slot existed never lit a key again until the screen was re-attached.
- `android/simpad` gains a Lock button on the floating window. A finger resting on that window stops the app underneath from showing the frame it has just drawn — the press still reaches it, the card behind just never shows it — so measuring a press there always read as dead. Latched, one tap holds the key down and a second tap releases it, and the finger is gone by the time the card repaints.

## [0.3.1] - 2026-12-28

### Added

- The board ends with the installed build, `v0.3.1`, read from the package itself. Nothing else on the phone stated which version was on it.
- The mapping, settings, theme and log pages close themselves when a pad button is pressed or a pad goes away, so the board is back in front the moment play resumes.
- A FAQ link on the version line, opened inside the app. It answers the one question that keeps coming back: why the accessibility switch needs turning on again, and which ROM settings stop it being cleared.

### Fixed

- A controller keeps its port across reconnects. The phone filed a pad under the Android device id, which is handed out again on every pairing, so the slot was forgotten and had to be picked again each time.
- A controller keeps its map across reconnects, and can no longer inherit another pad's map: the descriptor is the id now, and the old `phys:hw:<number>` records are renamed onto it the first time that pad is seen.
- The card id sent to the iPad is built from the same stable key, so the iPad no longer rebuilds the card after a reconnect.
- A row nobody set can no longer appear in the map table. A table filed under the slot number (`map0`) predates per-pad maps and cannot be attributed to a pad, so it is no longer handed to whichever pad holds that slot — it is dropped once instead. The reported shape was ✕ pointing at R1 on a pad that was never mapped.

## [0.3.0] - 2026-12-11

### Added

- PPSSPP joins RetroArch as an injected target: its own loopback port (9004), handlers bound to P1 only, and a per-burst coalesced element so the PSP game receives input.
- Per-pad stick dead-zone: a global band defaults off, and each pad can set its own, which overrides the global when present. The band zeroes idle samples near the origin; values outside it pass through as analog. No centering or 8-way snap.
- The PS / Xbox key opens the RetroArch / PPSSPP target chooser on the iPad app; picking remembers the choice. From a target app the same key returns to the board; on the board it toggles the chooser.
- Heartbeat registration: the injected tweak reports its loopback frame port to the daemon, and the daemon forwards a target only while its heartbeat stays fresh.

### Changed

- The tweak queues one main-queue pass per burst and dispatches the moved element to the owner handler; PPSSPP collapses every slot onto P1.
- The HUD pill follows the host bounds after a rotation; SEL/STA are drawn on the cards, and the main activity is singleTask.
- The probe publishes state atomically and prefers the focused root; BACK maps to SELECT.

### Removed

- The relay switch and its probe field: forwarding is gated on the target heartbeat instead.

## [0.2.0-beta.1] - 2026-12-10

### Added

- 13 themes, synced both ways: switching one changes background, colours and fonts on both ends. The picker is a thumbnail grid instead of a button row.
- Combos as one package: L1 plus the four face buttons, mirrored left/right while R1 is held. Six presets for Knights of Valour: 3-hit, up-slash, jump attack, crouch attack, dash, back-dash.
- The PING/PONG reply, so RetroArch's latency overlay has a number: green under 10 ms, yellow up to 16 ms, red above.
- Plain text buttons in the UI, no borders or fills; black screen mode with a long-press progress bar.
- Tooling: `scripts/ipad.py` (`status`, `ra restart`, `ra stop`, `log`, `tweak install`, each with a bounded wait and a named exit code) and `tools/macro-pad/` (send the same combo packets from a desk, in the phone's own notation).

### Changed

- Read pads without root: the accessibility service is enough, no `adb shell` daemon, plus a keepalive channel.
- Sticks are 8-way with no easing. The neutral band is the flat range the pad declares, padded by one raw step when it declares none; RetroArch still owns its own dead zone.
- Scan survives the lock screen and keeps the slot; OPPO phantom pads are filtered out; the reply carries the iPad model and OS version.

### Fixed

- A pad at rest read as full deflection down-right, so the character walked on its own and RetroArch's menus could not be driven.
- Pressing a combo produced nothing: the packet was built on the UI thread, where the socket call is refused outright.
- A long combo was cut on the iPad side at 256 bytes, losing its last hits.
- Combo timing: an attack is held and released 153 ms each, which is what the game accepts; the earlier 51/34 ms pair came out as a 2-hit combo.
- Theme picks: the background did not follow the pick, a second pick lost the phone addresses, and a phone returning from the background kept the old theme.
- The iPad card list carried offline cards and emoji, and the card text was too low in contrast.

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
