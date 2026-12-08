#!/bin/sh
# Build and install DsiPad on the jailbroken iPad itself (Chimera ships clang / ldid / iPhoneOS.sdk).
# Usage: sh build.sh            compile + install + restart
#        sh build.sh compile    build DsiPad.new only
set -e
cd "$(dirname "$0")"

APP=/Applications/DsiPad.app

[ -f ../proto.h ] && cp -f ../proto.h .       # generated file lives in ios/proto.h, the compiler needs a copy
[ -f ../devices.h ] && cp -f ../devices.h .   # device name table, same reason

echo "== compile =="
clang -fobjc-arc \
      -isysroot /usr/share/SDKs/iPhoneOS.sdk \
      -target arm64-apple-ios12.0 \
      -framework UIKit -framework Foundation -framework QuartzCore -framework CoreGraphics \
      DsiPad.m -o DsiPad.new

[ "$1" = "compile" ] && { echo "ok -> DsiPad.new"; exit 0; }

echo "== install =="
killall DsiPad 2>/dev/null || true
cp DsiPad.new "$APP/DsiPad"
# Ship the theme art with the binary. Copying only the binary leaves whatever bg_*.jpg the last
# install put there, and then picking a theme changes the colours but not the painting.
cp -f assets/*.jpg "$APP/"
ldid -S "$APP/DsiPad"
uiopen -b com.example.dsipad

echo "== start =="
sleep 3
ps ax | grep '[D]siPad' | head -2 || echo "not running, see Documents/dsipad.log"