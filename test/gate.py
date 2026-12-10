#!/usr/bin/env python3
# 发版门禁。一个入口，三档强度：
#
#   --level pre-commit   ~40-60s  静态检查 + 单元（JVM）+ 契约 + 环回              （提交前跑）
#   --level pre-push     ~7min   再加整包构建（dex/aapt/签名）+ iPad 纯 C + 手机侧行为（AVD）+ iPad 界面 XCUITest（要 Mac）  （推之前跑）
#                              只用一台可 root 的 AVD 与 macOS，不碰插着的真机；没有 macOS 就略过 iPad 那两段并写明
#   --level pre-release  ~25min  再加产物校验、模拟器、真机场景、归档  （打 tag 前跑）
#
# pre-release 不是 git 的钩子名，是本项目给「发版前」这一档起的名字。
#
# 所有 runner 写同一份 `test-results/v1` JSON Lines；gate 只做三件事：跑、合并、判定。
# 判定就是控制台「按层」那一段加退出码；同一份结果另写成 `junit.xml` 给 CI 读。
#
# 依赖在不在，开跑之前一次查完：缺就 exit 2，一条用例都不跑。门禁里没有 SKIP 这个中间态 ——
# 环境不在场不是测试结果，没跑过的东西也不会出现在 merged.json 里。这一档确实不要某一段时，
# 用 --skip-build / --skip-device / --skip-ipad-ui / --skip-emulator / --skip-archive 明说，
# 那几段根本不进清单。
#
# 唯一的例外是没有 macOS 的机器。pre-push 只用 lab 那台 AVD（adb 走 LAN，不是本机的 emulator），
# 不接真机，iPad 那两段（dslogic.h 的
# 纯 C 与 XCUITest）都要一台 Mac 才跑得动；缺 Mac 时它们被点名略过并记在这里，其余照跑 ——
# 一台只有 AVD 的机器仍该交得出手机侧的结论，不该因为够不到 Mac 就一条都不跑。要强制这一段，
# 把 mac.host 配上，或直接跑 --level pre-release。

import json
import os
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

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
# --skip-ipad-ui takes the section out of this level's dependency list.
skip_ipad_ui = "--skip-ipad-ui" in args
# `dist/v<version>/` holds the artefact people download. Re-running the device layers must not
# quietly replace it with a build nobody tested; cutting a release stays a separate, deliberate act.
skip_archive = "--skip-archive" in args
# 每一档要什么，写在 require_env() 里。缺一样就拒绝运行，不记 SKIP、不写结果：一台没有 Mac 的
# 机器不该让「iPad 那层没人测」以绿色收场，也不该让它以一条 SKIP 记录收场 —— 那只是同一件事
# 换了个名字，还得有人在报告里分辨它。

steps = []
fail = 0
PREFLIGHT_BLOCKERS = []      # filled by require_env(), reused when the real-device section starts
t_start = time.time()

# A suite that goes quiet this long has lost its device, not its arithmetic. The numbers are a
# ceiling on waiting, not a budget: the slowest real run is 198 s (thirteen BDD scenarios on an AVD).
SUITE_TIMEOUT = 180
BDD_TIMEOUT = 600

# How many `unit` cases the Mac contributes: `test_ipad_small.py` compiles `ios/DsiPad/dslogic.h`
# with clang and runs the decisions on the Mac. Without a Mac they are not there to count, so the
# floor for this level drops by the same number instead of going red for a machine we do not have.
IPAD_LOGIC_CASES = 10
mac_ready = None            # None until the level that needs a Mac asks; True/False after

# A case that disappears has to be a deliberate act. The gate compares each layer's count with the
# floor below, so deleting one turns the run red until the floor is edited in the same commit.
# Adding cases needs no edit here.
MIN_CASES = {
    "unit": 334,             # JVM; pre-push adds the ten iPad-logic cases compiled on the Mac
    "contract": 30,
    "loopback": 25,
    "bdd-module": 32,
    "bdd-single": 13,
    "bdd-cross": 14,
    "build": 3,
    "ui": 35,
    "ui-ipad": 2,
    "device-emulator": 6,
    "device-real": 6,
}

