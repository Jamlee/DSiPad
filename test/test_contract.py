import pytest
# 跨端一致性检查（静态检查）：不需要设备、不需要编译，几秒钟出结果。
#
#   python -m pytest test\test_contract.py
#
# 只查「同一件事在两处是不是同一个值」。端口和协议字已经由 gen_proto.py 生成，
# 这里不再逐个端口列清单，只验生成物没被手改、两端没漂。

import json
import re
import subprocess
import sys
from pathlib import Path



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


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("机型名映射表生成物没被手改")
@pytest.mark.description("标识符到机型的映射只有 devices.json 一个来源：iPad 顶栏、守护进程回报身份都读生成出来的 devices.h。这里跑生成器的 --check。")
def test_机型名映射表没被手改():
    ok, out = run_check(HERE / "gen_devices.py")
    assert ok, "机型名映射生成物过期或被手改：\n" + out


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("端口与协议字生成物没被手改")
@pytest.mark.description("端口号与协议字只有 protocol.json 一个来源，两端代码由它生成。这里跑生成器的 --check：谁手改了生成物，两端就漂。")
@pytest.mark.description("端口号与协议字只有 protocol.json 一个来源，两端代码由它生成。这里跑生成器的 --check：谁手改了生成物，两端就漂。")
def test_端口与协议字生成物没被手改():
    ok, out = run_check(HERE / "gen_proto.py")
    assert ok, "端口 / 协议字生成物过期或被手改：\n" + out


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("主题两端齐全")
@pytest.mark.description("安卓与 iPad 的主题清单必须一模一样，否则一端能选、另一端选不到。")
@pytest.mark.description("安卓与 iPad 的主题清单必须一模一样，否则一端能选、另一端选不到。")
def test_主题两端齐全():
    ja = theme_keys(CFG["themes"]["android"]["file"], CFG["themes"]["android"]["pattern"])
    ip = theme_keys(CFG["themes"]["ipad"]["file"], CFG["themes"]["ipad"]["pattern"])
    assert ja is not None and ip is not None, "主题来源文件缺失，check themes.*.file"

    only_android = sorted(set(ja) - set(ip))
    only_ipad = sorted(set(ip) - set(ja))
    assert not only_android, "主题只有安卓有：%s（iPad 上选不到）" % ", ".join(only_android)
    assert not only_ipad, "主题只有 iPad 有：%s（安卓上选不到）" % ", ".join(only_ipad)


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("主题两端顺序一致")
@pytest.mark.description("iPad persists the picked theme as an index into its own list (DsiPad.m "
                    "themeIdxSave, resolved through dslogic.h). The key-set check above cannot "
                    "see a reorder: same sets, different order, and a saved index silently "
                    "resolves to another skin after an update. Both lists must agree position "
                    "by position, not just as sets.")
def test_theme_order_matches_both_ends():
    ja = theme_keys(CFG["themes"]["android"]["file"], CFG["themes"]["android"]["pattern"])
    ip = theme_keys(CFG["themes"]["ipad"]["file"], CFG["themes"]["ipad"]["pattern"])
    assert ja is not None and ip is not None, "theme source file missing, check themes.*.file"
    assert ja == ip, (
        "theme order drifted (the iPad persists an index, so a reorder silently changes the "
        "skin a saved pick resolves to):\n  android: %s\n  ipad:    %s" % (
            ", ".join(ja), ", ".join(ip)))


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("主题图与源图一致")
@pytest.mark.description("主题缩略图从源图生成。--check 能发现「改了源图忘了重新生成」。")
@pytest.mark.description("主题缩略图从源图生成。--check 能发现「改了源图忘了重新生成」。")
def test_主题图与源图一致():
    ok, out = run_check(ROOT / "scripts" / "make_themes.py")
    assert ok, "主题图和源图对不上：\n" + out


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("主题文字对比度达标")
@pytest.mark.description("每一套皮肤的 text/sub/dim 三档字对着 card/card2/card3 三个面，WCAG 对比度都必须 >= 4.5。门槛在 contract.json 的 contrast.min，调门槛要写明原因。")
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


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("强调按钮字对比度达标")
@pytest.mark.description("主按钮是 accent→accent2 的渐变，onAccent 必须在起点、终点和中间段都 >= 4.5，否则按钮一半清楚一半糊。")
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


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("版本号三处一致")
@pytest.mark.description("manifest 的 versionName / versionCode 必须和 contract.json 对得上，版本号只有一个来源。")
def test_版本号三处一致():
    mf = (ROOT / CFG["version"]["manifest"]).read_text(encoding="utf-8")
    vcode = int(re.search(r'android:versionCode="(\d+)"', mf).group(1))
    vname = re.search(r'android:versionName="([^"]+)"', mf).group(1)
    assert (vname, vcode) == (CFG["version"]["name"], int(CFG["version"]["code"])), \
        "manifest 是 %s/%d，contract.json 是 %s/%s（改版本要两边一起改）" % (
            vname, vcode, CFG["version"]["name"], CFG["version"]["code"])


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("文档里的 deb 包名跟着版本号走")
@pytest.mark.description("README 与 docs 里写出的 dsipad_<版本>_iphoneos-arm.deb 必须等于 contract.json 的版本号。"
                    "版本一升，照抄文档里的 dpkg 命令就会去装一个根本不存在的包。")
