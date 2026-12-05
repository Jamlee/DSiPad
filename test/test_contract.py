# 跨端一致性检查（静态检查）：不需要设备、不需要编译，几秒钟出结果。
#
#   python -m pytest test\test_contract.py --alluredir android\out\allure-results
#
# 只查「同一件事在两处是不是同一个值」。端口和协议字已经由 gen_proto.py 生成，
# 这里不再逐个端口列清单，只验生成物没被手改、两端没漂。

import json
import re
import subprocess
import sys
from pathlib import Path

import allure

ROOT = Path(__file__).resolve().parent.parent
HERE = ROOT / "test"
CFG = json.loads((HERE / "contract.json").read_text(encoding="utf-8"))


def run_check(script):
    """跑一个带 --check 的生成器；返回 (是否通过, 输出)"""
    r = subprocess.run([sys.executable, "-X", "utf8", str(script), "--check"],
                       capture_output=True, text=True, encoding="utf-8", errors="replace")
    return r.returncode == 0, (r.stdout or "") + (r.stderr or "")


def theme_keys(rel, pattern):
    p = ROOT / rel
    return None if not p.exists() else re.findall(pattern, p.read_text(encoding="utf-8"))


# —— 对比度（WCAG 2.1 相对亮度）——
# 18 个颜色槽的固定顺序，改了 Ui.Theme 的构造顺序这里会立刻报错，不会静默算错。
SLOTS = ["bg", "bg2", "bg3", "card", "card2", "card3", "text", "sub", "dim",
         "accent", "accent2", "accentSoft", "line", "line2",
         "good", "warn", "bad", "onAccent"]


def _lin(v):
    v = v / 255.0
    return v / 12.92 if v <= 0.03928 else ((v + 0.055) / 1.055) ** 2.4


def luminance(hex6):
    r, g, b = (int(hex6[i:i + 2], 16) for i in (0, 2, 4))
    return 0.2126 * _lin(r) + 0.7152 * _lin(g) + 0.0722 * _lin(b)


def contrast(fg, bg):
    a, b = luminance(fg), luminance(bg)
    return (max(a, b) + 0.05) / (min(a, b) + 0.05)


def _mix(a, b, t):
    """两个 hex6 按比例混合，用来算渐变中点的对比度"""
    out = ""
    for i in (0, 2, 4):
        out += "%02X" % int(round(int(a[i:i + 2], 16) + (int(b[i:i + 2], 16) - int(a[i:i + 2], 16)) * t))
    return out


def theme_palettes():
    """Ui.java → {key: {slot: hex6}}，只取 THEMES 表里的真色值"""
    src = (ROOT / CFG["themes"]["android"]["file"]).read_text(encoding="utf-8")
    out = {}
    for key, body in re.findall(
            r'new\s+Theme\("([a-z0-9_]+)".*?R\.drawable\.\w+,\s*(.*?)\)\s*[,;]', src, re.S):
        cols = [c[4:].upper() for c in re.findall(r'0x[0-9A-Fa-f]{8}', body)]
        assert len(cols) == len(SLOTS), "主题 %s 的颜色槽是 %d 个，应为 %d 个" % (key, len(cols), len(SLOTS))
        out[key] = dict(zip(SLOTS, cols))
    return out


@allure.epic("交付质量")
@allure.feature("跨端一致性")
@allure.suite("跨端一致性检查")
@allure.title("机型名映射表生成物没被手改")
@allure.description("标识符到机型的映射只有 devices.json 一个来源：iPad 顶栏、守护进程回报身份都读生成出来的 devices.h。这里跑生成器的 --check。")
def test_机型名映射表没被手改():
    ok, out = run_check(HERE / "gen_devices.py")
    assert ok, "机型名映射生成物过期或被手改：\n" + out


@allure.epic("交付质量")
@allure.feature("跨端一致性")
@allure.suite("跨端一致性检查")
@allure.title("端口与协议字生成物没被手改")
@allure.description("端口号与协议字只有 protocol.json 一个来源，两端代码由它生成。这里跑生成器的 --check：谁手改了生成物，两端就漂。")
@allure.description("端口号与协议字只有 protocol.json 一个来源，两端代码由它生成。这里跑生成器的 --check：谁手改了生成物，两端就漂。")
def test_端口与协议字生成物没被手改():
    ok, out = run_check(HERE / "gen_proto.py")
    assert ok, "端口 / 协议字生成物过期或被手改：\n" + out


