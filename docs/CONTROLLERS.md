# Controllers

What the app reads from a pad, what Android has to supply, and what simulation can and cannot show.

## 1 What the app reads

Three questions, answered in `core/` from a plain description of the device (`core/PadShape`):

1. **May it hold a port?** `core/PadKind.admits`: a gamepad or joystick source, at least one analog
   stick (`-1..1` on X), not a touchscreen or touchpad, not this app's own on-screen pad. One stick is
   enough, so a single Joy-Con is admitted.
2. **Which family?** `core/PadKind.family`: vendor and product id, then the name the pad prints.
   Bluetooth HID often reports vendor `0`. The family picks the axis table.
3. **Which axis feeds which channel?** `core/PadAxes.plan`: six channels (lx, ly, rx, ry, l2, r2), one
   axis each, `NONE` where the device has nothing. A channel the device lacks is left untouched, which
   is how two Joy-Cons share one slot without clearing each other.

A Joy-Con L and a Joy-Con R merge into one slot: the left half writes lx/ly/l2, the right half writes
rx/ry/r2, and the key map and the port belong to the left half's descriptor. When one half disconnects,
the other keeps the same port.

## 2 Pads and the Android version they need

`minSdk 26` (Android 8.0) is the floor of the build. `targetSdk 28` (Android 9) is what the app is
compiled and tested against. A model's own requirement is separate: the ROM's HID host must already
speak that pad's report descriptor, and the app can only read what the host exposes.

Axis names below are the ones Android presents after the ROM's keylayout renames the kernel axes. The
same kernel code is a different axis name on a different layout.

| Model | Connection | Android | State |
|---|---|---|---|
| DualShock 4 (CUH-ZCT1/ZCT2) | Bluetooth, USB | 10+ | Left X/Y, right Z/RZ, triggers on the axes the layout names LTRIGGER/RTRIGGER |
| DualSense (DS5) | Bluetooth, USB | 12+ for the full report; 9+ shows a generic HID pad | Same axes as the DS4, but the face buttons sit one code around: `Vendor_054c_Product_0ce6.kl` is written for `hid-playstation`, so ✕ is `0x130` and □ is `0x134`, the other way round from the DS4's legacy layout |
| DualSense Edge | Bluetooth, USB | 14+ | As DS5; `Vendor_054c_Product_0df2.kl` carries the same numbers. Back buttons and trigger stops are HID buttons the app does not map |
| Xbox Wireless (One S/X, Series X\|S) | Bluetooth, USB | 9+ | Left X/Y, right Z/RZ, triggers LTRIGGER/RTRIGGER; the layout moves the kernel's RX/RY onto the right stick |
| Xbox Elite Wireless 2 | Bluetooth, USB | 9+ | As Xbox Wireless. AOSP ships no layout for `045e:0b00`, so it runs on `Generic.kl`, which names the same numbers. Back paddles are not mapped |
| Xbox One (2013) | USB over OTG only | 9+ | `Vendor_045e_Product_02d1.kl` names the same numbers as the Bluetooth pad; triggers are axes, with no L2/R2 keys |
| Xbox 360 wired | USB over OTG only | 9+ | Generic HID table; the ROM's `xpad` decides whether the pad appears at all |
| Switch Pro (HAC-013) | Bluetooth, USB | 10+, if the ROM ships `Vendor_057e_Product_2009.kl` | Left X/Y, right Z/RZ, ZL/ZR are keys, no trigger axis and no HAT |
| Joy-Con (1st gen), single | Bluetooth | 9+, on `Generic.kl` | Half pad: one stick, its own half of the frame |
| Joy-Con (1st gen), pair | Bluetooth | as above | Both halves in one slot, one port, one map |
| Joy-Con 2, Switch 2 Pro, NSO GameCube Controller | Bluetooth LE, private protocol | 9+ | In-app BLE client (Settings → Bluetooth pads). Pro 2 and two Joy-Con halves decode their model frames; the GC controller has no documented model frame and rides the common input report. None of the three is verified on a real pad. Also works when something else already exposed the pad as HID (a charging grip, or a ROM that knows it) |

