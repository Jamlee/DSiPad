#!/usr/bin/env python3
# 变异检查：把一个已知缺陷放回去，确认指定用例真的会红，然后还原。
#
#   python test\mutate.py --check     # 跑一遍：每条变异都必须「放回缺陷变红、还原变绿」（pre-push 用这一档）
#   python test\mutate.py             # 只列出变异清单，不跑
#
# 为什么要有它：反向验证原本是我手动做的一次动作——把 `KeyMap.target` 改成原样返回、看到两条红、
# 再改回来。这件事本身没有留在仓库里。三个月后重构一次，那几条用例可能又变回「自己证自己」，
# 而没有任何机制会告诉我。用例全绿不等于它们守得住缺陷，只有「把缺陷放回去它必须红」能说明。
#
# 每条变异都由三样死东西组成：文件、要换掉的唯一子串、换上去的缺陷版，外加跑哪条用例。
# 子串必须只出现一次：出现零次说明代码改过、这条变异已经失效，要当场报错而不是静静放过。

import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ANDROID = ROOT / "android"
PY = sys.executable

MUTATIONS = [
    {
        "name": "映射表原样返回（用户报的那个缺陷）",
        "file": "android/app/src/com/jamlee/ds4ipad/core/KeyMap.java",
        "find": "return parse(csv)[bit];",
        "replace": "return bit; /* mutation */",
        "test": ("gradle", "KeyWireTest"),
        "why": "键码 → 位序 → 映射 → 报文这条链断了，KeyWireTest 必须红",
    },
    {
        "name": "换位号时不再放掉旧位号（幽灵手柄）",
        "file": "android/app/src/com/jamlee/ds4ipad/core/PadTx.java",
        "find": "if (gone != PortMove.NONE && gone != pendingGone) out.add(PadFrame.gone(gone));",
        "replace": "/* mutation: GONE dropped */",
        "test": ("gradle", "PadTxTest"),
        "why": "出站列表里少了 GONE，旧位号永远不退场，PadTxTest 必须红",
    },
    {
        "name": "报文来源字母 K 写成 V（iPad 卡片徽标认错）",
        "file": "android/app/src/com/jamlee/ds4ipad/core/PadFrame.java",
        "find": "frame(port, seq, state, 'K')",
        "replace": "frame(port, seq, state, 'V') /* mutation */",
        "test": ("gradle", "KeyWireTest"),
        "why": "整行字面量差一个字母，KeyWireTest 与黄金帧都必须红",
    },
    {
        "name": "UI 只信钩子，不看探针（点到了不等于生效）",
        "file": "test/bdd/domain.py",
        "find": "if before == after:",
        "replace": "if False and before == after:  # mutation",
        "test": ("pytest", "test/test_hook.py"),
        "why": "双来源退化成单来源，test_hook.py 必须红",
    },
    {
        "name": "丢失也记账（Transport 的返回值不看）",
        "file": "android/app/src/com/jamlee/ds4ipad/core/PadBook.java",
        "find": "        if (!delivered) return;\n        wire = port;",
        "replace": "        wire = port; /* mutation: booked even when dropped */",
        "test": ("gradle", "PadBookTest"),
        "why": "帧没送出去也当成送出去了，补帧点被往后推、状态正文也记上了；PadBookTest 必须红",
    },
    {
        "name": "摇杆 Y 轴不翻（推上变成往下走）",
        "file": "ios/rdlogic.h",
        "find": "case 1: return -ly;",
        "replace": "case 1: return ly; /* mutation */",
        "test": ("ipad", "pad"),
        "why": "GCController 的 y 向上为正、wire 是向下为正，翻了才是「推上是上」；"
               "iPad 的 pad 组必须红——这条以前只能靠人拿手柄试",
    },
    {
        "name": "回收时不管位号合法（越界写表）",
        "file": "ios/rdlogic.h",
        "find": "if (port <= 0 || port >= RD_MAX_PORTS) return NO;",
        "replace": "if (port < 0) return NO; /* mutation */",
        "test": ("ipad", "pad"),
        "why": "位号 0 与越界都被当成合法，离线回收会去回收 P1 或写错一格；iPad 的 pad 组必须红",
    },
    {
        "name": "连招的 send 抛异常（被 UI 线程吞掉）",
        "file": "android/app/src/com/jamlee/ds4ipad/VirtualPadActivity.java",
        "find": "byte[] out = macro.getBytes(\"UTF-8\");",
        "replace": "if (macro != null) throw new IllegalStateException(\"mutation\");\n"
                   "                byte[] out = macro.getBytes(\"UTF-8\");",
        # 只点名这一条方法，不跑整个类：另一条「按住 L1 再点面键」要把两根手指注入画布，
        # emulator 上第二根会被窗口管理器拒（投递 false、画布一个 touch 都收不到），跟缺陷无关。
        # 这一条走的是「回调 → MTRIG 离开手机」那一段，正是这个缺陷藏在的地方，两台机器上都成立。
        "test": ("device", "com.jamlee.ds4ipad.ui.PadMacroPressTest"
                            "#收到连招回调就要按这张卡自己的位号发出去"),
        "why": "这条缺陷 2026-12-09 真发生过：UI 线程 send 抛异常、catch 里只写一行日志，"
               "页面正常、卡片绿色、游戏里不出招。PadMacroPressTest 必须红——它断言的是"
               "「有一个 MTRIG 包离开手机」，不是「页面显示已绑」",
    },
]


