"""Generate the theme art both ends ship from the sources in assets/themes/.

Usage:
  python scripts/make_themes.py           # generate (Android + iPad)
  python scripts/make_themes.py --check   # verify only: does the art on disk match the sources

Source naming (place in assets/themes/):
  <key>.jpg            one source for both ends
  <key>.android.jpg    Android only (phone, upright framing)
  <key>.ios.jpg        iPad only (landscape framing)
  <key>.png works too; the extension does not matter.

Output:
  android/app/res/drawable-nodpi/t_<key>.jpg   width 1080 (default is bg.jpg)
  ios/DsiPad/assets/bg_<key>.jpg               width 1600 (default is assets/bg.jpg)

Scales by width only and never crops: the framing belongs to the source. Changing a theme means
replacing the source and running one command.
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
    """Return {key: {"android": path?, "ios": path?, "shared": path?}}"""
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
        print("no source art in assets/themes/")
        return 1

    bad = []
    print("%-10s %-8s %-22s %s" % ("theme", "side", "output", "size"))
    for key in sorted(themes):
        for side in ("android", "ios"):
            src = source_for(themes[key], side)
            if not src:
                bad.append("%s/%s: no source art" % (key, side))
                continue
            dst = target(key, side)
            width = ANDROID_W if side == "android" else IOS_W
            im = Image.open(src).convert("RGB")
            want = scaled(im, width).size

            if check:
                if not os.path.exists(dst):
                    bad.append("%s missing (run python scripts/make_themes.py)"
                               % os.path.relpath(dst, ROOT))
                    continue
                have = Image.open(dst).size
                if abs(have[0] - want[0]) > 2 or abs(have[1] - want[1]) > 2:
                    bad.append("%s is %s, the source scales to %s (run python scripts/make_themes.py)"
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
            print("  [PROBLEM] " + b)
        return 1
    if check:
        print("\n%d themes, both ends match their sources" % len(themes))
    return 0


if __name__ == "__main__":
    sys.exit(main())