# Which layers each level owes. A layer with no records at all is as red as one that shrank:
# a suite can be dropped by a mistake in the step list, and nothing else would notice.
EXPECT_LAYERS = {
    "pre-commit": ("unit", "contract", "loopback", "bdd-module"),
    "pre-push": ("unit", "contract", "loopback", "bdd-module", "bdd-single", "ui-ipad"),
    "pre-release": ("unit", "contract", "loopback", "bdd-module", "bdd-single", "bdd-cross",
                    "build", "ui", "ui-ipad", "device-emulator", "device-real"),
}


def expected_layers(level):
    """Layers this run owes, minus the ones the command line took out with `--skip-*`."""
    want = list(EXPECT_LAYERS.get(level, ()))
    if skip_build:
        want = [l for l in want if l != "build"]
    if skip_device:
        want = [l for l in want if not l.startswith("device-")]
    if skip_emulator:
        want = [l for l in want if l != "device-emulator"]
    if skip_ipad_ui:
        want = [l for l in want if l != "ui-ipad"]
    return want


def take_lock():
    """One gate at a time, or two runs judge each other's half-written results.

    They share `out/test-results`; the second run wipes the directory the first one is still
    filling, and the merged report then mixes rows from two runs — a green line can belong to a
    level that was never run. The OS drops this lock when the process dies, so a killed gate does
    not leave a stale file to clean up by hand. The pid goes in a second file: Windows refuses to
    read the byte range another process holds, and "pid ?" is no use to whoever reads the message.
    """
    OUT.mkdir(parents=True, exist_ok=True)
    handle = open(OUT / "gate.lock", "a+")
    try:
        if os.name == "nt":
            import msvcrt
            msvcrt.locking(handle.fileno(), msvcrt.LK_NBLCK, 1)
        else:
            import fcntl
            fcntl.flock(handle.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
    except OSError:
        handle.close()
        return None
    (OUT / "gate.pid").write_text("%d %s %s\n" % (os.getpid(), level, time.strftime("%H:%M:%S")),
                                  encoding="utf-8")
    return handle


LOCK = take_lock()
if LOCK is None:
    try:
        holder = (OUT / "gate.pid").read_text(encoding="utf-8").strip()
    except OSError:
        holder = ""
    print("另一个门禁正在跑（%s），这一轮不启动：两轮共用 out/test-results，"
          "同时跑会互相清空结果。等它结束，或先停掉它。" % (holder or "pid 未知"))
    sys.exit(3)


def head(t):
    print("\n== %s ==" % t)


class Absent(RuntimeError):
    """A step found its environment missing after require_env() promised it was there.

    That is a gap in the check at the top of this file, not a result of the code: it counts as a
    failure, so the next run adds the missing probe instead of quietly recording a SKIP again.
    """


def run(name, fn):
    """Run one step; an exception records a failure with its reason and the gate moves on."""
    global fail
    t0 = time.time()
    try:
        fn()
        ms = int((time.time() - t0) * 1000)
        print("   [ ok ] %s  (%d ms)" % (name, ms))
        steps.append({"name": name, "ms": ms, "state": "ok"})
    except Exception as e:                       # noqa: BLE001 —— 门禁要接住一切
        ms = int((time.time() - t0) * 1000)
        why = str(e) or e.__class__.__name__
        print("   [FAIL] %s  (%d ms)" % (name, ms))
        for line in why.splitlines():
            print("          " + line)
        if isinstance(e, Absent):
            print("          （这一项本该在开跑前被 require_env 拒掉：补它的探测，不要退回 SKIP）")
        fail += 1
        steps.append({"name": name, "ms": ms, "state": "fail", "why": why})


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
    """Turn a missing test dependency into a refusal to start, not a red full of noise.

    Without this check `python -m pytest` dies with "No module named pytest" and the step reports a
    bare exit code 1 — the reader cannot tell a broken contract from an unprovisioned machine.
    require_env() asks this before the first case, so it normally answers yes.
    """
    import importlib.util
    missing = [m for m in ("pytest", "pytest_bdd")
               if importlib.util.find_spec(m) is None]
    if missing:
        raise Absent("this Python (%s) lacks %s — run: %s" % (PY, ", ".join(missing), VENV_FIX))


VENV_FIX = "uv venv .venv && uv pip install -r test/requirements.txt"


def probe(kind):
    """(what is missing, how to fix it) for one dependency, or None when it is there."""
    if kind == "python":
        import importlib.util
        missing = [m for m in ("pytest", "pytest_bdd")
                   if importlib.util.find_spec(m) is None]
        if missing:
            return ("这个 Python 缺 %s（%s）" % (", ".join(missing), PY), VENV_FIX)
        return None
    if kind in ("gradle", "sdk"):
        import device_ui
        if kind == "gradle":
            if not device_ui.gradle() or not device_ui.java_home():
                return ("没有 Gradle 或 JDK 17+", "在 AGENTS.local.md 写 sdk 与 java_home_gradle")
        elif not device_ui.sdk_dir():
            return ("没有 Android SDK", "在 AGENTS.local.md 写 sdk")
        return None
    if kind == "clang":
        import test_fakeipad
        if not test_fakeipad._clang():
            return ("没有 clang：环回套件要把 ios/test/fakeipad.c 编成本机程序",
                    "装 LLVM（scoop install llvm），或改 test/test_fakeipad.py 的 CLANG_CANDIDATES")
        return None
    if kind == "avd":
        dev = handset_for(avd_only=True)
        if not dev:
            return ("adb 里没有在线的 AVD（gate 不接真机）",
                    "起 lab 那台：python test\\emutray.py start <name> --wait"
                    "（名字与地址见 AGENTS.local.md）")
        import device_ui
        if not device_ui.is_avd(device_ui.sdk_dir(), dev):
            return ("手机侧行为要一台可 root 的 AVD，现在只有 %s" % dev,
                    "起 lab 那台（python test\\emutray.py start <name> --wait）；"
                    "本机的 emulator 不要用，它和 lab 抢同一份 userdata")
        return None
    if kind in ("mac", "xcode"):
        import machost
        try:
            machost.require()
            if kind == "xcode":
                rc, out = machost.ssh("xcodebuild -version | head -1", timeout=60)
                if rc != 0 or "Xcode" not in out:
                    return ("Mac 上没有 Xcode：%s" % machost.clean(out).strip()[-120:],
                            "在 Mac 装 Xcode，AGENTS.local.md 的 mac.simulator 指定一台模拟器")
        except machost.Absent as e:
            return ("Mac 不应答（%s）" % str(e)[:120],
                    "把到 Mac 的 ssh 隧道开起来（AGENTS.local.md 的 mac.host / mac.port）")
        return None
    if kind == "real":
        import preflight
        global PREFLIGHT_BLOCKERS
        PREFLIGHT_BLOCKERS = preflight.report()
        if PREFLIGHT_BLOCKERS:
            return ("真机前置未就绪：%s" % "；".join(PREFLIGHT_BLOCKERS[:3]),
                    "按上面清单做完（python test\\preflight.py 可单独重查）")
        return None
    if kind == "emulator":
        import emutray
        if not emutray.base_url():
            return ("AGENTS.local.md 里没有 emulator.url（实验室那台机器）",
                    "写上实验室地址，或用 --skip-emulator 明说这一轮不跑模拟器")
        return None
    raise AssertionError("unknown dependency %r" % kind)


def ask_mac():
    """Is there a Mac this run can compile and drive the iPad build on?

    Two ways in: this machine is the Mac (Darwin, no `mac.host`), or `mac.host` answers over ssh.
    Absent is not a failure at pre-push — the two iPad sections are named as skipped and the rest of
    the level runs, because a machine with only an AVD still owes an answer about the phone. A Mac
    that answers without Xcode stays an exit 2 in require_env(): that is a broken setup, not a
    machine that is not there.
    """
    global mac_ready, skip_ipad_ui
    if mac_ready is not None:
        return mac_ready
    import machost
    try:
        machost.require()
        mac_ready = True
    except machost.Absent as e:
        mac_ready = False
        skip_ipad_ui = True
        print("   iPad 段略过：这台机器够不到 macOS（%s）" % str(e)[:140])
        print("     iPad 纯逻辑与 XCUITest 都要一台 Mac；要跑就把 AGENTS.local.md 的 mac.host 配上。")
    return mac_ready


def require_env():
    """Ask every dependency this level needs, once, before the first case runs.

    Missing means refuse (exit 2): the run never starts, so nothing is recorded as skipped and no
    green line can describe a layer that was never exercised. `--skip-*` removes a section from
    the list instead of pretending it passed. The one exception is a machine with no Mac: see
    `ask_mac()`.
    """
    need = ["python"]
    if not skip_build:
        need += ["gradle", "sdk", "clang"]
    # The AVD section and the iPad UI section both sit inside `not skip_build`, so --skip-build
    # takes their dependencies out of the list too: asking for a Mac the run will never use is
    # the same mistake as recording a skip.
    if not skip_build and level != "pre-commit" and not skip_device:
        need += ["avd"]
    # No Mac is not a missing dependency: ask once, up front, and take the two iPad sections out of
    # this run if the answer is no. This happens even under --skip-build, because the layers this
    # level owes are decided here and not by a later step.
    if level != "pre-commit" and not skip_ipad_ui:
        ask_mac()
    if not skip_build and level != "pre-commit" and not skip_ipad_ui and mac_ready:
        need += ["xcode"]
    if level == "pre-release" and not skip_device:
        need += ["real"]
    if level == "pre-release" and not skip_emulator:
        need += ["emulator"]
    missing = [m for m in (probe(k) for k in dict.fromkeys(need)) if m]
    if missing:
        print("\n拒绝运行：%s 缺 %d 项依赖，一条用例都不跑。" % (level, len(missing)))
        for what, fix in missing:
            print("   - %s" % what)
            print("     补：%s" % fix)
        print("\n环境不在场不是测试结果，所以这里不记 SKIP、也不写结果文件。"
              "这一档确实不要某一段时用 --skip-build / --skip-device / --skip-ipad-ui / "
              "--skip-emulator。")
        sys.exit(2)
    print("   依赖：%d 项都在场（%s）" % (len(set(need)), " / ".join(dict.fromkeys(need))))


def suite(*target, env=None, timeout=SUITE_TIMEOUT):
    """一个 pytest 套件，结果由 conftest 写成 `pytest-<run>.jsonl`。

    `--rootdir` 必须显式指到 test/：这个仓库根上有 .git，pytest 会把 rootdir 定到仓库根，
    用例 nodeid 就变成 test\\test_xxx.py，结果里的层和文件归属会多出一层。

    `env` 加在进程环境上，用来把 `ANDROID_SERIAL` 钉到这一档该跑的那台机器：同一个 `-m` 选择器
    在不同档位指向不同的设备（映射跑 AVD，扫描跑真机），而子进程只认环境变量。

    A pytest run exits 0 even when every case inside skipped, so the gate has to read the counts
    itself. A skip fails the step at every level (`-rs` prints the reason each one gave): a case
    that skipped verified nothing, and this file no longer has a "let it through" flag.
    """
    need_pytest()
    run_env = dict(os.environ)
    run_env.update(env or {})
    try:
        r = subprocess.run([PY, "-X", "utf8", "-m", "pytest", "-q", "--no-header", "-rs",
                            "--rootdir", str(ROOT / "test")] + list(target),
                           cwd=str(ROOT / "test"), capture_output=True, text=True,
                           encoding="utf-8", errors="replace", env=run_env, timeout=timeout)
    except subprocess.TimeoutExpired:
        raise RuntimeError("%s：%d 秒没有返回，已杀掉。设备掉线、子进程卡住或屏幕没醒，"
                           "不是用例在算。" % (" ".join(target), timeout))
    out = (r.stdout or "") + (r.stderr or "")
    tail = out.strip().splitlines()[-40:]
    if r.returncode != 0:
        print("\n".join("          " + l for l in tail))
        raise RuntimeError("\n".join(tail[-12:]) or "pytest failed")
    skipped = sum(int(m.group(1)) for m in re.finditer(r"(\d+) skipped", out))
    print("          " + "  ".join(l for l in out.strip().splitlines() if " passed" in l
                                   or " skipped" in l or " failed" in l)[:200])
    if skipped:
        why = [l for l in out.splitlines() if l.startswith("SKIPPED")]
        print("\n".join("          " + l for l in why[:12]))
        raise RuntimeError("%s：%d 条用例被跳过。用例跳过了等于没跑："
                           "要么让 require_env() 拒掉这一轮，要么让它真跑" % (level, skipped))


def handset_for(real=False, avd_only=False):
    """Serial of the machine the phone-side cases should drive, or "" when adb has none.

    Order: `ANDROID_SERIAL`, then the handset. A local AVD is never picked up on its own: it shares
    one userdata with the lab's Android10, and its image has a different status bar, so a green there
    says nothing about either the lab or the phone. The AVD gate names its device through
    `emulator.url` and pins `ANDROID_SERIAL` to it, which is the only way an AVD gets here.

    `real=True` drops every emulator. The scan and the cross-machine scenarios fire UDP on the
    phone's own interface; an emulator sits behind a NAT that carries unicast to the LAN but drops
    the broadcast a freshly started end depends on, so a red there blames the code for the network.

    `avd_only=True` is the reverse: the local gate never touches a plugged phone, so a phone is not
    a substitute for the AVD this level asked for.
    """
    try:
        import device_ui
        sdk = device_ui.sdk_dir()
        if not sdk:
            return ""
        devs = device_ui.devices(sdk)
        want = (os.environ.get("ANDROID_SERIAL") or "").strip()
        if want in devs and not (real and device_ui.is_avd(sdk, want)):
            return want
        if avd_only:
            for d in devs:
                if device_ui.is_avd(sdk, d):
                    return d
            return ""
        for d in devs:
            if not device_ui.is_avd(sdk, d):
                return d
    except (OSError, subprocess.SubprocessError, ImportError):
        return ""
    return ""


def emulator_suite():
    """跑模拟器套件，但它退出码 0 不算数：实验室一台 AVD 都没交出来时，六条里五条被跳过，
    pytest 照样返回 0。那种情况是失败——绿灯必须代表真跑过。"""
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
    because the same suite runs against several AVDs; a report that only names the device cannot
    be compared across runs.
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




# 必须插着手机或点亮 iPad 才跑得动的层。用来把「这台机器上就能跑」和「设备在场才跑」两个分母分开。
# ui-ipad rides on a simulator, but it is still a screen: it needs the Mac and Xcode, and nothing
# about it runs on the machine that types the commit.
NEEDS_DEVICE = ("bdd-single", "bdd-cross", "device-emulator", "device-real", "ui", "ui-ipad")


def layer_rows():
    """按 `layer` 归堆，给控制台和页面用同一份数字。"""
    agg = {}
    for row in testresults.read_merged():
        name = row.get("layer") or "unknown"
        r = agg.setdefault(name, {"n": 0, "ok": 0, "bad": 0, "s": 0.0})
        r["n"] += 1
        r["s"] += max(0.0, (row.get("duration_ms") or 0) / 1000.0)
        if row.get("status") == "passed":
            r["ok"] += 1
        else:
            # 一条用例只有过了才算过。跳过的行不该存在（写结果的地方会把它翻成失败），
            # 真出现了也走这里，跟着失败一起数。
            r["bad"] += 1
    return agg


def print_layers():
    """控制台上的按层小表：条数、失败、耗时，全部现算。"""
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
    total = {"n": 0, "ok": 0, "bad": 0, "s": 0.0}
    print("\n== 按层 ==")
    for k in keys:
        r = agg[k]
        print("   %s | %d 条 | 通过 %d | 失败 %d | %.1fs" % (
            names.get(k, k), r["n"], r["ok"], r["bad"], r["s"]))
        for key in total:
            total[key] += r[key]
    print("   合计 | %d 条 | 通过 %d | 失败 %d | %.1fs" % (
        total["n"], total["ok"], total["bad"], total["s"]))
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
        if level == "pre-commit" or mac_ready is False:
            absent.insert(0, "iPad 界面")
        print("   本阶段未执行：%s —— 更高档位才跑，所以「0 失败」只代表上面这几层"
              % " · ".join(absent))
        if mac_ready is False:
            print("   缺 Mac：iPad 纯逻辑（%d 条）与 XCUITest 这一轮没有跑，也不算通过。"
                  % IPAD_LOGIC_CASES)
            print("       unit 下限是 JVM 那批的，不减：缺的这十条本来就不在下限里。")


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
        "run": RUN_ID,
        "commit": commit or "(uncommitted)",
        "time": time.strftime("%Y-%m-%d %H:%M:%S"),
        "os": sys.platform,
        "python": sys.version.split()[0],
        "emulator": emulator_label(),
        "device": device_label(),
        "android": android_label(),
        "scope": {"groups": len(agg), "cases": sum(r["n"] for r in agg.values())},
    }
    RESULTS.mkdir(parents=True, exist_ok=True)
    (RESULTS / "run.json").write_text(json.dumps(body, ensure_ascii=False, indent=2),
                                     encoding="utf-8")


