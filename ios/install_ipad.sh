#!/bin/sh
# Install all three parts on a jailbroken iPad: dsipadd (daemon), rdmfi (tweak), DsiPad (app).
# Run as root over SSH; needs Chimera's ldid.
#
# Usage: unpack the release archive anywhere and run
#     sh install_ipad.sh
# Optional: CHIMERA_DIR=/chimera/demo (that is the default)
set -e

HERE=$(cd "$(dirname "$0")" && pwd)
CH=${CHIMERA_DIR:-/chimera/demo}
TW=/usr/lib/TweakInject
APP=/Applications/DsiPad.app

[ "$(id -u)" = "0" ] || { echo "root required"; exit 1; }
command -v ldid >/dev/null 2>&1 || { echo "ldid not found; check the jailbreak is intact"; exit 1; }

say() { printf '\n== %s ==\n' "$1"; }

say "1/3 dsipadd (UDP 9000 receive and dispatch)"
killall dsipadd 2>/dev/null || true
mkdir -p "$CH"
cp "$HERE/dsipadd" "$CH/dsipadd"
chmod 755 "$CH/dsipadd"
# Sign at the final path: launchd kills a daemon whose signature was made elsewhere.
if [ -f "$CH/ent3.plist" ]; then
    ldid -S -S"$CH/ent3.plist" "$CH/dsipadd"
else
    ldid -S "$CH/dsipadd"
fi
cp "$HERE/com.jamlee.dsipadd.plist" /Library/LaunchDaemons/
launchctl unload /Library/LaunchDaemons/com.jamlee.dsipadd.plist 2>/dev/null || true
launchctl load -w /Library/LaunchDaemons/com.jamlee.dsipadd.plist
if launchctl list | grep -F com.jamlee.dsipadd >/dev/null; then
    echo "running: $(launchctl list | grep -F com.jamlee.dsipadd)"
else
    echo "!! did not start; see $CH/dsipadd.log (usual cause: an old DsiPad instance still holds 9000)"
fi

say "2/3 rdmfi (fake MFi controller inside RetroArch)"
mkdir -p "$TW"
cp "$HERE/rdmfi.dylib" "$TW/rdmfi.dylib"
cp "$HERE/rdmfi.plist" "$TW/rdmfi.plist"
ldid -S "$TW/rdmfi.dylib"
echo "installed into $TW"

say "3/3 DsiPad (the app)"
mkdir -p "$APP"
cp "$HERE/DsiPad" "$APP/DsiPad"
cp "$HERE/Info.plist" "$APP/Info.plist"
[ -f "$HERE/bg.jpg" ] && cp "$HERE/bg.jpg" "$APP/bg.jpg"
chmod 755 "$APP/DsiPad"
ldid -S "$APP/DsiPad"
uicache --path "$APP" 2>/dev/null || uicache 2>/dev/null || true

say "Reloading SpringBoard"
sbreload 2>/dev/null || killall -9 SpringBoard 2>/dev/null || true

cat <<'EOF'

Done. Next:
  1) Open RetroArch once and check the tweak loaded (a [v5] line in Documents/rd_mfi.log)
  2) On the phone open DsiPad, scan the LAN, pick this iPad
  3) Pair the pad over Bluetooth or OTG; a card appears and the game is ready

Troubleshooting: dsipadd log at /chimera/demo/dsipadd.log; the app log lives at
/var/mobile/Containers/Data/Application/<DsiPad UUID>/Documents/dsipad.log
EOF