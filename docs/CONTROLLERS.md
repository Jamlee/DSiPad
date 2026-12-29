# Controllers

What each pad gets on the phone, what Android has to provide for it, and what is left.

## 1. What the app reads from a pad

Three questions, answered in `core/` from a plain description of the device (`core/PadShape`):

1. **May it hold a port?** `core/PadKind.admits` — gamepad or joystick source, at least one analog
   stick (`-1..1` on X), not a touchscreen or touchpad, not this app's own on-screen pad. One stick
   is enough: a single Joy-Con is half a pad and is admitted as one.
2. **Which family?** `core/PadKind.family` — vendor and product id, then the name the pad prints
   (Bluetooth HID often reports vendor `0`). The family picks the axis table.
3. **Which axis feeds which channel?** `core/PadAxes.plan` — six channels (lx, ly, rx, ry, l2, r2),
   one axis each, `NONE` where the device has nothing. A channel the device does not have is left
   untouched, which is what lets two Joy-Cons share one slot without clearing each other.

A Joy-Con L and a Joy-Con R are merged into one slot: the left half writes lx/ly/l2, the right half
writes rx/ry/r2, the key map and the port belong to the left half's descriptor. Splitting them apart
(the other half disconnects) leaves the remaining half on the same port.

## 2. Pads, and the Android version they need

`minSdk 26` (Android 8.0) is the floor of the build, the same as 0.3.1; `targetSdk 28` (Android 9) is
what the app is compiled and tested against. A model's own requirement is separate: the pad needs a HID
host in the ROM that already speaks its report descriptor, and the app can only read what that host
exposes.

Axis names below are the ones Android presents after the ROM's keylayout renames the kernel axes, and
that is what the app reads: the same kernel code is a different axis name on a different layout.

