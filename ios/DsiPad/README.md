# DsiPad

The iPad UI app: launches RetroArch, shows the device cards with traffic and latency, opens settings.
Built for iOS 12.5.8 on an iPad4,4 under Chimera.

## Build

On the device, with `clang` 14 and the iPhoneOS SDK. `sh build.sh` is the entry point: it copies the
generated headers, compiles, installs, signs and restarts, and the `compile` argument stops after
`DsiPad.new`. The command it runs:

```sh
clang -fobjc-arc -isysroot /usr/share/SDKs/iPhoneOS.sdk \
      -target arm64-apple-ios12.0 \
      -framework UIKit -framework Foundation -framework QuartzCore \
      -framework CoreGraphics \
      DsiPad.m -o DsiPad
```

Do not link `AVFoundation`. The SDK here is from iOS 16 and pulls in `AVFAudio.framework`, which
iOS 12 does not have, so the process gets `SIGABRT` in dyld.

`CoreGraphics` must be listed explicitly: `CGRectZero` and `CGAffineTransformMakeScale` are used
directly, and without the framework the link fails with `Undefined symbols for architecture arm64`.

## Install

```sh
cp DsiPad /Applications/DsiPad.app/DsiPad
ldid -S -S/chimera/demo/ent3.plist /Applications/DsiPad.app/DsiPad
killall -9 DsiPad
```

`ent3.plist` needs the `platform-application` entitlement. Launch it from the SpringBoard icon:
`SBSLaunchApplicationWithIdentifier` returns 9 and does not work here.

## Data

It only listens on `9009`, the daemon's mirror. It does not bind `9000` and does not forward to
`rdmfi`. The daemon's whitelist lives in `ios/daddlogic.h`, asserted by `test/test_fakeipad.py`.

The App writes `Documents/dsipad.log`, and logs one `卡片集合 -> …` line every time the set of
cards changes (`… -> (空)` when the last card goes away). The device has no screenshot facility, so
that line is the only evidence whether a pad reached the card list — `test/test_device.py` asserts
it for the on-screen pad.
