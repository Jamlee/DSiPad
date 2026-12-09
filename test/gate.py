#!/usr/bin/env python3
# 发版门禁。一个入口，三档强度：
#
#   --level pre-commit   ~15s  静态检查 + 单元 + 自动化测试              （提交前跑）
#   --level pre-push     ~5min 再加整包构建（dex/aapt/签名）+ iPad 界面 XCUITest（要 Mac）  （推之前跑）
#   --level pre-release  ~70s  再加产物校验、模拟器、真机场景、归档  （打 tag 前跑）
#
# pre-release 不是 git 的钩子名，是本项目给「发版前」这一档起的名字。
#
# 所有 runner 写同一份 `test-results/v1` JSON Lines；gate 只做三件事：跑、合并、判定。
# 没有报告框架在链路里：`out/test-results/merged.json` 是唯一结果文件，
# 判定就是控制台的 `== 自动化测试 ==` 一段加退出码，不落任何文件。
#
# 设备不在场时 pytest.skip（Java 侧同样 skip），结果里记 skipped —— 跳过绝不算通过。
#
# 模拟器相关开关：--skip-emulator 跳过整个模拟器段。

import json
import os
import re
import shutil
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

import behaviors
import testresults

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "out"
RESULTS = OUT / "test-results"
PY = sys.executable

# 老名字留一年：fast/push/release 照旧能用，内部统一成新档位名。
LEVELS = {"fast": "pre-commit", "push": "pre-push", "release": "pre-release",
          "pre-commit": "pre-commit", "pre-push": "pre-push", "pre-release": "pre-release"}

args = sys.argv[1:]
level = "pre-commit"
for i, a in enumerate(args):
    if a in ("--level", "-l"):
        want = args[i + 1].lower()
        if want not in LEVELS:
            raise SystemExit("档位只能是 %s，收到 %s" % ("/".join(sorted(LEVELS)), want))
        level = LEVELS[want]
skip_build = "--skip-build" in args
skip_device = "--skip-device" in args
skip_emulator = "--skip-emulator" in args
# The iPad UI layer builds the Xcode project and drives it on a simulator, so it lives on the Mac.
# --skip-ipad-ui is the explicit waiver; without it a missing Mac is a SKIP like any other.
skip_ipad_ui = "--skip-ipad-ui" in args
# `dist/v<version>/` holds the artefact people download. Re-running the device layers must not
# quietly replace it with a build nobody tested; cutting a release stays a separate, deliberate act.
skip_archive = "--skip-archive" in args
# A skip is not a pass. pre-commit is the one level where that has to hurt: a scene that quietly
# skipped still exits 0, the pipeline stays green, and nothing about the code was verified. So any
# skip fails pre-commit unless the caller says --allow-skip and writes down why (a laptop without
# the phone on it is a legitimate reason; a scene that "usually" skips is not).
allow_skip = "--allow-skip" in args

steps = []
fail = 0
t_start = time.time()


def head(t):
    print("\n== %s ==" % t)


class Absent(RuntimeError):
    """Raised by a step whose environment is missing. Recorded as a skip, never as a pass."""


def run(name, fn):
    """Run one step; an exception records a failure with its reason and the gate moves on.

    A step may raise Absent instead, which is recorded as a skip: the environment is missing
    (no phone, no iPad, ROM blocking the install), so nothing about the code was verified.
    """
    global fail
    t0 = time.time()
    try:
        fn()
        ms = int((time.time() - t0) * 1000)
        print("   [ ok ] %s  (%d ms)" % (name, ms))
        steps.append({"name": name, "ms": ms, "state": "ok"})
    except Absent as e:
        ms = int((time.time() - t0) * 1000)
        print("   [SKIP] %s  —— %s (%d ms)" % (name, e, ms))
        steps.append({"name": name, "ms": ms, "state": "skip", "why": str(e)})
    except Exception as e:                       # noqa: BLE001 —— 门禁要接住一切
        ms = int((time.time() - t0) * 1000)
        why = str(e) or e.__class__.__name__
        print("   [FAIL] %s  (%d ms)" % (name, ms))
        for line in why.splitlines():
            print("          " + line)
        fail += 1
        steps.append({"name": name, "ms": ms, "state": "fail", "why": why})


def skip(name, why):
    print("   [SKIP] %s  —— %s" % (name, why))
    steps.append({"name": name, "ms": 0, "state": "skip", "why": why})


def sh(cmd, cwd=None):
    r = subprocess.run([str(c) for c in cmd], cwd=cwd)
    if r.returncode != 0:
        raise RuntimeError("%s 退出码 %d" % (Path(str(cmd[1] if len(cmd) > 1 else cmd[0])).name,
                                            r.returncode))