def test_文档里的_deb_包名跟着版本号走():
    docs = [ROOT / "README.md", ROOT / "README.zh-CN.md"]
    docs += sorted((ROOT / "docs").glob("*.md"))
    pat = re.compile(r"dsipad_([0-9][^_\s]*)_iphoneos-arm\.deb")
    stale = []
    for p in docs:
        if not p.exists():
            continue
        for m in pat.finditer(p.read_text(encoding="utf-8")):
            if m.group(1) != CFG["version"]["name"]:
                stale.append("%s: %s" % (p.relative_to(ROOT).as_posix(), m.group(0)))
    assert not stale, "这些 deb 名和 contract.json 的 %s 不一致：\n%s" % (
        CFG["version"]["name"], "\n".join(stale))


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("每条测试用例都写了人能看懂的说明")
@pytest.mark.description("报告是用来判断「这条挂了意味着用户遇到什么」的，没说明的用例只报一个名字，"
                    "看的人只能去读代码。所以每个 @Test 必须有 @Doc、每个 Gherkin 场景必须写"
                    "前置与期望，说明不少于 20 个字；不够就是这条检查红。")
def test_每条用例都写了说明():
    MIN = 20
    thin = []

    src_dir = ROOT / "android" / "app" / "appTest" / "java" / "com" / "jamlee" / "ds4ipad" / "ui"
    sys.path.insert(0, str(HERE))
    import device_ui
    for f in sorted(src_dir.glob("*.java")):
        text = f.read_text(encoding="utf-8")
        for m in re.finditer(r"@Test\b[\s\S]{0,400}?public\s+void\s+(\w+)\s*\(", text):
            name = m.group(1)
            if len(device_ui.doc_of(f.stem, name)) < MIN:
                thin.append("%s.%s 缺 @Doc 或太短" % (f.stem, name))

    for feat in sorted((HERE / "bdd" / "features").glob("*.feature")):
        body = feat.read_text(encoding="utf-8")
        for block in re.split(r"^\s*Scenario:", body, flags=re.M)[1:]:
            title = block.splitlines()[0].strip()
            text = "\n".join(block.splitlines()[1:])
            text = text.split("Given ", 1)[0]
            if len(text.strip()) < MIN:
                thin.append("%s：场景「%s」没写前置与期望" % (feat.name, title))

    assert not thin, "这些用例没有说明，报告里只剩一个名字：\n" + "\n".join(thin)



@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("conftest 里没有一个只定义、从没被用过的步骤函数")
@pytest.mark.description(
    "test_每条步骤都有定义 只查一个方向：feature 里写了、定义里没有。反过来那个方向一直没人查——"
    "map_switch_tab 与 map_tab_is 就是这么安静死掉的：函数在，装饰器早没了，谁也没再调用它，"
    "而「切换标签」这条场景照样绿，因为真正被点的是别的东西。这里补上反向：每个步骤文件里的顶层函数，"
    "要么挂着 step/fixture 装饰器（被注册了），要么被别处调用（是辅助函数）；两样都不是，"
    "就是一行永远不执行的代码。")