AOSP ships no key layout for the two Joy-Con halves (`Vendor_057e_Product_2006.kl` and `_2007.kl` do
not exist), so they arrive on `Generic.kl`. There the face buttons keep the kernel's own numbers:
`0x133` is `BUTTON_X` and `0x134` is `BUTTON_Y`, while Nintendo prints ✕ where Android expects △. So
the positions reach the wire swapped.

The correction belongs to the model, not to the user. `PadKind.defaultMap` hands both halves a table
with △ and □ exchanged (`KeyMap.FACE_SWAP`), every other family identity. The table lives on the slot
(`Slot.defMap`), not on the family, because merging a pair rewrites the family to `SWITCH_PRO` for the
axis plan while the layout Android gave each half, which is what decides the exchange, stays. A table
the user saves still wins, and the mapping page loads the same resolved table
(`Cfg.mapFor(port, PadBus.defaultMapOf(port))`), so the twelve cells show what the pad sends.

The ROM's keylayout decides the key codes, not the app. A pad whose `.kl` file is missing arrives with
the generic layout, and the face buttons land on the wrong bits. That is a property of the ROM, and it
is why the default has to be per model.

### 2.1 Which right half a pair uses

One player holds one left half, and the right half may be any of several in range. The sweep pairs a
left half with the first right half it finds. The card grows a `Right` button while a spare right half
is unpaired; only a Joy-Con pair gets that button, since every other pad is a single device.

The pick is remembered per left half, keyed on its stable id (`rh_<leftStableId>` in prefs), not per
port, so the same pair comes back after a replug. Choosing another right half releases the old one.

A right half is half a controller. It is drawn as a quiet line (`Right half only`), never as the drawn
card, and it carries no port chip. It holds no port either, waiting to be picked or alone in range: a
player is a left half with a right half chosen for it, or another pad entirely.

A right half that no pair uses is still listed, under every real card, because a controller in range
that the board does not show reads as one that failed to connect. Listing it does not promote it: the
line cannot become the drawn card, cannot take a port, and a tap does nothing.

The sheet also clears the pick (`Clear the pick`). Clearing is a real unpair: the right half is
released, the left half stays single and marked as "nobody has picked for me", and the sweep leaves it
alone. A single left half keeps the `Right` button, and in that state the row reads
`Pair automatically` and lets the sweep pair it.

A tap on a `uiautomator` bound is not a tap on the screenshot: the screenshot is scaled and the bounds
are pixels.

## 3 Second generation: Bluetooth LE, not HID

A Joy-Con 2 or a Switch 2 Pro Controller does not speak HID. It uses Bluetooth LE with Nintendo's own
pairing handshake and a packed input report (12-bit sticks, fields not aligned to bytes), and Android
has no driver for it. Two consequences:

1. When something else already turned it into a HID device (the charging grip `0x200e`, or a ROM whose
   Bluetooth stack knows the pad), it arrives as an ordinary `InputDevice` and everything in section 2
   applies, second-generation product ids included (`0x2067` left, `0x2066` right, `0x2069` Pro 2).
2. A bare pad never becomes an `InputDevice`. Reaching it means being a BLE GATT client in the app:
   scan for Nintendo manufacturer data, read stick calibration from the pad's SPI flash, subscribe to
   the input characteristic, and decode the report into the same slot a HID pad uses.

The app does (2) as well as (1). Settings → Bluetooth pads scans for advertising data under Nintendo's
company id `0x0553`, offers the pads it finds, and connects the one you tap. The connection fills a normal slot:
`HardwarePad.Slot.ble` marks it, its device id is a negative number nobody else hands out, and the
device-table sweep skips it. Those are the three places that would otherwise treat a pad Android cannot
see as a pad that has gone. Ports, mapping tables and the HUD then work as for any other pad.