def gradle(*tasks):
    """Run Gradle tasks with the JDK that Gradle actually needs (17+), not whatever JAVA_HOME says."""
    import device_ui
    g, jh = device_ui.gradle(), device_ui.java_home()
    if not g or not jh:
        raise RuntimeError("need Gradle and a JDK 17+ (set java_home_gradle / sdk in AGENTS.local.md)")
    env = dict(os.environ)
    env["JAVA_HOME"] = jh
    env.setdefault("ANDROID_HOME", str(device_ui.sdk_dir() or ""))
    env.setdefault("ANDROID_SDK_ROOT", env["ANDROID_HOME"])
    r = subprocess.run([g, "--no-daemon", "-q"] + list(tasks),
                       cwd=str(ROOT / "android"), env=env)
    if r.returncode != 0:
        raise RuntimeError("gradle %s exited with %d" % (" ".join(tasks), r.returncode))


def copy_apk():
    """assembleDebug writes a signed APK; the gate and test_apk.py expect out/DSiPad.apk."""
    src = ROOT / "android" / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
    if not src.exists():
        raise RuntimeError("no APK at %s" % src)
    OUT.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(src, OUT / "DSiPad.apk")


def need_pytest():
    """A missing test dependency is an absent environment, not a code failure.

    Without this check `python -m pytest` dies with "No module named pytest" and the step
    reports a bare exit code 1 — the reader cannot tell a broken contract from an unprovisioned
    machine. Raise Absent with the fix instead, the same rule a missing device follows.
    """
    import importlib.util
    missing = [m for m in ("pytest", "pytest_bdd")
               if importlib.util.find_spec(m) is None]
    if missing:
        raise Absent("this Python (%s) lacks %s — run: %s -m pip install -r test/requirements.txt"
                     % (PY, ", ".join(missing), PY))


def suite(*target):
    """一个 pytest 套件，结果由 conftest 写成 `pytest.jsonl`。

    `--rootdir` 必须显式指到 test/：这个仓库根上有 .git，pytest 会把 rootdir 定到仓库根，
    用例 nodeid 就变成 test\\test_xxx.py，结果里的层和文件归属会多出一层。

    A pytest run exits 0 even when every case inside skipped, so the gate has to read the counts
    itself. A skip fails the step at every level (`-rs` prints the reason each one gave), unless
    the caller passed --allow-skip: "no Mac answering, so the iPad's pure logic was not compiled"
    is a reason to write down, not a green tick. It used to fail only at pre-commit, which meant
    pre-push — the last gate before handing a build to someone else — could print 通过 with a whole
    layer vanished: no Mac took 9 cases away, no clang took 25.
    """
    need_pytest()
    r = subprocess.run([PY, "-X", "utf8", "-m", "pytest", "-q", "--no-header", "-rs",
                        "--rootdir", str(ROOT / "test")] + list(target),
                       cwd=str(ROOT / "test"), capture_output=True, text=True,
                       encoding="utf-8", errors="replace")
    out = (r.stdout or "") + (r.stderr or "")
    tail = out.strip().splitlines()[-40:]
    if r.returncode != 0:
        print("\n".join("          " + l for l in tail))
        raise RuntimeError("\n".join(tail[-12:]) or "pytest failed")
    skipped = sum(int(m.group(1)) for m in re.finditer(r"(\d+) skipped", out))
    print("          " + "  ".join(l for l in out.strip().splitlines() if " passed" in l
                                   or " skipped" in l or " failed" in l)[:200])
    if skipped and allow_skip:
        print("          --allow-skip：%d 条跳过被放行，这一层没有人证明过" % skipped)
    elif skipped:
        why = [l for l in out.splitlines() if l.startswith("SKIPPED")]
        print("\n".join("          " + l for l in why[:12]))
        raise RuntimeError("%s：%d 条用例被跳过。SKIP 不算通过：要么让它真跑，要么 --allow-skip 并写明原因"
                           % (level, skipped))


def emulator_suite():
    """跑模拟器套件，但它退出码 0 不算数：实验室一台 AVD 都没交出来时，六条里五条是 skipped，
    pytest 照样返回 0。那种情况按「环境不在场」记跳过，不记通过——绿灯必须代表真跑过。"""
    need_pytest()
    r = subprocess.run([PY, "-X", "utf8", "-m", "pytest", "-q", "--no-header",
                        "--rootdir", str(ROOT / "test"), "test_emulator.py"],
                       cwd=str(ROOT / "test"), capture_output=True, text=True,
                       encoding="utf-8", errors="replace")
    tail = (r.stdout or "").strip().splitlines()[-6:]
    for line in tail:
        print("          " + line)
    if r.returncode != 0:
        raise RuntimeError("\n".join(tail) or (r.stderr or "")[-2000:])
    passed = skipped = 0
    for line in (r.stdout or "").splitlines():
        m = re.search(r"(\d+) passed", line)
        if m:
            passed = int(m.group(1))
        m = re.search(r"(\d+) skipped", line)
        if m:
            skipped = int(m.group(1))
    if skipped and passed <= 1:
        raise Absent("实验室没交出可用 AVD：%d 条跳过、只有 %d 条真跑（看 AGENTS.local.md 的 "
                     "emulator.url 那台机器）" % (skipped, passed))