def test_步骤函数没有死代码():
    import ast
    dead = []
    for src in STEP_SOURCES:
        tree = ast.parse(src.read_text(encoding="utf-8"))
        defs = [n for n in tree.body if isinstance(n, ast.FunctionDef)]
        used = {n.id for n in ast.walk(tree) if isinstance(n, ast.Name)}
        for fn in defs:
            deco = " ".join(ast.unparse(d) for d in fn.decorator_list)
            if any(k in deco for k in ("when(", "then(", "given(", "step(", "fixture")):
                continue
            if fn.name.startswith("_") or fn.name in used or fn.name.startswith("pytest_"):
                continue
            dead.append("%s: %s" % (src.name, fn.name))
    assert not dead, ("这些函数既没挂步骤装饰器、也没人调用，等于永远不执行——"
                      "挂在它们名下的场景其实什么都没验：\n" + "\n".join(dead))


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("feature 里每一步都有定义，没有一步是静默没跑的")
@pytest.mark.description(
    "pytest-bdd 遇到没有定义的步骤不会报错，它只在该场景执行时抛 StepDefinitionNotFound，"
    "而一条场景只有在真机上跑才走得到——14 条跨端场景平时一条都不跑，所以「步骤文案改了、"
    "定义没跟上」可以一直绿到发布前的 pre-release。这里静态对一遍：feature 里的每个步骤行，"
    "都要能被 conftest.py 的某个 pattern 匹配上。改了文案却没改定义，代价是一秒钟的失败。")
def test_每条步骤都有定义():
    text = "\n".join(src.read_text(encoding="utf-8") for src in STEP_SOURCES)
    patterns = re.findall(r"@(?:given|when|then)\(\s*(?:parsers\.parse\(\s*)?r?[\"']([^\"']+)[\"']",
                          text)
    assert patterns, "步骤文件里一个定义都没找到，这条检查自己失效了"

    import parse

    def defined(text):
        for p in patterns:
            try:
                if parse.parse(p, text) is not None:
                    return True
            except Exception:
                continue
        return False

    keys = ("假如", "假设", "当", "那么", "并且", "而且", "但是", "但")
    step_line = re.compile(r"^\s*(%s|Given|When|Then|And|But)\s+(\S.*)$" % "|".join(keys))
    missing = []
    for feat in sorted((HERE / "bdd" / "features").glob("*.feature")):
        for i, line in enumerate(feat.read_text(encoding="utf-8").splitlines(), 1):
            if line.lstrip().startswith("#"):
                continue
            m = step_line.match(line)
            if not m:
                continue
            text = m.group(2).strip()
            if not defined(text):
                missing.append("%s:%d  %s %s" % (feat.name, i, m.group(1), text))
    assert not missing, ("这些步骤在 feature 里写了，但 conftest.py 没有对应定义——"
                         "真机上跑到它才会炸，平时静默跳过：\n" + "\n".join(missing))


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("bdd/steps 里的每个模块都注册成了插件，不是只被 import")
@pytest.mark.description(
    "前提：步骤模块从 conftest.py 拆到 bdd/steps/ 之后，注册只写成了 `from steps import bench`。"
    "期望：bdd/steps 下的每个模块都按 `pytest_plugins` 的名字挂在 plugin manager 上。"
    "失败会怎样：模块里带装饰器的步骤不进 fixture 图，只有真机跑到它才报 StepDefinitionNotFound——"
    "bench 那五条场景整组红过，而文本比对的用例照样绿。")
def test_步骤模块注册成了插件(request):
    plugins = request.config.pluginmanager
    # A step definition is a fixture, and fixtures only reach the graph from a module pytest knows
    # as a plugin. `test/conftest.py` is the only place that can say so: pytest 9 refuses
    # `pytest_plugins` in any other conftest.
    missing = sorted("bdd.steps.%s" % src.stem for src in STEP_SOURCES
                     if src.stem not in ("conftest", "__init__")
                     and plugins.get_plugin("bdd.steps.%s" % src.stem) is None)
    assert not missing, ("这些步骤模块没有注册成 pytest 插件，里面的步骤定义不进 fixture 图：\n"
                         + "\n".join(missing))


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("Gherkin 步骤没有被定义两遍")
@pytest.mark.description(
    "pytest-bdd 与 Cucumber 在这里不一样：Cucumber 遇到两个同 pattern 的步骤会抛"
    " AmbiguousStepDefinitionsException，pytest-bdd 让后定义的那份静默生效。被盖住的那份就是死代码，"
    "而它可能正是唯一按坐标点的那条——这台 ROM 的 uiautomator dump 会返回过期层级，坐标分支不是装饰。"
    "同一函数上叠 @when 与 @then 是正常写法（一个句子既能当动作也能当断言），不算重复。")