**Not verified on hardware.** The UUIDs, command envelope, SPI addresses, button bits and 12-bit stick
packing come from public reverse engineering (`joy2-protocol`, `switch2-controllers`, and the SDL
`SDL_hidapi_switch2` driver), not from a pad in this project. The common report `0x05` and the three
per-model reports `0x07`/`0x08`/`0x09` are decoded; the model frames arrive on their own input
characteristic. The NSO GameCube controller (`0x2073`) has no documented model frame and rides the
common report; its C button and analog shoulder bytes have no destination in this app. Anything else is
logged with its id and first bytes, next to the calibration reads and any refused frame.

Once both subscriptions are in, the client sends the multicast feature's init and enable (`0x0c 0x02`,
`0x0c 0x04`) before reading stick calibration: a pad that has never been told to report may stay
silent, and a silent pad reads exactly like a broken one. The vertical stick sign follows the mainline
`hid-nintendo` driver, negated to the app's Android/evdev sign (push down positive); the horizontal axis
passes through unchanged. The stick offsets and the per-model frame layout are the parts to check on a
real pad first.

The decoder is pure, so its unit cases need no pad: every face button, both stick lanes, the common and
model report layouts, the 12-bit unpacking, the calibration parse, and the command and reply bytes are
pinned in `android/test/JoyCon2Test.java`.

## 4 What simulation can and cannot show

Three layers. Only the first needs no hardware.

| Layer | Tool | Shows | Cannot show |
|---|---|---|---|
| Decision | `android/test/*` on the JVM, fed a hand-written `PadShape` | Admission, family, axis per channel, merge and split | Anything the kernel does |
| Wire | `android/simpad` over `/dev/uinput` | A real `InputDevice` with a chosen name, vendor, product and axis set, and the whole app path reacting to it. Twelve models, each with the vendor and product a physical pad reports: DS4, DualSense, DualSense Edge, Xbox Wireless, the 2013 Xbox One, Elite 2, Switch Pro, Pro Controller 2, Joy-Con L/R and Joy-Con 2 L/R | Needs `adb root`, so a stock phone cannot run it. For a second-generation pad it shows the `InputDevice` path only: the real ones speak a private Bluetooth LE protocol and never reach the system's controller list, so the BLE client stays unit-tested |
| Protocol | `android/test/JoyCon2Test.java` on the JVM | The byte layout of the BLE report, the command frame, the reply match, the calibration parse and stick scaling | What the real pad sends. A wrong offset looks exactly like a correct one until a pad says otherwise |

`pad_axes` and `pad_kind` cases are the first layer: one case per family with a hand-written shape. The
golden case for a real model is a shape recorded from `dumpsys input`.

A pair of `057e:2006` and `057e:2007` slots in the wire layer is how the pair was checked without a
Joy-Con: two real `InputDevice`s, one with no X axis, and the app has to merge them, put both sticks in
one frame and split them again when one leaves.

The slots have a floating window (`float on`): one slot at a time, the keys of the chosen
model four to a row, a d-pad that steps and returns, and a knob per stick that reads out analog values
and returns to centre on release. It stays on top of the app under test. Keys the model lacks are greyed
rather than omitted, so the window says what the model is missing.

A Joy-Con row offers Build left and Build right instead of a single Build, because a pair is two
`InputDevice`s and the merge happens in the product. The left half takes the row's slot, the right
half the last free one, and the row says where it landed ("Right half attached (device at P4)"). A
failed build (no `/dev/uinput` permission, four slots full) is written on the window's status line,
which is the only place the window can report it.

The pair then reads as one player, on the screen and in the window: one row, one P, the half-build
buttons take a half at a time, Split takes both down, a press goes to the half that declares the
control (R, ZR and the right stick live on the right half), each knob writes its own half, and the
status line names the second half's stick `rx`, `ry`. The right half still occupies a slot and still
appears in `report()`, because the kernel really does have two devices, but that slot's row and its
change-slot button are skipped. That is also why the second half goes into the last free slot: the
visible players read 1, 2, 3 instead of jumping over the hidden row.
