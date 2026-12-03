#!/bin/sh
# 在越狱 iPad 本机上编译并安装 DsiPad（Chimera 自带 clang / ldid / iPhoneOS.sdk）。
# 用法：sh build.sh            编译 + 安装 + 重启
#      sh build.sh compile    只编译出 DsiPad.new
set -e
cd "$(dirname "$0")"

APP=/Applications/DsiPad.app

echo "== 编译 =="
clang -fobjc-arc \
      -isysroot /usr/share/SDKs/iPhoneOS.sdk \
      -target arm64-apple-ios12.0 \
      -framework UIKit -framework Foundation -framework QuartzCore -framework CoreGraphics \
      DsiPad.m -o DsiPad.new

[ "$1" = "compile" ] && { echo "ok -> DsiPad.new"; exit 0; }

echo "== 安装 =="
killall DsiPad 2>/dev/null || true
cp DsiPad.new "$APP/DsiPad"
ldid -S "$APP/DsiPad"
uiopen -b com.example.dsipad

echo "== 启动 =="
sleep 3
ps ax | grep '[D]siPad' | head -2 || echo "没起来，看 Documents/dsipad.log"