def command(test):
    """(命令行, 环境, 工作目录)。Gradle 自己找不到 JDK，没设 JAVA_HOME 时会秒退，
    看起来就像「用例红了」——必须显式带上，否则整件事变成自欺。"""
    kind, target = test
    if kind == "gradle":
        env = dict(os.environ)
        # 不能继承外面的 JAVA_HOME：这个 shell 里它可能指着 Java 8，Gradle 会直接报
        # "Your build is currently configured to use JVM 8" 然后退出 1——那看起来和「用例红了」
        # 一模一样，会让整轮变异检查变成自欺。用构建实际在用的那个 JDK。
        env["JAVA_HOME"] = os.environ.get("MUTATE_JAVA_HOME") or r"D:\install_dev\as\jbr"
        return ([str(ANDROID / "gradlew.bat"), ":app:testDebugUnitTest", "--offline",
                 "--rerun-tasks", "--tests", target], env, ANDROID)
    if kind == "device":
        # 真机用例：改的这段在 Activity 里，JVM 那层根本看不见它（onMacro 只在真机 UI 线程上跑）。
        # device_ui.py 自己编包、走文件管理安装、再 am instrument；它非零退出就是有用例红了。
        env = dict(os.environ)
        env["JAVA_HOME"] = os.environ.get("MUTATE_JAVA_HOME") or r"D:\install_dev\as\jbr"
        return ([PY, "-X", "utf8", str(ROOT / "test" / "device_ui.py"),
                 "--filter=%s" % target], env, ROOT)
    if kind == "ipad":
        # iPad 侧的纯逻辑在 Mac 上编译运行（没有 Xcode 工程），所以这条变异要 SSH 过去。
        # 一轮约 10 秒：编译 5 秒、跑一组不到 1 秒，是仓库里最便宜的变异槽。
        return ([PY, "-X", "utf8", "-m", "pytest", str(ROOT / "test" / "test_ipad_small.py"),
                 "-q", "--no-header", "-k", target], dict(os.environ), ROOT)
    return ([PY, "-X", "utf8", "-m", "pytest", target, "-q"], dict(os.environ), ROOT)


def run(test):
    cmd, env, cwd = command(test)
    r = subprocess.run(cmd, cwd=str(cwd), env=env, capture_output=True, text=True,
                       encoding="utf-8", errors="replace")
    if os.environ.get("MUTATE_DEBUG"):
        print("   [debug] rc=%r out=%r err=%r" % (r.returncode, (r.stdout or "")[-300:],
                                                 (r.stderr or "")[-300:]))
    return r.returncode, (r.stdout or "") + (r.stderr or "")


# Gradle 把用例结果写死在 app/build/test-results 下，而 gate 最后统计的正是这个目录。变异跑完
# 之后这里会多出「红的」那几个类的 XML，还有 --tests 只重写一部分留下的旧文件——gate 会把它们
# 一起数进去（460 条、9 个失败），看起来像产品坏了。所以跑之前盆一份，跑完原样放回。
RESULTS = ANDROID / "app" / "build" / "test-results" / "testDebugUnitTest"
# JvmResults 是 Gradle 的测试监听器，每跑一次就往这里追加。变异那几次红跑也会追进来，
# gate 合并时就会看到重复 id 和 9 条失败。
ROWS_DIR = ROOT / "out" / "test-results"