def emulator_label():
    """AVD name plus API level for the run metadata, or "none".

    Read-only: never starts a device just to fill a label in. The API level is part of the label
    because the same suite is run against 26 / 27 / 28 / 29 / 30, and a report that only says
    "Android11" cannot be compared with the one before it.
    """
    try:
        import emutray
    except Exception:                              # noqa: BLE001
        return "none"
    if not emutray.base_url():
        return "none"
    dev_id = emutray.default_device()
    try:
        dev = emutray.find(dev_id)
    except Exception:                              # noqa: BLE001
        return dev_id
    api = (dev or {}).get("androidapi")
    return "%s (API %s)" % (dev_id, api) if api else dev_id


def device_label():
    """The phone attached right now: model / Android release / adb serial, or "none".

    Read-only, like the emulator label: a missing phone stays "none", it is never guessed. The
    serial is part of it because the phone moves between addresses (a LAN link, a USB cable) and
    "PBDM00 on Android 10" alone does not say which run this is.
    """
    try:
        import device_ui
    except Exception:                              # noqa: BLE001
        return "none"
    try:
        sdk = device_ui.sdk_dir()
        if not sdk or not device_ui.devices(sdk):
            return "none"
        return device_ui.host_label(sdk)
    except Exception:                              # noqa: BLE001
        return "none"


def android_label():
    """Android release of the device the UI suite ran on, e.g. "10 (API 29)", or "none".

    The phone wins when one is attached: that is where `device_ui.py` ran the UI cases. With no
    phone it falls back to the laboratory AVD. Read off the device itself rather than the AVD
    name: the name is a label someone typed, the property is what the cases actually ran against.
    Absent device stays "none", never guessed.
    """
    try:
        import device_ui
        sdk = device_ui.sdk_dir()
        if sdk and device_ui.devices(sdk):
            return device_ui.android_release(sdk) or "unknown"
    except Exception:                              # noqa: BLE001
        pass
    try:
        import emutray
    except Exception:                              # noqa: BLE001
        return "none"
    if not emutray.base_url():
        return "none"
    try:
        dev = emutray.find(emutray.default_device())
    except Exception:                              # noqa: BLE001
        return "none"
    target = (dev or {}).get("adbTarget")
    if not target or target not in emutray.adb_devices():
        return "none"
    try:
        return emutray.android_of(target) or "unknown"
    except Exception:                              # noqa: BLE001
        return "unknown"


COVERAGE = ""


def jacoco():
    """Run the coverage report task and read two numbers back.

    Only the JVM suites are instrumented. The UI and device cases run in another process, so every
    line they touch counts as missed here — the step name says 仅 JVM 单测 for that reason, and
    `out/coverage.txt` lists the classes nothing covers at all. Reading this figure as
    whole-app coverage is exactly how a report starts lying.
    """
    gradle(":app:jacocoTestReport", "-x", ":app:testDebugUnitTest")
    root = ET.parse(str(OUT / "jacoco.xml")).getroot()

    def pair(kind):
        c = next(x for x in root.findall("counter") if x.get("type") == kind)
        return int(c.get("covered")), int(c.get("missed"))

    lc, lm = pair("LINE")
    bc, bm = pair("BRANCH")
    line_pct = 100.0 * lc / max(lc + lm, 1)
    branch_pct = 100.0 * bc / max(bc + bm, 1)

    rows = []
    for src in root.findall(".//sourcefile"):
        missed = sum(int(c.get("missed")) for c in src.findall("counter") if c.get("type") == "LINE")
        covered = sum(int(c.get("covered")) for c in src.findall("counter") if c.get("type") == "LINE")
        rows.append((covered, missed, src.get("name")))
    rows.sort()
    (OUT / "coverage.txt").write_text(
        "lines %d/%d = %.1f%%\nbranches %d/%d = %.1f%%\n\n"
        "classes with no coverage (file, missed lines):\n" % (
            lc, lc + lm, line_pct, bc, bc + bm, branch_pct)
        + "\n".join("  %-28s %d" % (name, missed) for covered, missed, name in rows
                    if covered == 0)[:6000],
        encoding="utf-8")
    global COVERAGE
    COVERAGE = "line %.1f%% / branch %.1f%% (JVM only)" % (line_pct, branch_pct)