def test_步骤定义不重复():
    seen, dup = {}, []
    for src in STEP_SOURCES:
        lines = src.read_text(encoding="utf-8").splitlines()
        for i, line in enumerate(lines, 1):
            m = re.match(r"\s*@(?:when|then|given)\((.*)\)\s*$", line)
            if not m:
                continue
            pattern, name = m.group(1), None
            for j in range(i, min(i + 4, len(lines))):
                d = re.match(r"\s*def\s+(\w+)\(", lines[j])
                if d:
                    name = d.group(1)
                    break
            if not name:
                continue
            first = seen.get(pattern)
            if first and first[0] != name:
                dup.append("%s：%s:L%d 的 %s 被 %s:L%d 的 %s 覆盖"
                           % (pattern, first[2], first[1], first[0], src.name, i, name))
            seen[pattern] = (name, i, src.name)
    assert not dup, "同一步骤定义了两遍，前一份是死代码：\n" + "\n".join(dup)

@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("DS4P 只有一个生产者，末尾 K/V 由同一处决定")
@pytest.mark.description(
    "DS4P 这一行有两个生产者（PadBus 发 K、VirtualPadActivity 发 V），末尾那个字母是 iPad 卡片"
    "徽标写「实体」还是「屏幕」的唯一依据。以前两边各拼一份：改一边、另一边不会红，报告照样全绿。"
    "现在整行只从 core/PadFrame 出，这条检查保证没人再在别处拼一份。")
def test_报文只有一个生产者():
    src = ROOT / "android" / "app" / "src" / "com" / "jamlee" / "ds4ipad"
    bad = []
    for f in sorted(src.rglob("*.java")):
        if f.name == "PadFrame.java":
            continue
        for i, line in enumerate(f.read_text(encoding="utf-8").splitlines(), 1):
            if '"DS4P' in line and "..." not in line:
                bad.append("%s:%d  %s" % (f.relative_to(ROOT).as_posix(), i, line.strip()))
    assert not bad, "DS4P 报文又有人自己拼了一份，改格式另一边不会红：\n" + "\n".join(bad)


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("映射在发送端按手柄取表，不按位号取表")
@pytest.mark.description(
    "前置：映射页把十二格写到「哪台手柄」名下（map@<owner>），换个位号那张表不跟着丢。"
    "期望：PadBus 按键那一刻读的是这位手柄的表，Cfg.map 也仍然按手柄解析。"
    "失败会怎样：发送端退回按位号取，换位号之后那一位名下什么表都没有，"
    "用户按自己调好的表按键，报文里发的还是物理键码——页面对、日志对，只有游戏里的键是错的。")
def test_映射在发送端按手柄取表():
    src = ROOT / "android" / "app" / "src" / "com" / "jamlee" / "ds4ipad"
    pad = (src / "PadBus.java").read_text(encoding="utf-8")
    assert ("cfg().map(port" in pad or "cfg().mapFor(port" in pad), (
        "PadBus 不再按这位手柄取映射表：按键时读的必须是 cfg().map(port…) 或 mapFor(port…)")
    assert "s.defMap" in pad, (
        "PadBus 取表时不再给型号默认表留位：没有存过表的手柄只能读到恒等，Joy-Con 的 △/□ 又要手改")
    cfg = (src / "Cfg.java").read_text(encoding="utf-8")
    assert "public String map(int p) { return mapFor(p); }" in cfg, (
        "Cfg.map 不再转到 mapFor，老调用点会绕过「按手柄取表」回到按位号那套")
    assert '"map@" + o' in cfg, "Cfg 里已经没有按手柄存的键（map@<owner>）"


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("映射页画的是这位手柄此刻真正在用的那张表")
@pytest.mark.description(
    "前置：没有存过表的手柄用的是一张型号默认表（Joy-Con 的 △/□ 对调）。"
    "期望：MapActivity 载入十二格时传入同一个默认值，页面与发送侧同一张表。"
    "失败会怎样：页面画恒等、发送侧用对调表，用户看到的和按下去的不是一回事；"
    "他随手点一格保存，型号默认就被一张恒等表的副本覆盖掉了。")
def test_映射页显示发送侧那张表():
    map_ = (ROOT / "android" / "app" / "src" / "com" / "jamlee" / "ds4ipad" / "MapActivity.java"
            ).read_text(encoding="utf-8")
    assert "cfg.mapFor(pad, PadBus.get().defaultMapOf(pad))" in map_, (
        "MapActivity 又只读存过的表：型号默认表进不了页面，用户看到的是另一张")


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("MTRIG 只有一个拼装点，肩键连招的格式由 core/MacroWire 决定")
@pytest.mark.description(
    "连招帧表 MTRIG 也是两个生产者：实体手柄走 PadBus（用 core/MacroWire），屏幕手柄当初是手拼的。"
    "手拼那一份新增一条「按住 R1 镜像」这种规则时，另一份不会红——表现是屏幕手柄出招不翻、"
    "实体手柄正常，而两边的用例都绿。这条检查把拼装点收成一处。")
