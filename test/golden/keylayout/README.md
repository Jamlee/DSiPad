# Key layouts

Verbatim copies of the key layouts AOSP ships in `frameworks/base/data/keyboards/`. They are what
`scripts/gen_pad_codes.py` reads; `test/golden/pad_codes.txt` is generated from them and is what
`PadCodesTest` asserts against. Do not edit them — they are evidence, not configuration.

Both were diffed against `/system/usr/keylayout/` on an Android 15 emulator (API 35, kernel
`6.6.57-android15`) and came out identical, so they describe what that system actually applies.

- `Vendor_054c_Product_09cc.kl` — DualShock 4. Apache-2.0, copyright The Android Open Source Project.
- `Vendor_054c_Product_0ce6.kl` — DualSense. Same licence.
- `Vendor_054c_Product_0df2.kl` — DualSense Edge. Same licence.
- `Vendor_045e_Product_0b12.kl` — Xbox One S Bluetooth pad. Apache-2.0, same.
- `Vendor_045e_Product_02d1.kl` — Xbox One (2013) over USB. Same licence.

All were diffed against `/system/usr/keylayout/` on an Android 15 emulator (API 35, kernel
`6.6.57-android15`) and came out identical, so they describe what that system actually applies.
The five files were copied from that emulator's own `/system/usr/keylayout/`.

The DualSense pair is the one place where a shared table would be wrong: `0ce6` and `0df2` are
written for `hid-playstation`, which hands the face buttons out in the generic Linux order (✕
`0x130`, □ `0x134`), while the DS4's layout keeps `hid-sony`'s legacy order (□ `0x130`, ✕ `0x131`).
Two tables, one step apart.

## The kernel half

A layout only says how a kernel number is named. Which number a physical pad produces is the driver's
decision, and for one of the two models the two do not agree:

- **Xbox**: `drivers/input/joystick/xpad.c` reports A as `BTN_A` (304), X as `BTN_X` (307), Y as
  `BTN_Y` (308) — the numbers the layout names. Nothing shifts.
- **DualShock 4**: the layout's numbering (`0x130` □, `0x131` ✕, `0x132` ○, `0x133` △) matches the
  legacy `hid-sony` driver, which handed the HID button bits out in report order. The current driver,
  `drivers/hid/hid-playstation.c`, reports ✕ as `BTN_SOUTH` (0x130) and □ as `BTN_WEST` (0x134) —
  the generic Linux gamepad order, one code apart from what this layout expects.

`simpad` reproduces the numbering the layout was written for: that is what an Android 10 phone has,
which is the device DSiPad is measured on. A kernel with `hid-playstation` reports a real DS4 one code
apart on the four face buttons; that combination is not reproduced, and
`python test/uipad.py compare <event>` measures it when a physical pad is at hand.