def ledger():
    """Print the five coverage figures side by side, plus ready/meeting counts.

    One percentage cannot describe this project: JaCoCo only sees the JVM process, the phone's UI
    runs in another one, the iPad is a different machine and the daemon is a different binary. So
    each layer gets its own denominator and its own line, and the first line answers the only
    question a reader actually has — how many of those denominators have a number at all
    (口径就绪) and how many of them meet their target (达标).
    """
    rows, ready, met = [], 0, 0

    def add(name, value, ok_ready, ok_met):
        nonlocal ready, met
        ready += 1 if ok_ready else 0
        met += 1 if ok_met else 0
        rows.append("   %-13s %s" % (name, value))

    # local unit: the only layer with a real number today. Targets: no uncovered class in core/,
    # no uncovered branch there either -- whole-repo percentages are not the goal, since the UI
    # lines can only be lit by a device.
    xml = OUT / "jacoco.xml"
    if xml.exists():
        try:
            root = ET.parse(str(xml)).getroot()
            line_c = next(int(c.get("covered")) for c in root.findall("counter") if c.get("type") == "LINE")
            line_m = next(int(c.get("missed")) for c in root.findall("counter") if c.get("type") == "LINE")
            br_c = next(int(c.get("covered")) for c in root.findall("counter") if c.get("type") == "BRANCH")
            br_m = next(int(c.get("missed")) for c in root.findall("counter") if c.get("type") == "BRANCH")
            core_bad = 0
            core_all = 0
            for pkg in root.findall("package"):
                if not pkg.get("name").endswith("/core"):
                    continue
                for src in pkg.findall("sourcefile"):
                    core_all += 1
                    missed = sum(int(c.get("missed")) for c in src.findall("counter")
                                 if c.get("type") == "LINE")
                    core_bad += 1 if missed else 0
            add("local unit",
                "line %.1f%%  branch %.1f%%   core %d/%d 类行级满分" % (
                    100.0 * line_c / max(line_c + line_m, 1),
                    100.0 * br_c / max(br_c + br_m, 1), core_all - core_bad, core_all),
                True, core_bad == 0)
        except (ET.ParseError, StopIteration, ValueError) as e:
            add("local unit", "jacoco.xml 读不出来（%s）" % e, False, False)
    else:
        add("local unit", "未跑（pre-push 才有数字；pre-commit 只看上面的断言）", False, False)

    # The three device-side layers have no counter yet. Printing 未开 instead of a made-up number is
    # the point of the ledger: it says what is missing instead of hiding it in an average.
    cov = OUT / "code_coverage"
    add("instrumented", "已开（%s）" % cov if cov.exists() else "未开", cov.exists(), False)
    add("iPad", "未开", False, False)
    add("dsipadd", "未开", False, False)
    # conformance: the golden rows are separate JUnit cases, so the count comes from the report
    # Gradle just wrote, not from a literal in this file. A skipped case is not a pass, and a
    # missing report means the layer did not run — say so instead of printing 0 of N.
    golden = ROOT / "test" / "golden" / "pad_frame.txt"
    reports = ROOT / "android" / "app" / "build" / "test-results" / "testDebugUnitTest"
    ran = good = 0
    for f in sorted(reports.glob("TEST-*PadFrameGoldenTest.xml")) if reports.exists() else []:
        try:
            root = ET.parse(str(f)).getroot()
        except (ET.ParseError, OSError):
            continue
        for case in root.iter("testcase"):
            if case.find("skipped") is not None:
                continue
            ran += 1
            if case.find("failure") is None and case.find("error") is None:
                good += 1
    if ran:
        add("conformance", "%d / %d" % (good, ran), True, good == ran)
    elif golden.exists():
        rows = len([l for l in golden.read_text(encoding="utf-8").splitlines()
                    if l.strip() and not l.startswith("#")])
        add("conformance", "未跑（基准 %d 行）" % rows, False, False)
    else:
        add("conformance", "未跑", False, False)

    dead = OUT / "deadcode.txt"
    dead_n = unwritten_n = 0
    if dead.exists():
        for line in dead.read_text(encoding="utf-8").splitlines():
            if not re.match(r"^\S+\.java:\d+ ", line):
                continue
            if line.rstrip().endswith("unwritten"):
                unwritten_n += 1
            else:
                dead_n += 1
    print("\n== 覆盖口径 ==")
    print("   口径就绪 %d/5 · 达标 %d/5" % (ready, met))
    for r in rows:
        print(r)
    print("   %-13s %d" % ("deadcode", dead_n))
    print("   %-13s %d" % ("unwritten", unwritten_n))


# 必须插着手机或点亮 iPad 才跑得动的层。用来把「这台机器上就能跑」和「设备在场才跑」两个分母分开。
# ui-ipad rides on a simulator, but it is still a screen: it needs the Mac and Xcode, and nothing
# about it runs on the machine that types the commit.
NEEDS_DEVICE = ("bdd-single", "bdd-cross", "device-emulator", "device-real", "ui", "ui-ipad")


