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
| DualShock 4 (CUH-ZCT1/ZCT2) | Bluetooth, USB | 9+ | In daily use: left X/Y, right Z/RZ, triggers on the axes the layout names LTRIGGER/RTRIGGER |
| DualSense (DS5) | Bluetooth, USB | 12+ for the full report; 9+ presents as a generic HID pad | Implemented: same axes as the DS4 |
| DualSense Edge | Bluetooth, USB | 14+ | Same as DS5. Back buttons and trigger stops are HID buttons the app does not map |
| Xbox Wireless (One S/X, Series X\|S) | Bluetooth, USB | 9+ | Implemented: left X/Y, right Z/RZ, triggers LTRIGGER/RTRIGGER (the layout moves the kernel's RX/RY onto the right stick) |
| Xbox Elite Wireless 2 | Bluetooth, USB | 9+ | Same as Xbox Wireless. Back paddles are not mapped |
| Xbox One (2013) | USB over OTG only | 9+ | Generic HID table; not verified |
| Xbox 360 wired | USB over OTG only | 9+ | Generic HID table; the ROM's `xpad` decides whether the pad appears at all |
| Switch Pro Controller (HAC-013) | Bluetooth, USB | 9+ if the ROM ships `Vendor_057e_Product_2009.kl` | Implemented: left X/Y, right Z/RZ, ZL/ZR are keys, no trigger axis and no HAT |
| Joy-Con (1st gen), single | Bluetooth | 9+ (no layout of its own: `Generic.kl`) | Implemented as a half pad: one stick, its own half of the frame |
| Joy-Con (1st gen), pair | Bluetooth | as above | Implemented: both halves into one slot, one port, one map |
| Joy-Con 2, Switch 2 Pro | Bluetooth LE, private protocol | 12+ | Not supported: the pad is not a HID device, it needs a BLE stack and Nintendo's own report format |

AOSP ships no key layout for the two Joy-Con halves (`Vendor_057e_Product_2006.kl` and `_2007.kl` do
not exist), so they arrive on `Generic.kl`. There the face buttons keep the kernel's own numbers —
`0x133` is `BUTTON_X`, `0x134` is `BUTTON_Y` — while Nintendo prints ✕ where Android expects △. The
positions therefore reach the wire swapped, and a per-pad default map is what corrects it.

Android's keylayout decides the key codes, not the app: a pad whose `.kl` file is missing arrives with
the generic layout, and then the face buttons land on the wrong bits. That is a property of the ROM,
not of this app.

## 3. What simulation can and cannot show

Three layers, and only the first needs no hardware.

| Layer | Tool | Shows | Cannot show |
|---|---|---|---|
| Decision | `android/test/*` on the JVM, fed a hand-written `PadShape` | Admission, family, axis per channel, merge and split decisions | Anything the kernel does |
| Wire | `android/simpad` over `/dev/uinput` | A real `InputDevice` with a chosen name, vendor, product and axis set; the whole app path reacts to it | Needs `adb root`; a non-rooted phone cannot run it |
| Protocol | — | — | A private BLE protocol (Joy-Con 2) never becomes an `InputDevice`, so nothing above can fake it |

`pad_axes` and `pad_kind` cases in `android/test` are the first layer: each family is one case with a
shape written by hand, and the golden case for a real model is a shape recorded from `dumpsys input`.

The wire layer is how the Joy-Con pair was checked without a Joy-Con: two `android/simpad` slots
claiming `057e:2006` and `057e:2007` produce two real `InputDevice`s, one of them with no X axis, and
the app has to merge them, put both sticks in one frame and split them again when one is detached.
Both defects that run found — the right half refused for having no X axis, the pair split and
re-merged on every scan — were invisible in the decision layer, because neither shape is wrong; the
sentence that read them was.