def test_连招报文只有一个拼装点():
    src = ROOT / "android" / "app" / "src" / "com" / "jamlee" / "ds4ipad"
    bad = []
    for f in sorted(src.rglob("*.java")):
        if f.name in ("MacroWire.java", "Proto.java"):   # 拼装点 + 协议字定义本身
            continue
        for i, line in enumerate(f.read_text(encoding="utf-8").splitlines(), 1):
            if "TOK_MTRIG" in line:
                bad.append("%s:%d  %s" % (f.relative_to(ROOT).as_posix(), i, line.strip()))
    assert not bad, "MTRIG 又有人自己拼了一份，改帧表格式另一边不会红：\n" + "\n".join(bad)


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("守护进程白名单与手机发出的协议字一致，且只有一处定义")
@pytest.mark.description(
    "dsipadd 在转发前按前缀白名单过滤，没在白名单里的包直接扔掉、日志都不留。GONE 就是这么丢的："
    "手机写着 P空、iPad 上卡片照旧。白名单写在 C 里、协议字写在 protocol.json 里，两边各改各的，"
    "所以这条检查把两者对起来：手机可能发的每个前缀都必须在白名单里，白名单里也不许多出没人发的。")
def test_守护进程白名单与协议字一致():
    import json as _json
    tokens = _json.loads((ROOT / "protocol.json").read_text(encoding="utf-8"))["tokens"]
    forwarded = {"DS4P "} | {tokens[k]["value"] for k in ("NAME", "ID", "MOVED", "FORGET",
                                                          "GONE", "MTRIG")}
    # 白名单只有一个定义：ios/daddlogic.h 里的 d_classify + d_forward。
    # 设备上的 dsipadd.c 与桌面上的 test/fakeipad.c 都编这一份，所以环回套件断言的是产品代码。
    logic = (ROOT / "ios" / "daddlogic.h").read_text(encoding="utf-8")
    found = set(re.findall(r'd_starts\(b, n, "([^"]+)"', logic))
    found.discard("WHOAMI")
    found.discard("OPEN ")
    found.discard("PONG ")   # 返回方向：手机回答 PING，只用于算延时，不转发
    found.discard(tokens["RDMFI_UP"]["value"])  # rdmfi heartbeat to the daemon: state only, not forwarded
    missing = sorted(forwarded - found)
    stale = sorted(found - forwarded)
    assert not missing, "白名单会把这些包扔掉：%s（手机发了，iPad 那头永远收不到）" % ", ".join(missing)
    assert not stale, "白名单里有没人发的字：%s（协议字改了名没跟着改）" % ", ".join(stale)

    guard = [l for l in logic.splitlines() if "int d_forward(int kind)" in l]
    assert guard, "找不到 d_forward 的定义，daddlogic.h 结构变了就更新这条检查"
    body = logic[logic.index("int d_forward(int kind)"):]
    body = body[:body.index("}")]
    for name in sorted(found):
        const = "D_" + name.strip().upper()
        assert const in body, "%s 认出来了却没进 d_forward，包还是会被扔" % const

    # 两处消费者都必须走这一份，谁自己又抄一遍 memcmp 就红
    for rel in ("ios/dsipadd/dsipadd.c", "ios/test/fakeipad.c"):
        text = (ROOT / rel).read_text(encoding="utf-8")
        assert "daddlogic.h" in text, "%s 没有 include daddlogic.h" % rel
        assert "d_classify(" in text, "%s 没走 d_classify，判定又分家了" % rel



@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("iPad 仍按末尾字母区分实体手柄与屏幕手柄")
@pytest.mark.description(
    "PadFrame 发 K 或 V，DsiPad.m 取报文最后一个字符当来源标记；卡片徽标写「实体」还是「屏幕」"
    "就看它。基准文件的 K/V 两行与这里的读法必须成对存在：改了发送端没人读、改了读法没人发，"
    "都会让徽标写错而两端各自的用例全绿。")
