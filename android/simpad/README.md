# simpad

A bench tool that invents up to four kernel-level controllers, so DSiPad's pad handling can be
tested without plugging anything in. Not part of the product: separate package
(`com.jamlee.simpad`), no shared code with `:app`, and installing one does not touch the other.

Each slot is a real `/dev/uinput` device. Android classifies it by vendor and product, picks the key
layout that belongs to that model, and reports it to apps as `SOURCE_GAMEPAD | SOURCE_JOYSTICK` —
the same object a Bluetooth pad becomes. Five models:

| slot model | ids | key layout Android applies | stick(s) | triggers |
|---|---|---|---|---|
| `ds4` | `054c:09cc` | `Vendor_054c_Product_09cc.kl` | left `X`,`Y`; right `Z`,`RZ` | `RX`, `RY` |
| `xbox` | `045e:0b12` | `Vendor_045e_Product_0b12.kl` | left `X`,`Y`; right `RX`,`RY` | `Z`, `RZ` |
| `switch_pro` | `057e:2009` | `Vendor_057e_Product_2009.kl` | left `X`,`Y`; right `Z`,`RZ` | keys only (`0x138`/`0x139`), no axis |
| `joycon_l` | `057e:2006` | `Generic.kl` (AOSP ships none) | `X`,`Y` | ZL is a key |
| `joycon_r` | `057e:2007` | `Generic.kl` (AOSP ships none) | `Z`,`RZ` — no X axis at all | ZR is a key |

The ids are what make the tool useful: claiming to be a DS4 means Sony's layout is applied, and that
layout numbers the face buttons differently from the generic one. Keys pressed through this app
therefore reach an app as the codes a real pad produces, not as a convenient imitation.

A half pad declares only what that half has, which is the point: `joycon_r` has no X axis, and an
app that insists on one never sees the right half. Attach both halves to stand in for a pair —
DSiPad merges them into one slot.

A slot also sets the device's `phys` to `simpad/slot<n>` (Android shows it as `Location`). That is
part of the identifier the framework keys an `InputDevice` on, and two pads of the same model are
otherwise identical — without it the framework merges them and four slots appear as two devices.

## Prerequisites

Opening `/dev/uinput` needs root and, on a stock SELinux build, a permissive policy for the app's
domain. On an emulator image:

```
python test/uipad.py prep
```

This runs `adb root`, makes `/dev/uinput` world-writable and sets SELinux permissive. A retail phone
cannot be prepared this way, and this tool is not meant for one.

## Driving it

```
python test/uipad.py install android\simpad\build\outputs\apk\debug\simpad-debug.apk
python test/uipad.py run "attach 1 ds4; attach 2 xbox"
python test/uipad.py run "down 1 cross; tap 1 options 120"
python test/uipad.py state
python test/uipad.py devices
```

The same line works as a broadcast, which is what an automated case uses:

```
adb shell am broadcast -n com.jamlee.simpad/.SimReceiver -a com.jamlee.simpad.CMD --es cmd "attach 1 ds4; down 1 cross"
```

Verbs: `attach <slot> [ds4|xbox|switch_pro|joycon_l|joycon_r]`, `detach`, `down`, `up`,
`tap <slot> <ctl> [ms]`, `stick <slot> lx ly rx ry` (-1..1), `trigger <slot> l t` (0..1),
`hat <slot> x y` (-1..1), `reset`, `state`. A half pad's one stick is its first pair: `stick 2 0.5 -0.6 0 0`
on `joycon_r`, because that half has no second pair to address.

Control names accept both vocabularies — `cross`/`a`, `circle`/`b`, `triangle`/`y`, `square`/`x`,
`l1`/`lb`, `l2`/`lt`, `start`/`menu`, `ps`/`guide`. A name is resolved per model, so a line written
for a DS4 still means the same physical button after the slot is switched to an Xbox pad.

`files/simpad.json` is the readback: per slot `on`, `kind`, and the current stick, trigger and hat
values. A test asserts on that file, not on the screen.

## Driving it from a case

A case does not send broadcasts; it uses `test/pads.py`, which owns the verbs, the cleanup and the
reading back.

```python
import pads

lab = pads.lab()                       # raises pads.Absent(reason) when no emulator / no root
with lab.slot("ds4", 1) as pad:        # attach on entry, detach in finally
    pad.press("cross")
    held = lab.classify("ds4")["KeyState (pressed)"]   # BTN_EAST
    pad.release("cross")
    assert "BTN_EAST" in held
```

- `press`, `release`, `tap(hold=0.26)`, `stick`, `trigger`, `hat`, `reset` are the verbs;
  `Slot.state()` returns the tool's own view of the slot.
- `Lab.classify(kind)` and `Lab.devices()` read the system: classes, key layout, controller number,
  `KeyState`, `AbsState`. Assert on these — `state()` only proves a byte was written.
- Look a device up by vendor and product, never by input id: the id changes between boots.
- Classify first. `KEYBOARD` instead of `GAMEPAD` means a layout problem, and everything after it
  would fail for the wrong reason.
- The suite is `test/test_uipad.py`, run by hand — it is not in the gate: a bench tool that invents
  devices should not hold up a product release. `pads.lab()` also checks the process that wrote the
  readback is the same one that is running, because an activity killed in the background takes its
  devices with it.

## Where the numbers come from

`test/golden/keylayout/` holds verbatim copies of the two layout files AOSP ships;
`scripts/gen_pad_codes.py` turns them into `test/golden/pad_codes.txt`, and
`PadCodesTest` holds these tables against it. Nothing here is a number typed from memory — the
layouts are the same files an Android system applies, and they were diffed against
`/system/usr/keylayout/` on an emulator to confirm it.

A layout only names kernel codes; which code a physical pad produces is the kernel driver's
decision, and for the DS4 the two disagree (see `test/golden/keylayout/README.md`). This tool
reproduces the numbering the layout was written for — the one an Android 10 phone has. To measure a
physical pad instead of assuming:

```
python test/uipad.py devices                  # find the physical node
python test/uipad.py compare /dev/input/event3
```

It prints the key and axis names only one of the two devices has, which is the fastest way to see a
shifted button table.

## Screen

Four rows, one per slot, with the model, attach/detach and a key panel. The screen exists for a
person: every verb above has a broadcast twin, so nothing automated needs to find a button.

Leaving the app closes every device. A device that outlives its app is worse than none — the product
keeps a card for it and the card never lights.