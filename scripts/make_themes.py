"""从 assets/themes/ 的源文件生成两端发布的主题图。

用法：
  python tools/make_themes.py          # 生成（Android + iPad）
  python tools/make_themes.py --check   # 只核对：磁盘上的图是不是和源一致（门禁用）

源文件命名（放在 assets/themes/）：
  <key>.jpg            两端共用一张源图
  <key>.android.jpg    Android 专用（手机竖屏构图）
  <key>.ios.jpg        iPad 专用（横屏构图）
  <key>.png 也可以，扩展名随意。

输出：
  android/app/res/drawable-nodpi/t_<key>.jpg   宽 1080（default 是 bg.jpg）
  ios/DsiPad/assets/bg_<key>.jpg               宽 1600（default 是 ios/DsiPad/bg.jpg）

只按宽度等比缩放，不裁切——构图由源图决定。换主题 = 换源图 + 跑一条命令。
"""

import os
import sys

from PIL import Image

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC_DIR = os.path.join(ROOT, "assets", "themes")

ANDROID_DIR = os.path.join(ROOT, "android", "app", "res", "drawable-nodpi")
IOS_DIR = os.path.join(ROOT, "ios", "DsiPad")
IOS_ASSETS = os.path.join(IOS_DIR, "assets")

ANDROID_W = 1080
IOS_W = 1600
QUALITY = 86

EXTS = (".jpg", ".jpeg", ".png", ".webp")


def discover():
    """返回 {key: {"android": path?, "ios": path?, "shared": path?}}"""
    out = {}
    for name in sorted(os.listdir(SRC_DIR)):
        stem, ext = os.path.splitext(name)
        if ext.lower() not in EXTS:
            continue
        side = "shared"
        key = stem
        for s in ("android", "ios"):
            if stem.endswith("." + s):
                side = s
                key = stem[: -len(s) - 1]
                break
        out.setdefault(key, {})[side] = os.path.join(SRC_DIR, name)
    return out


def source_for(entry, side):
    return entry.get(side) or entry.get("shared")


def target(key, side):
    if side == "android":
        name = "bg.jpg" if key == "default" else "t_%s.jpg" % key
        return os.path.join(ANDROID_DIR, name)
    name = "bg.jpg" if key == "default" else "bg_%s.jpg" % key
    return os.path.join(IOS_ASSETS, name)


def scaled(im, width):
    if im.width <= width:
        return im
    h = round(im.height * width / im.width)
    return im.resize((width, h), Image.LANCZOS)


def main():
    check = "--check" in sys.argv
    themes = discover()
    if not themes:
        print("assets/themes/ 里没有源图")
        return 1

    bad = []
    print("%-10s %-8s %-22s %s" % ("主题", "端", "输出", "尺寸 / 大小"))
    for key in sorted(themes):
        for side in ("android", "ios"):
            src = source_for(themes[key], side)
            if not src:
                bad.append("%s/%s: 没有源图" % (key, side))
                continue
            dst = target(key, side)
            width = ANDROID_W if side == "android" else IOS_W
            im = Image.open(src).convert("RGB")
            want = scaled(im, width).size

            if check:
                if not os.path.exists(dst):
                    bad.append("%s 缺失（跑 python tools/make_themes.py）" % os.path.relpath(dst, ROOT))
                    continue
                have = Image.open(dst).size
                if abs(have[0] - want[0]) > 2 or abs(have[1] - want[1]) > 2:
                    bad.append("%s 尺寸 %s，按源应为 %s（跑 python tools/make_themes.py）"
                               % (os.path.relpath(dst, ROOT), have, want))
                else:
                    print("%-10s %-8s %-22s %sx%s" % (key, side, os.path.relpath(dst, ROOT), have[0], have[1]))
                continue

            out = scaled(im, width)
            os.makedirs(os.path.dirname(dst), exist_ok=True)
            out.save(dst, "JPEG", quality=QUALITY, optimize=True, progressive=True)
            kb = os.path.getsize(dst) // 1024
            print("%-10s %-8s %-22s %sx%s  %dKB" % (key, side, os.path.relpath(dst, ROOT), out.width, out.height, kb))

    if bad:
        print("")
        for b in bad:
            print("  [问题] " + b)
        return 1
    if check:
        print("\n%d 套主题，两端资源与源图一致" % len(themes))
    return 0


if __name__ == "__main__":
    sys.exit(main())