def test_iPad按末尾字母认来源():
    ios = (ROOT / "ios" / "DsiPad" / "DsiPad.m").read_text(encoding="utf-8")
    assert "buf[blen - 1] == 'K'" in ios and "'V'" in ios, \
        "DsiPad.m 不再按末尾 K/V 判来源，卡片徽标会写错（发送端仍发 K/V）"
    golden = ROOT / "test" / "golden" / "pad_frame.txt"
    assert golden.exists(), "缺 %s：PadFrame 的字节没有基准，改了不会红" % golden
    rows = [l for l in golden.read_text(encoding="utf-8").splitlines()
            if l and not l.startswith("#")]
    kinds = {r.split("|")[0] for r in rows}
    assert {"K", "V"} <= kinds, "基准里 K 与 V 都至少要有一行，否则只钉住了一半的发送路径"


# The probe files are a contract with the test layer: a scenario that reads `renderedTheme` cannot
# see a writer that renamed it to `paintedTheme`. Nothing else checks this pair — the ObjC side has
# no compiler here until Xcode lands, and a renamed field fails as "None" deep inside a scenario,
# which reads like a product bug rather than a typo.
IPAD_STATE_FIELDS = {
    "theme", "themeIdx", "renderedTheme", "cardGrey", "bg", "hideBg",
    "langMode", "logCount", "zh", "devices", "phoneIps", "ts",
}
PHONE_STATE_FIELDS = {"theme", "themeIdx", "source", "ts"}
# 手机自己那份「无障碍开没开」，单独一个文件：state.json 只在换肤时重写，混进去会是陈的
PHONE_ACC_FIELDS = {"on", "ts"}
# What a scenario actually reads. Every one of these has to appear in test/bdd by name; a field
# written but never read is dead weight, and a field read but never written is a permanent None.
SCENARIO_READS = {"theme", "bg", "langMode", "zh", "devices", "phoneIps", "logCount",
                  "renderedTheme", "cardGrey"}


def _probe_block(src, name):
    """Probe.java 里一个写盘方法自己那一段：从它的声明到下一个方法的声明。
    按方法边界切，不按「theme 到 page」这种顺序切——中间插一个方法就会把别人的字段算进来。"""
    start = src.index("static void %s(" % name)
    nxt = src.find("static void ", start + 1)
    return src[start:] if nxt < 0 else src[start:nxt]


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("探针字段：写的一方、读的一方、用例读的名字三处一致")
@pytest.mark.description(
    "iPad 的 state.json 由 DsiPad.m 写、手机的由 Probe.java 写，两边都被 test/bdd/domain.py 按名字读。"
    "改一个字段名而另一边没改，场景里只会读到 None，报出来像产品坏了；ObjC 在这台机器上编译不了，"
    "所以这条静态检查是唯一会先红的地方。新增字段也必须同时改这里，免得悄悄写了一个没人读的字段。")
def test_探针字段三处一致():
    ios = (ROOT / "ios" / "DsiPad" / "DsiPad.m").read_text(encoding="utf-8")
    block = ios[ios.index("NSDictionary *st = @{"):]
    block = block[:block.index("};")]
    ipad_written = set(re.findall(r'@"([A-Za-z][A-Za-z0-9_]*)":', block))
    missing = sorted(IPAD_STATE_FIELDS - ipad_written)
    extra = sorted(ipad_written - IPAD_STATE_FIELDS)
    assert not missing, "DsiPad.m 没写这些字段了：%s（用例读的是 None，报出来像产品坏了）" % ", ".join(missing)
    assert not extra, "DsiPad.m 多写了没人认的字段：%s（要么加进契约，要么删掉）" % ", ".join(extra)

    java = (ROOT / "android" / "app" / "src" / "com" / "jamlee" / "ds4ipad" / "Probe.java"
            ).read_text(encoding="utf-8")
    state = _probe_block(java, "theme")
    phone_written = set(re.findall(r'o\.put\("([A-Za-z][A-Za-z0-9_]*)"', state))
    missing = sorted(PHONE_STATE_FIELDS - phone_written)
    extra = sorted(phone_written - PHONE_STATE_FIELDS)
    assert not missing, "Probe.java 的 state.json 少了：%s" % ", ".join(missing)
    assert not extra, "Probe.java 的 state.json 多了没人认的字段：%s" % ", ".join(extra)

    domain = (HERE / "bdd" / "domain.py").read_text(encoding="utf-8")
    conftest = (HERE / "bdd" / "conftest.py").read_text(encoding="utf-8")

    acc = _probe_block(java, "acc")
    acc_written = set(re.findall(r'o\.put\("([A-Za-z][A-Za-z0-9_]*)"', acc))
    assert acc_written == PHONE_ACC_FIELDS, (
        "Probe.java 的 acc.json 写的是 %s，契约要 %s（提示条按这份判断亮灭，改名就没人读得到）"
        % (sorted(acc_written), sorted(PHONE_ACC_FIELDS)))
    paddev = (HERE / "bdd" / "paddev.py").read_text(encoding="utf-8")
    assert "acc.json" in paddev and "phone_acc" in domain, (
        "test/bdd 没读 acc.json（paddev 读文件、domain 翻成人话）：写了却没人读，等于没验那份判断")
    unread = sorted(f for f in SCENARIO_READS
                    if '"%s"' % f not in domain and '"%s"' % f not in conftest)
    assert not unread, ("bdd 里没按名字读这些字段：%s（写了却没人读，等于没验）"
                        % ", ".join(unread))