def layer_rows():
    """按 `layer` 归堆，给控制台和页面用同一份数字。"""
    agg = {}
    for row in testresults.read_merged():
        name = row.get("layer") or "unknown"
        r = agg.setdefault(name, {"n": 0, "ok": 0, "skip": 0, "bad": 0, "s": 0.0})
        r["n"] += 1
        r["s"] += max(0.0, (row.get("duration_ms") or 0) / 1000.0)
        status = row.get("status")
        if status == "passed":
            r["ok"] += 1
        elif status == "skipped":
            r["skip"] += 1
        else:
            r["bad"] += 1
    return agg


def print_layers():
    """控制台上的按层小表：条数、跳过、失败、耗时，全部现算。"""
    agg = layer_rows()
    if not agg:
        return
    names = {
        "unit": "单元 · 纯计算", "contract": "契约 · 跨端一致性",
        "loopback": "环回 · 守护进程/弱网", "bdd-single": "BDD · 单机",
        "bdd-module": "BDD · 模块", "bdd-cross": "BDD · 跨端",
        "device-emulator": "设备 · 模拟器", "device-real": "设备 · 真机",
        "build": "构建产物", "ui": "UI · 屏幕", "ui-ipad": "UI · iPad 屏幕",
    }
    order = ("unit", "contract", "loopback", "bdd-module", "bdd-single", "bdd-cross",
             "build", "device-emulator", "device-real", "ui", "ui-ipad")
    keys = sorted(agg, key=lambda k: (order.index(k) if k in order else len(order), k))
    total = {"n": 0, "ok": 0, "skip": 0, "bad": 0, "s": 0.0}
    print("\n== 按层 ==")
    for k in keys:
        r = agg[k]
        print("   %s | %d 条 | 通过 %d | 跳过 %d | 失败 %d | %.1fs" % (
            names.get(k, k), r["n"], r["ok"], r["skip"], r["bad"], r["s"]))
        for key in total:
            total[key] += r[key]
    print("   合计 | %d 条 | 通过 %d | 跳过 %d | 失败 %d | %.1fs" % (
        total["n"], total["ok"], total["skip"], total["bad"], total["s"]))
    # 一个分母藏两个来源：这台机器上就能跑的，和必须插着手机 / 点亮 iPad 才有意义的。
    # 混在一起看，「396 条全绿」像是覆盖了全部；其实真机那几十条一条没动。
    off = sum(r["n"] for k, r in agg.items() if k not in NEEDS_DEVICE)
    need = total["n"] - off
    print("   可离线 | %d 条（提交前跑得动）" % off)
    print("   需在场 | %d 条（手机 / iPad / 模拟器在场才跑得动）" % need)
    if level != "pre-release":
        # Name only what this level really did not run. The iPad UI layer moved into pre-push, so a
        # fixed sentence that still lists it would tell the reader the opposite of what happened.
        absent = ["手机界面（instrumented）", "真机 E2E"]
        if level == "pre-commit":
            absent.insert(0, "iPad 界面")
        print("   本阶段未执行：%s —— 更高档位才跑，所以「0 失败」只代表上面这几层"
              % " · ".join(absent))


def verdict():
    """判定条：只打到控制台。明细在 merged.json，判定就是这一段输出加退出码。"""
    try:
        reg = behaviors.load()
        cases = behaviors.read_cases()
        rows = behaviors.measure(reg, cases, level)
        print(behaviors.console(reg, cases, level))
        s = behaviors.summary(rows)
        # 只有 pre-release 才按未覆盖卡门禁：低阶段本来就不跑设备层，这时把「本阶段没跑」当成
        # 「没人测」，既不准确，也会让每次提交都红。
        if level == "pre-release" and s["open_gaps"]:
            global fail
            fail += 1
            print("   门禁不通过：%d 个测试套件没有自动化用例（decision=test），见上面「未覆盖」"
                  % len(s["open_gaps"]))
    except (OSError, ValueError, KeyError) as e:
        print("\n[WARN] 测试报告没算出来：%s" % e)


def environment():
    """写一份 run.json：档位、提交号、时间、机器。页面不依赖它，排查时用。"""
    commit = ""
    try:
        commit = subprocess.run(["git", "-C", str(ROOT), "rev-parse", "--short", "HEAD"],
                                capture_output=True, text=True).stdout.strip()
    except OSError:
        pass
    agg = layer_rows()
    body = {
        "gate": level,
        "commit": commit or "(uncommitted)",
        "time": time.strftime("%Y-%m-%d %H:%M:%S"),
        "os": sys.platform,
        "python": sys.version.split()[0],
        "emulator": emulator_label(),
        "device": device_label(),
        "android": android_label(),
        "coverage": COVERAGE,
        "scope": {"groups": len(agg), "cases": sum(r["n"] for r in agg.values())},
        "behaviors": behaviors.summary_line(level),
    }
    RESULTS.mkdir(parents=True, exist_ok=True)
    (RESULTS / "run.json").write_text(json.dumps(body, ensure_ascii=False, indent=2),
                                     encoding="utf-8")