def snapshot_results():
    if not RESULTS.is_dir():
        return None
    keep = Path(tempfile.mkdtemp(prefix="mutate-results-")) / "r"
    keep.mkdir()
    shutil.copytree(RESULTS, keep / "xml")
    if ROWS_DIR.is_dir():
        shutil.copytree(ROWS_DIR, keep / "rows")
    return keep


def restore_results(keep):
    if keep is None:
        return
    shutil.rmtree(RESULTS, ignore_errors=True)
    shutil.copytree(keep / "xml", RESULTS)
    if (keep / "rows").is_dir():
        shutil.rmtree(ROWS_DIR, ignore_errors=True)
        shutil.copytree(keep / "rows", ROWS_DIR)
    shutil.rmtree(keep.parent, ignore_errors=True)


def main():
    if "--check" not in sys.argv:
        for m in MUTATIONS:
            print("- %s\n    文件 %s\n    期望 %s" % (m["name"], m["file"], m["why"]))
        print("\n%d 条变异；加 --check 才会真的跑" % len(MUTATIONS))
        return 0

    only = None
    for i, arg in enumerate(sys.argv):
        if arg == "--only" and i + 1 < len(sys.argv):
            only = int(sys.argv[i + 1])
    picked = [(n, m) for n, m in enumerate(MUTATIONS, 1) if only in (None, n)]

    bad = []
    keep = snapshot_results()
    try:
        for n, m in picked:
            path = ROOT / m["file"]
            original = path.read_text(encoding="utf-8")
            hits = original.count(m["find"])
            if hits != 1:
                bad.append("%s：变异的替换目标出现了 %d 次（应该是 1 次），这条已经失效" % (m["name"], hits))
                print("[FAIL] %s —— 替换目标出现 %d 次" % (m["name"], hits))
                continue
            try:
                path.write_text(original.replace(m["find"], m["replace"]), encoding="utf-8", newline="")
                red_rc, red_out = run(m["test"])
            finally:
                path.write_text(original, encoding="utf-8", newline="")
            green_rc, green_out = run(m["test"])
            if green_rc != 0 and not any(k in green_out for k in ("passed", "failed")):
                # 这一次根本没跑起来：pytest 一行统计都没打印，说明进程死在收包之前 —— Mac 的
                # SSH 隧道掉一下、AVD 的 UiAutomation 没连上，都长这个样子。判成「还原后还是红」
                # 会把人指到用例上去，而那边什么也没错。再跑一次，仍是空才报。
                print("   %s：还原那次没跑起来（一行统计都没有），再跑一次" % m["name"])
                green_rc, green_out = run(m["test"])
            if m["test"][0] in ("ipad", "device") and red_rc == 2 and (
                    " skipped" in red_out or "neither a pass nor a failure" in red_out):
                print("[skip] %s —— 这一条要真机/Mac 在场，本轮没做（不算通过）" % m["name"])
                continue
            if red_rc == 0:
                bad.append("%s：缺陷放回去了，用例还是绿的" % m["name"])
                print("[FAIL] %s —— 该红没红" % m["name"])
                for line in [l for l in red_out.strip().splitlines() if l.strip()][-3:]:
                    print("       " + line)
            elif green_rc != 0:
                bad.append("%s：还原之后用例仍然红" % m["name"])
                print("[FAIL] %s —— 还原后还是红的" % m["name"])
                lines = [l for l in green_out.splitlines()
                         if any(k in l for k in ("error:", "FAILED", "tests completed", "cannot find"))]
                for line in (lines or [l for l in green_out.strip().splitlines() if l.strip()])[-4:]:
                    print("       " + line.strip()[:160])
            else:
                print("[ ok ] %s —— 放回缺陷变红，还原变绿" % m["name"])
    finally:
        restore_results(keep)

    if bad:
        print("\n变异检查没通过：%d 条" % len(bad))
        for line in bad:
            print("  - " + line)
        return 1
    print("\n%d 条变异全部被抓住：这些用例守的是缺陷，不只是守着自己" % len(MUTATIONS))
    return 0


if __name__ == "__main__":
    sys.exit(main())