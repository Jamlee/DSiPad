"""从 assets/icon-source.png 生成所有需要的图标尺寸。

用法：python tools/make_icons.py
输出：
  android/app/res/mipmap-*/ic_launcher.png     安卓各密度启动图标（圆角）
  ios/DsiPad/Icon.png / @2x / @3x              iPad 应用图标
  assets/icon-1024.png                          源仓库与文档用
  docs/images/icon.png                          512，README 用
"""
import os
from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "assets", "icon-source.png")

# 4 倍超采样再做圆角遮罩，边缘才不毛
SS = 4


def rounded(img, radius_ratio=0.22):
    size = img.width
    big = img.resize((size * SS, size * SS), Image.LANCZOS).convert("RGBA")
    mask = Image.new("L", (size * SS, size * SS), 0)
    d = ImageDraw.Draw(mask)
    r = int(size * SS * radius_ratio)
    d.rounded_rectangle([0, 0, size * SS - 1, size * SS - 1], radius=r, fill=255)
    big.putalpha(mask)
    return big.resize((size, size), Image.LANCZOS)


def save_square(img, path, size, radius=0.0):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    out = img.resize((size, size), Image.LANCZOS)
    if radius > 0:
        out = rounded(out, radius)
    out.save(path, "PNG", optimize=True)
    print(f"{os.path.relpath(path, ROOT):48} {size}x{size}")


def main():
    src = Image.open(SRC).convert("RGB")
    src = src.resize((1024, 1024), Image.LANCZOS)

    # 安卓：legacy 图标自己带圆角，系统会再套一层遮罩也不难看
    dens = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
    for name, px in dens.items():
        save_square(src, os.path.join(ROOT, "android/app/res", f"mipmap-{name}", "ic_launcher.png"),
                    px, 0.22)

    # iOS 自己会切圆角，给方图
    ios = os.path.join(ROOT, "ios/DsiPad")
    for suffix, px in (("Icon.png", 120), ("Icon@2x.png", 240), ("Icon@3x.png", 360)):
        save_square(src, os.path.join(ios, suffix), px)

    # 仓库与文档
    save_square(src, os.path.join(ROOT, "docs", "images", "icon.png"), 512, 0.22)


if __name__ == "__main__":
    main()