print("门禁 -- %s   (%s)" % (level, ROOT))

def wipe(d):
    """Delete a results directory, tolerating a handle someone still holds.

    Windows refuses to remove a directory that an editor, an antivirus scan or a leftover preview
    server has open. Retry a few times, then clear the contents instead: an empty directory is as
    good as a new one, and the gate should not die on cleanup.
    """
    for attempt in range(5):
        try:
            shutil.rmtree(d)
            return
        except OSError as e:
            if attempt == 4:
                print("          %s 删不掉（%s），改为清空内容" % (d, e))
            time.sleep(0.6)
    if not d.exists():
        return
    for child in d.iterdir():
        try:
            if child.is_dir():
                shutil.rmtree(child)
            else:
                child.unlink()
        except OSError:
            pass


# 清上一轮结果，免得判定里出现「这次没跑、上次还在」的旧套件
wipe(RESULTS)
RESULTS.mkdir(parents=True, exist_ok=True)

# 1) 静态检查
if level != "pre-release" or not skip_build:
    head("静态检查")
    run("跨端一致性（生成物 / 主题 / 主题图 / 版本号）",
        lambda: suite("test_contract.py"))
    # 覆盖率回答「哪些行没执行」，这一条回答「哪些名字没人调」。两种情况互相看不见：
    # 零读但覆盖 100%（用例自己调它）与零覆盖但活着（异常分支）都会在只做其中一项时漏掉。
    # --strict-writes：读到却从没被赋值的字段也算失败。那种字段只有"半截功能忘了接"一个来源，
    # 编译器一声不响、每个调用点都判 == null 返回，表现是「这段功能就是不生效」。
    run("引用扫描：没人读的成员、从没人赋值的字段（deadcode.txt）",
        lambda: sh([PY, "-X", "utf8", str(ROOT / "test" / "deadcode.py"), "--check", "--strict-writes"],
                   cwd=str(ROOT)))

# 2) 编译 + 单元 + 自动化测试（JUnit 5，Gradle 的 JVM 测试任务）
if not skip_build:
    head("编译 + 用例")
    # --rerun-tasks: the gate wipes test-results first, and an UP-TO-DATE test task writes nothing.
    # Without it the page comes out with the Python cases only and no unit ones.
    run("单元 · 纯计算（small）：Gradle 编译 + JUnit 5",
        lambda: gradle(":app:testDebugUnitTest", "--rerun-tasks"))
    # The iPad's pure logic is compiled and run on the Mac, so it is a small case like the JVM ones:
    # no device, no signing, no app build involved.
    run("iPad 纯逻辑（small）：下标 / 探针字段 / 语言 / 收件人",
        lambda: suite("test_ipad_small.py"))
    # The iPad's tap hook answers instead of failing when it cannot find a control. Twenty-six UI
    # cases ride on it, so "found: 0" has to be a red, not a report to look at later. Pure Python,
    # no device: this is the cheapest place to keep that promise honest.
    run("自点口子（small）：找不到控件 / 被盖住 / 没处理函数都要红",
        lambda: suite("test_hook.py"))
    # JUnit XML is what CI and editors read. Its whole value is that "did not run" and "ran and
    # failed" stay two different things, so the writer gets cases of its own.
    run("报告（small）：JUnit XML 里失败 / 跳过 / 没执行要分得开",
        lambda: suite("test_junit_xml.py"))
    # The daemon's front door, on loopback: no iPad, no LAN, no jailbreak. ios/test/fakeipad.c
    # compiles the same ios/daddlogic.h the device runs, so this asserts product code.
    run("环回与弱网（medium）：白名单 / 扫描应答 / 镜像来源 / 端口被占 / 进程挂起 / 两路并发 / 丢包乱序重复",
        lambda: suite("test_fakeipad.py"))

