# The documents state numbers that the code owns: the listening ports, how many instrumented cases
# exist, and the package type of the .deb. These cases read the truth out of the code and assert
# the prose against it, so a change in one without the other is red instead of silently stale. The
# other two guard the language of `CHANGELOG.md` and keep lab-only install details out of README
# and the install docs. The last two guard the fair copy of the README diagram: it is drawn in
# ASCII, and both languages carry the same drawing.

import json
import re
import sys
import unicodedata
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

pytestmark = [
    pytest.mark.small,
    pytest.mark.parent_suite("契约 · 跨端一致性（small）"),
    pytest.mark.epic("文档与代码一致"),
    pytest.mark.feature("文档与代码一致"),
    pytest.mark.suite("文档与代码一致"),
]

PLAN = ROOT / "TEST-PLAN.zh-CN.md"
AGENTS = ROOT / "AGENTS.md"
CHANGELOG = ROOT / "CHANGELOG.md"
PROTOCOL = ROOT / "protocol.json"
APP_TEST = ROOT / "android" / "app" / "appTest" / "java" / "com" / "jamlee" / "ds4ipad" / "ui"
BUILD_DEB = ROOT / "scripts" / "build_deb.py"
DEBIAN = ROOT / "scripts" / "DEBIAN"
CJK = re.compile(r"[\u4e00-\u9fff]")


def ports_in_protocol():
    """Every port the two ends actually use, as `protocol.json` declares them."""
    body = json.loads(PROTOCOL.read_text(encoding="utf-8"))
    return {int(spec["value"]) for spec in body["ports"].values()}


def ports_in_plan():
    """The numbers in the section 1.1 table, which is the only place the ports are listed."""
    text = PLAN.read_text(encoding="utf-8")
    section = text.split("### 1.1", 1)[1].split("###", 1)[0]
    return {int(n) for n in re.findall(r"^\|\s*(\d{3,5})\s*\|", section, re.M)}


def instrumented_cases():
    """How many `@Test` methods the instrumented sources declare."""
    return sum(len(re.findall(r"^\s*@Test\b", p.read_text(encoding="utf-8"), re.M))
               for p in APP_TEST.glob("*.java"))


def deb_arch():
    """The package type the packaging script builds, read from the script and its control template."""
    script = re.search(r'^ARCH\s*=\s*"([^"]+)"', BUILD_DEB.read_text(encoding="utf-8"), re.M)
    control = re.search(r"^Architecture:\s*(\S+)", (DEBIAN / "control").read_text(encoding="utf-8"), re.M)
    assert script and control, "读不到 .deb 的包类型：scripts/build_deb.py 的 ARCH，或 scripts/DEBIAN/control"
    return script.group(1), control.group(1)


def cjk_lines(text):
    """Every line of `text` that holds a CJK character, numbered, so the failure names the offender."""
    return ["第 %d 行：%s" % (number, line.strip())
            for number, line in enumerate(text.splitlines(), 1) if CJK.search(line)]


USER_DOCS = (ROOT / "README.md", ROOT / "README.zh-CN.md",
             ROOT / "docs" / "INSTALL.md", ROOT / "docs" / "INSTALL.zh-CN.md")
LAB_ONLY = re.compile(
    r"Failure \[-99\]|file manager|文件管理器|pm install|/data/local/tmp/su|"
    r"PC install attack detected|test/phone\.py")


def lab_only_hits(doc):
    """Lines in a user doc that carry a test-phone-only install workaround."""
    return ["%s:%d %s" % (doc.name, number, line.strip())
            for number, line in enumerate(doc.read_text(encoding="utf-8").splitlines(), 1)
            if LAB_ONLY.search(line)]


FENCE = "```"
DIAGRAM_MARK = "UDP 9000"


def fenced_blocks(doc):
    """Every fenced block in `doc`, as (the line the block starts on, its lines)."""
    blocks, block, start = [], None, 0
    for number, line in enumerate(doc.read_text(encoding="utf-8").splitlines(), 1):
        if line.startswith(FENCE):
            if block is None:
                block, start = [], number
            else:
                blocks.append((start, block))
                block = None
        elif block is not None:
            block.append(line)
    return blocks