KEY_FILE_SUFFIXES = (".jks", ".keystore", ".p12", ".pem", ".bks")
KEY_PASSWORD_LITERAL = re.compile(r'(?:store|key)Password\s*[=:]\s*["''][^"'']+["'']')


def tracked():
    out = subprocess.run(["git", "ls-files"], cwd=ROOT, capture_output=True, text=True,
                         encoding="utf-8", check=True)
    return [l for l in out.stdout.splitlines() if l]


@pytest.mark.description(
    "仓库是公开的：一个密钥库提交进来，任何人都能签出能覆盖安装的同名包。"
    "这里查两件事——被跟踪的文件名里没有密钥库，构建脚本里没有写死的口令，"
    "口令只从环境变量进来（AGENTS.md 的四个 DSIPAD_* 变量）。")
def test_仓库里没有密钥库与明文口令():
    names = [p for p in tracked() if p.lower().endswith(KEY_FILE_SUFFIXES)]
    assert not names, "这些密钥库被跟踪了，挪出仓库并轮换：%s" % ", ".join(names)

    offenders = []
    for rel in tracked():
        path = ROOT / rel
        # A file deleted in the working tree but not yet committed is still tracked: it has nothing
        # to scan, and failing to stat it says nothing about a password in the repository.
        if not path.exists() or path.stat().st_size > 512 * 1024:
            continue
        try:
            text = path.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        if KEY_PASSWORD_LITERAL.search(text):
            offenders.append(rel)
    assert not offenders, "这些文件写死了签名口令，改成读环境变量：%s" % ", ".join(offenders)


@pytest.mark.title("仓库没有新增的 .ps1 / .cmd / .bat 包装脚本")
@pytest.mark.description(
    "前置：仓库里的脚本统一用 Python，只有 Gradle 自带的 `android/gradlew.bat` 例外。"
    "期望：被 git 跟踪的 `.ps1` / `.cmd` / `.bat` 只有 `android/gradlew.bat`。"
    "失败会怎样：Windows 专用包装脚本越积越多，Linux/CI 跑不了同一套入口，脚本也各写各的。")
def test_no_new_shell_wrapper_scripts():
    wrappers = [p for p in tracked()
                if p.lower().endswith((".ps1", ".cmd", ".bat"))
                and p != "android/gradlew.bat"]
    assert not wrappers, "不要新增包装脚本，改用 Python：%s" % ", ".join(wrappers)


FLOORS = ROOT / "test" / "floors.json"
# Every file that registers a step: the conftest that owns the fixtures, plus one module per page or
# machine. They are read as one set — a step registered in `steps/mapping.py` counts exactly like one
# written inline, and a duplicate between two files is the same silent override as within one.
STEP_SOURCES = ([HERE / "bdd" / "conftest.py"]
                + sorted((HERE / "bdd" / "steps").glob("*.py")))
KNOWN_LEVELS = ("pre-commit", "pre-push", "pre-release", "device")
KNOWN_LAYERS = ("unit", "contract", "loopback", "bdd-module", "bdd-single", "bdd-cross",
                "build", "device-emulator", "device-real", "ui", "ui-ipad", "release-smoke")


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("用例下限登记表是可读的 JSON，名字都是真的")
@pytest.mark.description(
    "门禁按 test/floors.json 里的数守用例：少一条就红。文件读不出来时门禁会静默地不守任何人，"
    "所以这里先把它当契约检查一遍——键必须是真档位、真层名，值必须是正数。")