@allure.epic("交付质量")
@allure.feature("跨端一致性")
@allure.suite("跨端一致性检查")
@allure.title("主题两端齐全")
@allure.description("安卓与 iPad 的主题清单必须一模一样，否则一端能选、另一端选不到。")
@allure.description("安卓与 iPad 的主题清单必须一模一样，否则一端能选、另一端选不到。")
def test_主题两端齐全():
    ja = theme_keys(CFG["themes"]["android"]["file"], CFG["themes"]["android"]["pattern"])
    ip = theme_keys(CFG["themes"]["ipad"]["file"], CFG["themes"]["ipad"]["pattern"])
    assert ja is not None and ip is not None, "主题来源文件缺失，check themes.*.file"

    only_android = sorted(set(ja) - set(ip))
    only_ipad = sorted(set(ip) - set(ja))
    assert not only_android, "主题只有安卓有：%s（iPad 上选不到）" % ", ".join(only_android)
    assert not only_ipad, "主题只有 iPad 有：%s（安卓上选不到）" % ", ".join(only_ipad)


@allure.epic("交付质量")
@allure.feature("跨端一致性")
@allure.suite("跨端一致性检查")
@allure.title("主题图与源图一致")
@allure.description("主题缩略图从源图生成。--check 能发现「改了源图忘了重新生成」。")
@allure.description("主题缩略图从源图生成。--check 能发现「改了源图忘了重新生成」。")
def test_主题图与源图一致():
    ok, out = run_check(ROOT / "scripts" / "make_themes.py")
    assert ok, "主题图和源图对不上：\n" + out


@allure.epic("交付质量")
@allure.feature("跨端一致性")
@allure.suite("跨端一致性检查")
@allure.title("主题文字对比度达标")
@allure.description("每一套皮肤的 text/sub/dim 三档字对着 card/card2/card3 三个面，WCAG 对比度都必须 >= 4.5。门槛在 contract.json 的 contrast.min，调门槛要写明原因。")
def test_主题文字对比度达标():
    cfg = CFG["contrast"]
    lo = float(cfg["min"])
    bad = []
    for key, pal in sorted(theme_palettes().items()):
        for fg in cfg["foregrounds"]:
            for bg in cfg["surfaces"]:
                r = contrast(pal[fg], pal[bg])
                if r < lo:
                    bad.append("%s: %s on %s = %.2f（%s on %s）" % (key, fg, bg, r, pal[fg], pal[bg]))
    assert not bad, "以下配色低于 %.1f，浅色主题往深了调、深色主题往亮了调：\n%s" % (lo, "\n".join(bad))


@allure.epic("交付质量")
@allure.feature("跨端一致性")
@allure.suite("跨端一致性检查")
@allure.title("强调按钮字对比度达标")
@allure.description("主按钮是 accent→accent2 的渐变，onAccent 必须在起点、终点和中间段都 >= 4.5，否则按钮一半清楚一半糊。")
def test_强调按钮字对比度达标():
    lo = float(CFG["contrast"]["min"])
    bad = []
    for key, pal in sorted(theme_palettes().items()):
        stops = [pal["accent"], pal["accent2"], _mix(pal["accent"], pal["accent2"], 0.5)]
        for stop in stops:
            r = contrast(pal["onAccent"], stop)
            if r < lo:
                bad.append("%s: onAccent %s on %s = %.2f" % (key, pal["onAccent"], stop, r))
    assert not bad, "以下按钮字低于 %.1f：\n%s" % (lo, "\n".join(bad))


@allure.epic("交付质量")
@allure.feature("跨端一致性")
@allure.suite("跨端一致性检查")
@allure.title("版本号三处一致")
@allure.description("manifest 的 versionName / versionCode 必须和 contract.json 对得上，版本号只有一个来源。")
@allure.description("manifest 的 versionName / versionCode 必须和 contract.json 对得上，版本号只有一个来源。")
def test_版本号三处一致():
    mf = (ROOT / CFG["version"]["manifest"]).read_text(encoding="utf-8")
    vcode = int(re.search(r'android:versionCode="(\d+)"', mf).group(1))
    vname = re.search(r'android:versionName="([^"]+)"', mf).group(1)
    assert (vname, vcode) == (CFG["version"]["name"], int(CFG["version"]["code"])), \
        "manifest 是 %s/%d，contract.json 是 %s/%s（改版本要两边一起改）" % (
            vname, vcode, CFG["version"]["name"], CFG["version"]["code"])