| Model | Connection | Android | State |
|---|---|---|---|
| DualShock 4 (CUH-ZCT1/ZCT2) | Bluetooth, USB | 10+ | In daily use: left X/Y, right Z/RZ, triggers on the axes the layout names LTRIGGER/RTRIGGER |
| DualSense (DS5) | Bluetooth, USB | 12+ for the full report; 9+ presents as a generic HID pad | Implemented: same axes as the DS4, but the face buttons sit one code around — `Vendor_054c_Product_0ce6.kl` is written for `hid-playstation`, so ✕ is `0x130` and □ is `0x134` where the DS4's legacy layout has them the other way |
| DualSense Edge | Bluetooth, USB | 14+ | Same as DS5; `Vendor_054c_Product_0df2.kl` carries the same numbers. Back buttons and trigger stops are HID buttons the app does not map |
| Xbox Wireless (One S/X, Series X\|S) | Bluetooth, USB | 9+ | Implemented: left X/Y, right Z/RZ, triggers LTRIGGER/RTRIGGER (the layout moves the kernel's RX/RY onto the right stick) |
| Xbox Elite Wireless 2 | Bluetooth, USB | 9+ | Same as Xbox Wireless; AOSP ships no layout for `045e:0b00`, so it runs on `Generic.kl`, which names the same numbers. Back paddles are not mapped |
| Xbox One (2013) | USB over OTG only | 9+ | Implemented: `Vendor_045e_Product_02d1.kl` names the same numbers as the Bluetooth pad; triggers are axes, no L2/R2 keys |
| Xbox 360 wired | USB over OTG only | 9+ | Generic HID table; the ROM's `xpad` decides whether the pad appears at all |
| Switch Pro Controller (HAC-013) | Bluetooth, USB | 10+ if the ROM ships `Vendor_057e_Product_2009.kl` | Implemented: left X/Y, right Z/RZ, ZL/ZR are keys, no trigger axis and no HAT |
| Joy-Con (1st gen), single | Bluetooth | 9+ (no layout of its own: `Generic.kl`) | Implemented as a half pad: one stick, its own half of the frame |
| Joy-Con (1st gen), pair | Bluetooth | as above | Implemented: both halves into one slot, one port, one map |
| Joy-Con 2, Switch 2 Pro, NSO GameCube Controller | Bluetooth LE, private protocol | 9+ | Implemented as an in-app BLE client (设置 → 蓝牙手柄). The Pro 2 and two Joy-Con halves decode their model frames; the GC controller has no documented model frame and rides the common input report. None of these three is verified on a real pad. Also works when something already exposed the pad as a HID device (charging grip, or a ROM that knows it) |

AOSP ships no key layout for the two Joy-Con halves (`Vendor_057e_Product_2006.kl` and `_2007.kl` do
not exist), so they arrive on `Generic.kl`. There the face buttons keep the kernel's own numbers —
`0x133` is `BUTTON_X`, `0x134` is `BUTTON_Y` — while Nintendo prints ✕ where Android expects △. The
positions therefore reach the wire swapped.

That correction belongs to the model, not to the user: `PadKind.defaultMap` hands both halves a table
with △ and □ exchanged (`KeyMap.FACE_SWAP`), every other family identity. The table lives on the slot
(`Slot.defMap`) and not on the family, because merging a pair rewrites the family to `SWITCH_PRO` for
the axis plan while the layout Android gave each half — the thing that decides the exchange — stays.
A table the user saves still wins, and the mapping page loads the same resolved table
(`Cfg.mapFor(port, PadBus.defaultMapOf(port))`), so what the twelve cells show is what the pad sends.

Android's keylayout decides the key codes, not the app: a pad whose `.kl` file is missing arrives with
the generic layout, and then the face buttons land on the wrong bits. That is a property of the ROM,
not of this app — and it is why the default has to be per model.

### Which right half a pair uses

One player holds one left half; the right half may be any of several present. The sweep pairs a left
half with the first right half it finds, and the card grows a 选右 button while a spare right half is
still unpaired — only a Joy-Con pair gets that button, since every other pad is a single device.

The pick is remembered per left half, keyed on its stable id (`rh_<leftStableId>` in prefs), not per
port: the same pair comes back after unplugging. Choosing another right half releases the old one.

A right half is half a controller: it is drawn as a quiet line (`右半 · 等左手柄`), never as the
drawn card, and it carries no port chip. It holds no port either, whether it is waiting to be picked
or alone in range with no left half — a player is a left half with a right half chosen for it, or
another pad entirely.

A right half that no pair uses is still listed, under every real card, because a controller in range
that the board does not show reads as one that failed to connect over Bluetooth. Listing it is not
promoting it: the line cannot become the drawn card, cannot take a port, and tapping it does
nothing.

The sheet also clears the pick (清空，回到没选过). Clearing is a real unpair, not just a forgotten
note: the right half is released, the left half stays single and marked as "nobody has picked for
me", and the sweep leaves it alone — deleting the note alone re-paired the same hand on the next
frame and looked like the button did nothing. A single left half keeps the 选右 button, so a hand
can be chosen again; in that state the same row reads 恢复自动配对 and lets the sweep pair it.

A tap on a `uiautomator`-dumped bound is not a tap on the screenshot: the screenshot is scaled, the
bounds are pixels. Read the bounds before blaming the button.

## 3. Second generation: read over Bluetooth LE, not as a HID device

A Joy-Con 2 or a Switch 2 Pro Controller does not speak HID. It uses Bluetooth LE with Nintendo's own
pairing handshake and a packed input report (12-bit sticks, non-byte-aligned fields), which Android
has no driver for. Two consequences:

1. When something else already turned it into a HID device — the charging grip (`0x200e`), or a ROM
   whose Bluetooth stack knows the pad — it arrives as an ordinary `InputDevice` and everything in §2
   applies, second-generation product ids included (`0x2067` left, `0x2066` right, `0x2069` Pro 2).
2. A bare pad never becomes an `InputDevice`. Reaching it means being a BLE GATT client inside the
   app: scan for Nintendo manufacturer data, read stick calibration from the pad's SPI flash,
   subscribe to the input characteristic, and decode the report into the same slot a HID pad uses.
   That is a second input source, not another row in a table.

This app does (2) as well as (1). 设置 → 蓝牙手柄 scans for advertising data under Nintendo's company
id `0x0553`, offers the pads it finds, and connects the one you tap. The connection fills a normal slot:
`HardwarePad.Slot.ble` marks it, its device id is a negative number nobody else hands out, and the
device-table sweep skips it — those are the three places that would otherwise treat a pad Android
cannot see as a pad that has gone. Ports, mapping tables and the HUD then work as they do for any
other pad.

**Not verified on hardware.** The UUIDs, command envelope, SPI addresses, button bits and 12-bit stick
packing are taken from the public reverse engineering (`joy2-protocol`, `switch2-controllers`,
and the SDL `SDL_hidapi_switch2` driver), not from a pad in this project. The common report `0x05`
and the three per-model reports `0x07`/`0x08`/`0x09` are decoded; the model frames arrive on their
own input characteristic. The NSO GameCube controller (`0x2073`) has no documented model frame and
rides the common report; its C button and analog shoulder bytes have no wire destination in this
app. Anything else is logged with its id and first bytes, alongside the calibration reads and any
refused frame.
Once both subscriptions are in, the client sends the multicast feature's init and enable
(`0x0c 0x02`, `0x0c 0x04`) before reading the stick calibration: a pad that has never been told to
report may simply stay quiet, and a silent pad reads exactly like a broken one. The vertical stick
sign follows the mainline `hid-nintendo` driver: it is negated to the app's Android/evdev sign
(push down positive), while the horizontal axis is passed through unchanged. The stick offsets and
per-model frame layout are still the parts to check on a real pad first.

The decoder is pure, so its unit cases need no pad: every face button, both stick lanes, the common
and model report layouts, the 12-bit unpacking, calibration parse, and the command and reply bytes are
pinned in `android/test/JoyCon2Test.java`.

## 4. What simulation can and cannot show

Three layers, and only the first needs no hardware.

| Layer | Tool | Shows | Cannot show |
|---|---|---|---|
| Decision | `android/test/*` on the JVM, fed a hand-written `PadShape` | Admission, family, axis per channel, merge and split decisions | Anything the kernel does |
| Wire | `android/simpad` over `/dev/uinput` | A real `InputDevice` with a chosen name, vendor, product and axis set; the whole app path reacts to it. Twelve models, each with the vendor and product a physical pad reports: DS4, DualSense, DualSense Edge, Xbox Wireless, the 2013 Xbox One, Elite 2, Switch Pro, Pro Controller 2, Joy-Con L/R and Joy-Con 2 L/R | Needs `adb root`; a non-rooted phone cannot run it. For a second-generation Joy-Con or Pro Controller it shows the `InputDevice` path only: the real pads speak a private Bluetooth LE protocol and never appear in the system's controller list, so the BLE client stays unit-tested |
| Protocol | `android/test/JoyCon2Test.java` on the JVM | Byte layout of the BLE report, the command frame, the reply match, calibration parse and stick scaling | Whatever the real pad sends: a wrong offset looks exactly like a correct one until a pad says otherwise |

`pad_axes` and `pad_kind` cases in `android/test` are the first layer: each family is one case with a
shape written by hand, and the golden case for a real model is a shape recorded from `dumpsys input`.

The wire layer is how the Joy-Con pair was checked without a Joy-Con: two `android/simpad` slots
claiming `057e:2006` and `057e:2007` produce two real `InputDevice`s, one of them with no X axis, and
the app has to merge them, put both sticks in one frame and split them again when one is detached.
Both defects that run found — the right half refused for having no X axis, the pair split and
re-merged on every scan — were invisible in the decision layer, because neither shape is wrong; the
sentence that read them was.

The default map was checked the same way. Holding the right half's top button on a `057e:2007` slot
prints `slot … code=99 map=3->2 bits=0x4` from the app: `BUTTON_X` at the top arrives on bit 3, the
exchanged table sends it as △ on bit 2. Nothing in the JVM layer can show that, because the arrival
code is what the ROM's layout decides.

The slots also have a floating window (`float on`, or 悬浮窗 on the screen): one slot at a time, the
keys of the chosen model laid out four to a row, a d-pad that steps and returns, and a knob per stick
that reads out as analog values and returns to centre on release. It stays on top of the app being
tested, so a press there and the reaction there are one look apart. Keys the model does not have are
greyed rather than omitted, so the window says what the model is missing.

A Joy-Con row, on the screen or in the window, offers 建左 and 建右 instead of a single 建: a pair is
two `InputDevice`s and the merge happens in the product, so one button could only ever build one half.
The left half takes the row's slot, the right half the last free one, and the row says where it landed
(右半接上了（设备在 P4）). A failed build — no `/dev/uinput` permission, four slots full — is written
on the window's status line rather than dropped, because the window has no toast of its own.

The pair then reads as one player, on the screen and in the window: one row, one P, 拆 takes both
halves down, a press is handed to the half that declares the control (R, ZR and the right stick live on
the right half), each knob writes its own half, and the status line names the second half's stick `rx`,
`ry` because that is what it is for the player. The right half still occupies a slot and still appears
in `report()` — the kernel really does have two devices — but that slot's row and its `换槽` stop are
skipped, which is also why the second half is built into the last free slot: the visible players then
read 1, 2, 3 instead of jumping over the hidden row.