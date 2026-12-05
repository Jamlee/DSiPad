#!/bin/sh
set -e
cd /tmp/doubao
echo "--- 编译 rdmfi.m (v5, 4 路) ---"
clang -arch arm64 -mios-version-min=12.0 \
  -isysroot /usr/share/SDKs/iPhoneOS.sdk \
  -dynamiclib -fobjc-arc \
  -framework Foundation -framework UIKit \
  -framework CoreGraphics -framework QuartzCore \
  -o rdmfi5.dylib rdmfi.m 2>&1 | tail -20
ls -l rdmfi5.dylib
ldid -S rdmfi5.dylib
echo "--- 备份并安装 ---"
cp -f /usr/lib/TweakInject/rdmfi.dylib /usr/lib/TweakInject/rdmfi.dylib.v4.bak
cp -f rdmfi5.dylib /usr/lib/TweakInject/rdmfi.dylib
chmod 755 /usr/lib/TweakInject/rdmfi.dylib
ls -l /usr/lib/TweakInject/rdmfi.dylib*
echo "--- 退出所有 RetroArch 进程 ---"
for p in $(ps -A | grep RetroArch | grep -v grep | sed 's/ .*//'); do kill -9 $p 2>/dev/null; done
echo "done"