def test_用例下限表可读():
    body = json.loads(FLOORS.read_text(encoding="utf-8"))
    assert isinstance(body, dict) and body, "floors.json 是空的或不是对象"
    unknown = [k for k in body if k not in KNOWN_LEVELS]
    assert not unknown, "这些键不是档位：%s" % ", ".join(unknown)
    for level, layers in body.items():
        assert isinstance(layers, dict), "%s 下面不是对象" % level
        bad = [l for l in layers if l not in KNOWN_LAYERS]
        assert not bad, "%s 里有不认识的层：%s" % (level, ", ".join(bad))
        for layer, n in layers.items():
            assert isinstance(n, int) and n > 0, "%s / %s 的下限不是正整数：%r" % (level, layer, n)


DEVICE_UI = HERE / "device_ui.py"
GATE = HERE / "gate.py"
SHARED_SKILLS = ROOT / ".agents" / "skills"
DEVICE_UI_FLAGS = {"--filter", "--force-install", "--install-only"}


def _device_ui_flags():
    """Every `--flag` literal device_ui.py compares argv against."""
    src = DEVICE_UI.read_text(encoding="utf-8")
    return set(re.findall(r'a\s*(?:==|\.startswith\()\s*"(--[a-z-]+)"', src))


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("设备只有 `--level device` 一扇门，一趟跑完全部设备层")
@pytest.mark.description(
    "真值取自 `test/gate.py` 与 `test/device_ui.py` 的源码。期望：设备档位欠齐四层设备层"
    "（bdd-single / bdd-cross / ui / device-real），界面那一段不带过滤跑全部用例；`device_ui.py` "
    "只认 --filter / --force-install / --install-only 三个开关，没有窄口子预设；`AGENTS.md` 与共享技能"
    "不教人用带开关的 `device_ui.py` 单跑。失败会怎样：又出现 `--smoke` 这类窄入口，设备被借来的那几分钟"
    "只答了一小半问题，剩下的真机结论还得再等一次插线。")
def test_设备入口只有一次跑完全部设备层():
    gate = GATE.read_text(encoding="utf-8")
    assert re.search(r'^DEVICE_LAYERS\s*=\s*\("bdd-single",\s*"bdd-cross",\s*"ui",\s*"device-real"\)',
                     gate, re.M), "gate.py 的 DEVICE_LAYERS 不再是四层设备层"
    assert '"device": DEVICE_LAYERS' in gate, "EXPECT_LAYERS 的 device 没有用 DEVICE_LAYERS"
    assert re.search(r'\[PY, "-X", "utf8", str\(ROOT / "test" / "device_ui\.py"\)\]', gate), \
        "设备档位调 device_ui.py 时带了参数（例如 --filter），不再是整轮 36 条"
    assert _device_ui_flags() == DEVICE_UI_FLAGS, (
        "device_ui.py 的开关不是那三个：%s" % sorted(_device_ui_flags()))
    docs = [ROOT / "AGENTS.md"] + sorted(SHARED_SKILLS.glob("*/SKILL.md"))
    told = ["%s: %s" % (d.relative_to(ROOT), line.strip())
            for d in docs for line in d.read_text(encoding="utf-8").splitlines()
            if re.search(r"device_ui\.py\s+--", line)]
    assert told == [], "文档或技能教人用带开关的 device_ui.py 单跑设备：%s" % "；".join(told)


HOOK = ROOT / ".githooks" / "pre-commit"


@pytest.mark.epic("交付质量")
@pytest.mark.feature("跨端一致性")
@pytest.mark.suite("跨端一致性检查")
@pytest.mark.title("预提交钩子在 `main` 上拒绝提交")
@pytest.mark.description(
    "真值取自 `.githooks/pre-commit` 的源码。期望：钩子先读当前分支名，HEAD 是 `main` 时直接退出 1，"
    "且这一步排在跑门禁之前。失败会怎样：改动又直接提交到 `main`，绕过分支和 PR；等发现时只能把提交"
    "搬到分支再把 `main` 退回去。")
def test_预提交钩子拒绝在main上提交():
    hook = HOOK.read_text(encoding="utf-8")
    assert "git symbolic-ref --quiet --short HEAD" in hook, "钩子不再读当前分支名"
    guard = re.search(r'if \[ "\$branch" = "main" \]; then.*?exit 1', hook, re.S)
    assert guard, "钩子没有拒绝 main 上的提交"
    assert hook.index(guard.group(0)) < hook.index("test/gate.py --level pre-commit"), \
        "拒绝要排在跑门禁之前"
