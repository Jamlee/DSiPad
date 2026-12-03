#!/bin/sh
# 在越狱 iPad 上一键安装 DSiPad 三件套：dsipadd 守护进程、rdmfi 插件、DsiPad 界面 App。
# 需要 root（SSH 登进来默认就是），需要 Chimera 自带的 ldid。
#
# 用法：把 release 包解压到任意目录，进去执行
#     sh install_ipad.sh
# 可选：CHIMERA_DIR=/chimera/demo（默认就是它）
set -e

HERE=$(cd "$(dirname "$0")" && pwd)
CH=${CHIMERA_DIR:-/chimera/demo}
TW=/usr/lib/TweakInject
APP=/Applications/DsiPad.app

[ "$(id -u)" = "0" ] || { echo "需要 root 权限运行"; exit 1; }
command -v ldid >/dev/null 2>&1 || { echo "找不到 ldid，先确认越狱环境完整"; exit 1; }

say() { printf '\n== %s ==\n' "$1"; }

say "1/3 dsipadd（UDP 9000 收包与分发）"
killall dsipadd 2>/dev/null || true
mkdir -p "$CH"
cp "$HERE/dsipadd" "$CH/dsipadd"
chmod 755 "$CH/dsipadd"
# 必须在最终路径上签名，否则 launchd 起来就会挂
if [ -f "$CH/ent3.plist" ]; then
    ldid -S -S"$CH/ent3.plist" "$CH/dsipadd"
else
    ldid -S "$CH/dsipadd"
fi
cp "$HERE/com.jamlee.dsipadd.plist" /Library/LaunchDaemons/
launchctl unload /Library/LaunchDaemons/com.jamlee.dsipadd.plist 2>/dev/null || true
launchctl load -w /Library/LaunchDaemons/com.jamlee.dsipadd.plist
if launchctl list | grep -F com.jamlee.dsipadd >/dev/null; then
    echo "已启动：$(launchctl list | grep -F com.jamlee.dsipadd)"
else
    echo "!! 没起来，看 $CH/dsipadd.log（常见原因：9000 被旧 DsiPad 实例占着）"
fi

say "2/3 rdmfi（注入 RetroArch 的假 MFi）"
mkdir -p "$TW"
cp "$HERE/rdmfi.dylib" "$TW/rdmfi.dylib"
cp "$HERE/rdmfi.plist" "$TW/rdmfi.plist"
ldid -S "$TW/rdmfi.dylib"
echo "已安装到 $TW"

say "3/3 DsiPad（界面 App）"
mkdir -p "$APP"
cp "$HERE/DsiPad" "$APP/DsiPad"
cp "$HERE/Info.plist" "$APP/Info.plist"
[ -f "$HERE/bg.jpg" ] && cp "$HERE/bg.jpg" "$APP/bg.jpg"
chmod 755 "$APP/DsiPad"
ldid -S "$APP/DsiPad"
uicache --path "$APP" 2>/dev/null || uicache 2>/dev/null || true

say "重载 SpringBoard"
sbreload 2>/dev/null || killall -9 SpringBoard 2>/dev/null || true

cat <<'EOF'

装完了。接下来：
  1) 打开 RetroArch 一次，确认插件加载（Documents/rd_mfi.log 会写 [v5] 行）
  2) 手机打开 DSiPad → 扫描局域网里的 iPad → 选中这台
  3) 蓝牙 / OTG 接上手柄，卡片出现即可开玩

排错：dsipadd 日志 /chimera/demo/dsipadd.log，界面日志在
/var/mobile/Containers/Data/Application/<DsiPad 的 UUID>/Documents/dsipad.log
EOF