print("门禁 -- %s   (%s)" % (level, ROOT))

# Stamp the run before any case starts: conftest names its file after this, so a pytest started by
# hand writes pytest-manual.jsonl instead of appending into this run's rows.
RUN_ID = time.strftime("%Y%m%dT%H%M%S")
os.environ["DSIPAD_RUN"] = RUN_ID
print("run %s" % RUN_ID)

# 依赖先查，缺就拒绝：这一步之后每个 run() 都假定环境在场，任何 Absent 都是检查漏了，算红。
require_env()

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

# 2) 编译 + 单元 + 自动化测试（JUnit 5，Gradle 的 JVM 测试任务）
if not skip_build:
    head("编译 + 用例")
    # No `--rerun-tasks`: an UP-TO-DATE test task writes nothing, so the test task itself is marked
    # never up to date in android/app/build.gradle and the compile steps keep their caches.
    #
    # One Gradle invocation per gate, not three. Each call costs ~7 s of configuration before any
    # work starts, and the three tasks share the same compile of `:app`, so asking for them together
    # pays that once. Measured here: 22.9 + 21.5 + 19.0 s apart, ~25 s in one call.
    tasks = [":app:testDebugUnitTest"]
    if level != "pre-commit":
        tasks += [":app:assembleDebug", ":app:assembleDebugAndroidTest"]

    def _unit_cases():
        gradle(*tasks)
        p = RESULTS / "junit5.jsonl"
        # A test task that does not run writes nothing, and merge() would then fold in the Python
        # rows only: a green gate over a suite that never executed. Refuse that here.
        if not p.exists() or p.stat().st_size == 0:
            raise RuntimeError("JUnit 5 wrote no rows (%s): the test task did not run, or the "
                               "listener did not load" % p.name)
        if level != "pre-commit":
            copy_apk()

    if level == "pre-commit":
        run("单元 · 纯计算（small）：Gradle 编译 + JUnit 5", _unit_cases)
    else:
        # androidTest 源集只有到 pre-release 的 connectedDebugAndroidTest 才会被编译。控件 id 改名、
        # 重构删掉测试依赖的类，于是都要等插上手机才发现；让它跟着同一趟进编译器。
        run("编译 · 单测 · 打包（一次调用）：JUnit 5 / APK / androidTest 进编译器", _unit_cases)
    # The iPad's pure logic is compiled and run on the Mac, so it belongs to the level that already
    # needs a Mac (pre-push). pre-commit promises "everything here runs on this machine".
    if level != "pre-commit" and ask_mac():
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