def ambiguous_in_fences(doc):
    """`file:line U+XXXX the line` for every East Asian ambiguous-width character inside a fence."""
    hits = []
    for start, block in fenced_blocks(doc):
        for offset, line in enumerate(block):
            for ch in line:
                if unicodedata.east_asian_width(ch) == "A":
                    hits.append("%s:%d U+%04X %s" % (doc.name, start + offset + 1, ord(ch), line.strip()))
                    break
    return hits


def diagram(doc):
    """The one fenced block in `doc` that draws the wire between the phone and the iPad."""
    return [block for _, block in fenced_blocks(doc) if any(DIAGRAM_MARK in line for line in block)][0]


@pytest.mark.title("文档列的端口就是 protocol.json 里的那四个")
@pytest.mark.description(
    "真值取自 `protocol.json` 的 ports。期望：`TEST-PLAN.zh-CN.md` 1.1 表格里列出的端口集合与它完全相同，"
    "不多不少——多一个是不存在监听的口，少一个是文档漏了口。"
    "失败会怎样：照着文档排查连通性的人会去查一个没人 bind 的端口，或者漏掉真正在听的那个。")
def test_plan_lists_the_protocol_ports():
    assert ports_in_plan() == ports_in_protocol(), (
        "只在文档：%s；只在 protocol.json：%s"
        % (sorted(ports_in_plan() - ports_in_protocol()),
           sorted(ports_in_protocol() - ports_in_plan())))


@pytest.mark.title("文档写的界面用例数就是 @Test 的条数")
@pytest.mark.description(
    "真值取自 `android/app/appTest/**` 里 `@Test` 的个数。期望：`AGENTS.md` 的分层表与 "
    "`TEST-PLAN.zh-CN.md` 的设备档表写的是同一个数字，且等于真值。"
    "失败会怎样：删掉或新增一条界面用例，文档继续说旧数字，读报告的人以为跑全了。")
def test_docs_name_the_real_case_count():
    count = instrumented_cases()
    agents = re.search(r"(\d+) instrumented cases", AGENTS.read_text(encoding="utf-8"))
    plan = re.search(r"手机界面 (\d+) 条（instrumented）", PLAN.read_text(encoding="utf-8"))
    assert agents and plan, "文档里找不到用例数的说法（AGENTS.md 的 `N instrumented cases`，TEST-PLAN 的 `手机界面 N 条`）"
    assert (int(agents.group(1)), int(plan.group(1))) == (count, count), (
        "AGENTS.md 写 %s、TEST-PLAN 写 %s、代码里有 %d 条"
        % (agents.group(1), plan.group(1), count))


@pytest.mark.title(".deb 的包类型在脚本、control 与文档三处一致")
@pytest.mark.description(
    "真值取自 `scripts/build_deb.py` 的 `ARCH`。期望：`scripts/DEBIAN/control` 的 `Architecture` 与它相同，"
    "文档里 `dsipad_<version>_<arch>.deb` 的写法也用同一个值。"
    "失败会怎样：包名或 control 里换了包类型，用户照着文档敲 `dpkg -i` 找不到文件，或者装到一台认不出它的设备上。")
def test_deb_package_type_matches_the_docs():
    arch, control_arch = deb_arch()
    assert control_arch == arch, "build_deb.py 的 ARCH 是 %s，control 的 Architecture 是 %s" % (arch, control_arch)
    stale = []
    for doc in (ROOT / "README.md", ROOT / "README.zh-CN.md", ROOT / "AGENTS.md",
                ROOT / "docs" / "INSTALL.md", ROOT / "docs" / "INSTALL.zh-CN.md",
                ROOT / "docs" / "build.md"):
        for line in doc.read_text(encoding="utf-8").splitlines():
            for name in re.findall(r"dsipad_[\w.<>]+_([\w-]+)\.deb", line):
                if name != arch:
                    stale.append("%s: %s" % (doc.name, line.strip()))
    assert stale == [], ".deb 的包类型写成了别的：%s" % "；".join(stale)


@pytest.mark.title("CHANGELOG.md 通篇是英语，没有汉字")
@pytest.mark.description(
    "真值取自根目录 `CHANGELOG.md` 的全文。期望：全文不含 CJK 字符（`\\u4e00`–`\\u9fff`）——"
    "连引号里的界面文字（如「选右」「锁」）、按钮名和游戏名也算，译成英语单词，或写成反引号里的标识符。"
    "失败会怎样：`CHANGELOG.md` 是发版时给外面读的英文文档，一条中文标签就让读它的人看不懂这次改了什么；"
    "`.agents/skills/changelog/SKILL.md` 说这条文件只能是英语，文件和它写的规则也就对不上。"
    "修的办法是改文案，不是放松或删掉这条用例。")