# 3) 整包构建
apk = OUT / "DSiPad.apk"
if level != "pre-commit" and not skip_build:
    head("整包构建")
    run("Gradle assembleDebug + 取包",
        lambda: (gradle(":app:assembleDebug"), copy_apk()))
    # androidTest 源集只有到 pre-release 的 connectedDebugAndroidTest 才会被编译。控件 id 改名、
    # 重构删掉测试依赖的类，于是都要等插上手机、跑二十五分钟才发现；让它先过一遍编译器，十几秒。
    run("AndroidTest 编译（medium）：instrumented 用例进编译器",
        lambda: gradle(":app:assembleDebugAndroidTest"))
    # 覆盖率不进 pre-commit：它要跑一次完整的 jacocoTestReport，几十秒，而且提交前那一步
    # 已经是秒级的「编译 + 用例」，再加一个生成报告的任务就不再是「秒级小测试」。
    # 数字本身也只是 JVM 一个进程的：手机界面与真机用例在另一个进程里，JaCoCo 看不见。
    run("覆盖率（JaCoCo，仅 JVM 单测）：行 / 分支百分比", jacoco)
    # 变异检查：把七条已知缺陷放回去，确认对应用例真的会红，再还原。全绿只说明用例跑了，
    # 这条说明它们守的是缺陷。不进 pre-commit：八次 Gradle 单测约两分钟，提交前那一步是秒级的。
    run("变异检查（medium）：七条已知缺陷放回去，指定用例必须红",
        lambda: sh([PY, "-X", "utf8", str(ROOT / "test" / "mutate.py"), "--check"], cwd=str(ROOT)))

    head("iPad 界面")
    # XCUITest is the only suite that taps a control on the iPad build: the self-tap hook answers a
    # verdict, it does not press anything. The project is compiled and driven on the Mac, so this
    # fails for one of exactly two reasons -- the code is broken, or the Mac/Xcode/simulator is not
    # there (exit 2, recorded as a SKIP that names what is missing).
    def ipad_ui():
        r = subprocess.run([PY, "-X", "utf8", str(ROOT / "test" / "ipad_ui.py")],
                           capture_output=True, text=True, encoding="utf-8", errors="replace")
        out = (r.stdout or "") + (r.stderr or "")
        for line in out.strip().splitlines()[-8:]:
            print("          " + line)
        if r.returncode == 2:
            why = [l.split("—", 1)[1].strip() for l in out.splitlines()
                   if "—" in l and "SKIP" in l.upper()]
            raise Absent(why[0] if why else "iPad UI environment absent")
        if r.returncode != 0:
            raise RuntimeError("not every iPad UI case passed")

    if skip_ipad_ui:
        skip("UI · iPad 屏幕（medium）：齿轮开设置页 / 主题页列出全部主题",
             "指定了 --skip-ipad-ui")
    else:
        run("UI · iPad 屏幕（medium）：齿轮开设置页 / 主题页列出全部主题", ipad_ui)

# 4) 产物校验 + 真机 + 归档
if level == "pre-release":
    head("产物校验")
    run("apk 包名 / 版本 / 签名", lambda: suite("test_apk.py"))

    def archive():
        cfg = json.loads((ROOT / "test" / "contract.json").read_text(encoding="utf-8"))
        if not apk.exists():
            raise RuntimeError("缺少 %s，先构建" % apk)
        d = ROOT / "dist" / ("v%s" % cfg["version"]["name"])
        d.mkdir(parents=True, exist_ok=True)
        (d / "DSiPad.apk").write_bytes(apk.read_bytes())
        (d / "version.json").write_text(json.dumps(cfg, ensure_ascii=False, indent=2), encoding="utf-8")
        import hashlib
        h = hashlib.sha256(apk.read_bytes()).hexdigest()
        (d / "sha256.txt").write_text("SHA256  %s  DSiPad.apk\n" % h, encoding="ascii")
        print("          %s" % d)

    if skip_archive:
        skip("归档到 dist/", "指定了 --skip-archive：不覆盖已发布的产物")
    else:
        run("归档到 dist/", archive)

    head("模拟器")
    # The lab borrows a device instead of demanding one: the API boots an AVD, adb reaches it over
    # the LAN. No configuration means no laboratory on this machine, which is a skip like any
    # other absent environment -- never a pass, which is why the check happens here and not only
    # inside pytest (a fully skipped suite still exits 0).
    import emutray

    if skip_emulator:
        skip("模拟器：服务 / 开机 / 语言 / 版本 / 冷启动 / 首页文案", "指定了 --skip-emulator")
    elif not emutray.base_url():
        skip("模拟器：服务 / 开机 / 语言 / 版本 / 冷启动 / 首页文案",
             "AGENTS.local.md 里没有 emulator.url")
    else:
        run("模拟器：服务 / 开机 / 语言 / 版本 / 冷启动 / 首页文案",
            emulator_suite)

    head("真机前置")
    # 两轮 pre-release 都红在了不是代码的地方：手机屏幕睡了、App 停在英文档位、iPad 锁着屏。
    # 每次十分钟，而且只有在失败输出的尾巴里才看得出来。真机用例开跑之前先把台面看一眼。
    import preflight

    blockers = preflight.report()

    head("真机测试")
    if skip_device:
        skip("设备 · 真机检查（large）", "指定了 --skip-device")
        skip("UI · 手机界面（large）", "指定了 --skip-device")
        skip("BDD · 单机（small）", "指定了 --skip-device")
        skip("BDD · 跨端（medium）", "指定了 --skip-device")
    elif blockers:
        # What is missing is not in the code; running on would only repeat the same reason.
        # Record it as SKIP and name it.
        reason = "真机前置未就绪：%s（python test\\preflight.py 可单独重查）" % blockers[0]
        skip("设备 · 真机检查（large）", reason)
        skip("UI · 手机界面（large）", reason)
        skip("BDD · 单机（small）", reason)
        skip("BDD · 跨端（medium）", reason)
    else:
        run("设备 · 真机检查（large）：iPad 守护 / iPad 应答 / 手机 PING / 手机版本",
            lambda: suite("test_device.py"))
        # Behaviour scenarios: one Gherkin feature per user-visible interaction. Split by size so a
        # red line already says where to look: small broke on the iPad alone, medium spans both ends.
        run("BDD · 单机（small）：iPad 换肤 / 设置页齿轮 / 语言档位 / 包内插画",
            lambda: suite("-m", "small", "bdd"))
        run("BDD · 跨端（medium）：手机跟随 / 后台追平 / 两端的冷启动被 HELLO 重新认领",
            lambda: suite("-m", "medium", "bdd"))
        # The UI suite needs an attached phone. Exit code 2 means the environment is absent
        # (no device, screen off, locked, install blocked by the ROM): a skip, never a pass,
        # which is the same rule test_device.py applies through pytest.skip.
        def ui():
            rc = subprocess.run([PY, "-X", "utf8", str(ROOT / "test" / "device_ui.py")]).returncode
            if rc == 2:
                raise Absent("device environment absent: no phone, screen off, locked,"
                             " or the ROM blocked the install")
            if rc != 0:
                raise RuntimeError("not every device UI case passed")

        run("UI · 手机界面（large）：首页 / 配置页 / 屏幕手柄", ui)

