# DsiPad

The iPad UI app: launches RetroArch, shows the device cards with traffic and latency, opens settings.
Built for iOS 12.5.8 on an iPad4,4 under Chimera.

## Build

On a Mac, from the `DsiPad` target of `ios/DsiPad.xcodeproj` — see `docs/build.md`. Nothing compiles
on the iPad. Two framework notes that the target already encodes:

Do not link `AVFoundation`. The iOS 12 SDK on the device has no `AVFAudio.framework`, so a binary
that pulls it in gets `SIGABRT` in dyld.

`CoreGraphics` must be listed explicitly: `CGRectZero` and `CGAffineTransformMakeScale` are used
directly, and without the framework the link fails with `Undefined symbols for architecture arm64`.

## Install

The package installs it signed: `dpkg -i dsipad_<version>_iphoneos-arm.deb`. By hand, in a root shell:

```sh
cp DsiPad /Applications/DsiPad.app/DsiPad
cp assets/*.jpg /Applications/DsiPad.app/     # the art ships with the binary
ldid -S /Applications/DsiPad.app/DsiPad
killall DsiPad
```

Copying the binary alone leaves the previous `bg_*.jpg` in the bundle: picking a theme then changes
the colours but not the painting. Launch it from the SpringBoard icon:
`SBSLaunchApplicationWithIdentifier` returns 9 and does not work here.

## Data

It only listens on `9009`, the daemon's mirror. It does not bind `9000` and does not forward to
`rdmfi`. The daemon's whitelist lives in `ios/daddlogic.h`, asserted by `test/test_fakeipad.py`.

The App writes `Documents/dsipad.log`, and logs one `卡片集合 -> …` line every time the set of
cards changes (`… -> (空)` when the last card goes away). `test/test_device.py` asserts that line for
the on-screen pad.