def test_changelog_has_no_cjk():
    found = cjk_lines(CHANGELOG.read_text(encoding="utf-8"))
    assert found == [], "CHANGELOG.md 里还有中文：\n" + "\n".join(found)


ENGLISH_DOCS = tuple(p for p in sorted((ROOT / "docs").glob("*.md"))
                     if not p.name.endswith(".zh-CN.md"))


@pytest.mark.title("英文文档（docs/*.md，中文版除外）不夹中文界面词")
@pytest.mark.description(
    "真值取自 `docs/*.md` 中文件名不以 `.zh-CN.md` 结尾的英文文档。期望：全文不含 CJK 字符——"
    "界面按钮用应用里已有的英文文案写进反引号，或像 bench 窗口那样用英文单词描述，不在英文文档里夹"
    "「换槽」「选右」这类中文界面词。失败会怎样：英文读者在功能说明里遇到没翻译的中文按钮，和代码/界面"
    "对不上；`AGENTS.md` 规定英文文档只用英语，这条用例把规则钉住。")
def test_english_docs_have_no_cjk():
    found = []
    for doc in ENGLISH_DOCS:
        found.extend("%s:%s" % (doc.name, hit) for hit in cjk_lines(doc.read_text(encoding="utf-8")))
    assert found == [], "英文文档里还有中文：\n" + "\n".join(found)


@pytest.mark.title("README 和安装文档不写测试机专用安装办法")
@pytest.mark.description(
    "真值取自 `README.md`、`README.zh-CN.md`、`docs/INSTALL.md`、`docs/INSTALL.zh-CN.md` 四份用户文档。"
    "期望：不出现测试手机的 ROM 绕过办法（`Failure [-99]`、`file manager`、`文件管理器`、`pm install`、"
    "`/data/local/tmp/su`、`PC install attack detected`、`test/phone.py`）。失败会怎样：新用户照着 README "
    "或安装文档去文件管理器装 APK，而普通 Android 的标准路径本来就是 `adb install -r`；测试机限制该留在 "
    "`AGENTS.md` 和 `TEST-PLAN.zh-CN.md`，混进用户文档就把内部测试环境当成产品说明。")
def test_user_docs_carry_no_lab_only_install_workaround():
    found = []
    for doc in USER_DOCS:
        found.extend(lab_only_hits(doc))
    assert found == [], "用户文档里混入测试机专用说明：\n" + "\n".join(found)


@pytest.mark.title("用户文档的代码块不用东亚洲歧义宽度的字符")
@pytest.mark.description(
    "真值取自四份用户文档里 ``` 围起来的代码块。期望：块内没有 East Asian Width 为 Ambiguous 的字符——"
    "制表线 `─│┌┬└` 和实心三角 `▶` 属于这一类，在西文等宽字体里占一列，在中文等宽字体里占两列。"
    "失败会怎样：同一张架构图在西文终端对齐、在中文终端每遇到一个这样的字符就右移一列，"
    "读者看到的连线与文件里写的列不是同一列；图画成 ASCII（`-`、`|`、`+`、`>`）就不会动。"
    "修的办法是重画那张图，不是放宽这条用例。")
def test_user_doc_fences_hold_no_ambiguous_width_glyph():
    found = []
    for doc in USER_DOCS:
        found.extend(ambiguous_in_fences(doc))
    assert found == [], "代码块里有按两列渲染的字符：\n" + "\n".join(found)


@pytest.mark.title("两份 README 的架构图逐行相同")
@pytest.mark.description(
    "真值取自 `README.md` 里含 `UDP 9000` 的那个代码块。期望：`README.zh-CN.md` 里同一个代码块与它逐行相同——"
    "同一张图只有一份画法，两种语言只翻图外的说明文字。失败会怎样：中文版照着中文字符宽度手工挪列，"
    "两张图各错一处，谁也不再配得上旁边那段话。")
def test_both_readmes_carry_the_same_diagram():
    english, chinese = diagram(ROOT / "README.md"), diagram(ROOT / "README.zh-CN.md")
    assert english == chinese, ("两份 README 的架构图不同：\n英文：\n%s\n中文：\n%s"
                                % ("\n".join(english), "\n".join(chinese)))