# 5) 合并结果：所有 runner 写同一份 JSONL，这里只做合并、校验、出页面
report_error = None
try:
    environment()
    payload = testresults.merge(strict=True, level=level)
    agg = layer_rows()
    cases = sum(r["n"] for r in agg.values())
    skips = sum(r["skip"] for r in agg.values())
    print("\n结果 -> %s（%d 条，跳过 %d）" % (testresults.MERGED, cases, skips))
    # 机器可读的一份：CI、IDE、以及任何要统计「谁没跑」的脚本读 XML，而不是读我们打的那段字。
    # 记不上就只是个警告，它与 merged.json 同源，判定不看它。
    try:
        ledger_rows = behaviors.measure(behaviors.load(), behaviors.read_cases(), level)
        xml = testresults.write_junit(testresults.read_merged(), ledger=ledger_rows, level=level)
        print("   JUnit XML -> %s" % xml)
    except (OSError, ValueError) as e:              # noqa: BLE001
        print("   [WARN] JUnit XML 没写出来：%s" % e)
    # 历史留档（flaky 与「从未失败」只能跨轮看）。配不上或写不进去都只是警告：
    # 归档是旁证，不参与判定。
    try:
        import history
        run_id = history.record()
        if run_id:
            print("   历史 -> %s（%s）" % (run_id, history.archive_dir()))
    except Exception as e:                          # noqa: BLE001
        print("   [WARN] 历史没记上：%s" % e)
    if payload.get("problems"):
        print("   结果校验发现 %d 个问题：" % len(payload["problems"]))
        for problem in payload["problems"][:12]:
            print("     - %s" % problem)
except Exception as e:                           # noqa: BLE001
    report_error = str(e)
    fail += 1
    print("\n[FAIL] 结果合并失败：%s" % report_error)
    import traceback
    traceback.print_exc()

print("\n步骤：")
for s in steps:
    print("   %-4s %s%s" % (s["state"].upper(), s["name"],
                            "  —— " + s["why"] if s.get("why") else ""))

print_layers()
verdict()
ledger()

skipped = [s for s in steps if s["state"] == "skip"]
# SKIP 在任何档位都不算通过。pre-release 尤其：设备没插却打印「门禁通过」，等于把「这轮没有
# 人证明过那个功能」写成了绿色结论。确实只能跳过时加 --allow-skip，并在提交说明里写原因。
if skipped and not allow_skip:
    print("\n门禁未通过：%s 里有 %d 步是 SKIP，SKIP 不算通过。" % (level, len(skipped)))
    print("缺设备就说明缺什么，这一步本来要证明的东西没有人证明；确实只能跳过时加 --allow-skip，"
          "并在提交说明里写清原因。")
    fail += 1

if fail:
    print("\n门禁未通过：%d 项失败" % fail)
    sys.exit(1)
print("\n门禁通过")