# 3) 手机侧行为与 iPad 界面（APK 已在上面那趟 Gradle 里打好）
apk = OUT / "DSiPad.apk"
if level != "pre-commit" and not skip_build:
    # 3b) 手机侧行为：判据是 App 自己写下的值，不是像素，所以一台 AVD 就能给定论。
    # 放在 pre-push 而不是 pre-release，因为在这条线以前，「交给别人」这一档只编到 APK，
    # 而两个真实的缺陷都落在手机侧：映射表按位号存、连招只量了 P4 —— 两个都在没有任何设备
    # 参与时全绿。
    head("手机侧行为（AVD）")
    dev = handset_for(avd_only=True)        # require_env() 已经确认这台 AVD 在场，真机不算
    run("映射与连招（small）：四个槽位各一张表，六条内置招各占一格",
        lambda s=dev: suite("-m", "avd and not bench", "bdd", timeout=BDD_TIMEOUT,
                            env={"ANDROID_SERIAL": s}))

    # 热插拔要四个真 `/dev/uinput` 设备，只有 bench 造得出来，所以只有 AVD 能给这个结论 ——
    # require_env() 的 avd 一项就是「一台可 root 的 AVD」，这里不再另判一次。
    run("实体手柄的热插拔（small）：插上出卡、拔掉收卡、另一只不动",
        lambda s=dev: suite("-m", "bench", "bdd", timeout=BDD_TIMEOUT,
                            env={"ANDROID_SERIAL": s}))

    head("iPad 界面")
    # XCUITest is the only suite that taps a control on the iPad build: the self-tap hook answers a
    # verdict, it does not press anything. The project is compiled and driven on the Mac; exit 2
    # here means the Mac answered require_env() but the simulator or Xcode build did not, which is a
    # red, not a reason to look away.
    def ipad_ui():
        r = subprocess.run([PY, "-X", "utf8", str(ROOT / "test" / "ipad_ui.py")],
                           capture_output=True, text=True, encoding="utf-8", errors="replace")
        out = (r.stdout or "") + (r.stderr or "")
        for line in out.strip().splitlines()[-8:]:
            print("          " + line)
        if r.returncode == 2:
            why = [l for l in out.splitlines() if l.strip()][-1:]
            raise Absent(why[0] if why else "iPad UI environment absent")
        if r.returncode != 0:
            raise RuntimeError("not every iPad UI case passed")

    if "--skip-ipad-ui" in args:
        print("   UI · iPad 屏幕：这一轮不跑（--skip-ipad-ui）")
    elif ask_mac():
        run("UI · iPad 屏幕（medium）：齿轮开设置页 / 主题页列出全部主题", ipad_ui)
    else:
        print("   UI · iPad 屏幕：这一轮不跑（没有 macOS）")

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

    if not skip_archive:
        run("归档到 dist/", archive)

    head("模拟器")
    # The lab borrows a device instead of demanding one: the API boots an AVD, adb reaches it over
    # the LAN. No `emulator.url` means this machine has no laboratory, which is a stated omission
    # (`--skip-emulator`), not a result: it is printed, not recorded as a case.
    import emutray

    if not skip_emulator and emutray.base_url():
        run("模拟器：服务 / 开机 / 语言 / 版本 / 冷启动 / 首页文案",
            emulator_suite)
    else:
        print("   模拟器：这一轮不跑（%s）"
              % ("--skip-emulator" if skip_emulator else "AGENTS.local.md 里没有 emulator.url"))

    head("真机前置")
    # 两轮 pre-release 都红在了不是代码的地方：手机屏幕睡了、App 停在英文档位、iPad 锁着屏。
    # require_env() 已经在开跑前查过一遍并打印了清单，这里不再重查，只留缓存的那份结论。
    blockers = PREFLIGHT_BLOCKERS

    head("真机测试")
    if skip_device:
        print("   真机测试：这一轮不跑（--skip-device）")
    else:
        run("设备 · 真机检查（large）：iPad 守护 / iPad 应答 / 手机 PING / 手机版本",
            lambda: suite("test_device.py"))
        # Behaviour scenarios: one Gherkin feature per user-visible interaction. Split by size so a
        # red line already says where to look: small broke on the iPad alone, medium spans both ends.
        run("BDD · 单机（small）：iPad 换肤 / 设置页齿轮 / 语言档位 / 包内插画",
            lambda: suite("-m", "small", "bdd", timeout=BDD_TIMEOUT))
        # 跨端三组标了 `real`：扫描是 254 个 UDP 广播，emulator 的 NAT 发不出去，所以这一档
        # 必须把 `ANDROID_SERIAL` 钉在一台真机上。require_env() 的 real 一项已经保证真机与 iPad
        # 都在场，这里直接把串口钉上去。
        real_dev = handset_for(real=True)
        run("BDD · 跨端（medium）：手机跟随 / 后台追平 / 两端的冷启动被 HELLO 重新认领",
            lambda s=real_dev: suite("-m", "medium and real", "bdd", timeout=BDD_TIMEOUT,
                                     env={"ANDROID_SERIAL": s}))
        # The UI suite needs an attached phone. Exit code 2 means the environment changed after the
        # check at the top (screen off, locked, install blocked by the ROM): a red, and the reason
        # belongs in the probe rather than in a skip.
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
short_layers = []
try:
    environment()
    payload = testresults.merge(strict=True, level=level)
    agg = layer_rows()
    cases = sum(r["n"] for r in agg.values())
    print("\n结果 -> %s（%d 条）" % (testresults.MERGED, cases))
    # 用例少了一条也要红：否则删掉一条场景，剩下的全绿，报告只是安静地变短。
    seen = {}
    for rec in payload.get("records", []):
        seen[rec["layer"]] = seen.get(rec["layer"], 0) + 1
    for layer, floor in MIN_CASES.items():
        if layer in seen and seen[layer] < floor:
            short_layers.append("%s：%d 条，下限 %d" % (layer, seen[layer], floor))
    for layer in expected_layers(level):
        if layer not in seen:
            short_layers.append("%s：一条记录都没有" % layer)
    # 机器可读的一份：CI、IDE、以及任何要统计「谁没跑」的脚本读 XML，而不是读我们打的那段字。
    # 记不上就只是个警告，它与 merged.json 同源，判定不看它。
    try:
        xml = testresults.write_junit(testresults.read_merged(), level=level)
        print("   JUnit XML -> %s" % xml)
    except (OSError, ValueError) as e:              # noqa: BLE001
        print("   [WARN] JUnit XML 没写出来：%s" % e)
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

if short_layers:
    fail += 1
    print("\n[FAIL] 本轮用例比登记的少（删用例要在同一次提交里改 MIN_CASES）：")
    for s in short_layers:
        print("   - " + s)

if fail:
    print("\n门禁未通过：%d 项失败" % fail)
    sys.exit(1)
print("\n门禁通过")
