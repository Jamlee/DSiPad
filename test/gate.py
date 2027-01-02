#!/usr/bin/env python3
# 发版门禁。一个入口，四档：
#
#   --level pre-commit   ~40-60s  静态检查 + 单元（JVM）+ 契约 + 环回              （提交前跑）
#   --level pre-push     ~7min   再加整包构建（dex/aapt/签名）+ iPad 纯 C + 手机侧行为（AVD）+ iPad 界面 XCUITest（要 Mac）  （推之前跑）
#                              needs one lab AVD and one Mac; missing either is exit 2, nothing is skipped
#   --level pre-release  ~7min   the whole pre-push set again, plus 产物校验与归档  （打 tag 前跑）
#   --level device       ~25min  只跑真机：手机界面 / 跨端 BDD / 真机 E2E / 单机真机场景（设备空出来时单独跑）
#
# pre-release 不是 git 的钩子名，是本项目给「发版前」这一档起的名字。
# 真机是单独一档：那台手机和 iPad 是别人要用的一台机器，出包与上机是两个决定，不在同一刻做。
#
# 所有 runner 写同一份 `test-results/v1` JSON Lines；gate 只做三件事：跑、合并、判定。
# 判定就是控制台「按层」那一段加退出码；同一份结果另写成 `junit.xml` 给 CI 读。
#
# 依赖在不在，开跑之前一次查完：缺就 exit 2，一条用例都不跑。门禁里没有 SKIP 这个中间态 ——
# 环境不在场不是测试结果，没跑过的东西也不会出现在 merged.json 里。这一档确实不要某一段时，
# 用 --skip-build / --skip-ipad-ui / --skip-archive 明说，那几段根本不进清单。
#
# There is no exemption for a machine without a Mac. The two iPad sections (dslogic.h in pure C and
# the XCUITest) need one to run at all, so a level that cannot reach one refuses: going green over
# half of itself is the failure this file exists to prevent. --skip-ipad-ui drops both, and takes the
# Mac out of the dependency list with them.

import atexit
import json
import os
import re
import shutil
import subprocess
import sys
import time
from contextlib import ExitStack
from pathlib import Path

import leases
import localenv
import testresults

# `.env` is seeded into the environment here, once, before any probe reads it: `probe("signing")`
# looks at the environment directly, and a run that skips the build never passes a probe that would
# have loaded the file on its way (`probe("gradle")` does, `probe("python")` does not).
localenv.load()

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "out"
RESULTS = OUT / "test-results"
PY = sys.executable

# 老名字留一年：fast/push/release 照旧能用，内部统一成新档位名。
LEVELS = {"fast": "pre-commit", "push": "pre-push", "release": "pre-release",
          "device": "device", "real": "device",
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
# The real devices are their own level (`--level device`). That level compiles nothing, drives no AVD
# and no simulator, so the build section is out of it by construction rather than by a flag.
device_only = level == "device"
skip_build = "--skip-build" in args or device_only
# The iPad UI layer builds the Xcode project and drives it on a simulator, so it lives on the Mac.
# --skip-ipad-ui takes the section out of this level's dependency list.
skip_ipad_ui = "--skip-ipad-ui" in args
# `dist/v<version>/` holds the artefact people download. Re-running the device layers must not
# quietly replace it with a build nobody tested; cutting a release stays a separate, deliberate act.
skip_archive = "--skip-archive" in args
# 每一档要什么，写在 require_env() 里。缺一样就拒绝运行，不记 SKIP、不写结果：一台没有 Mac 的
# 机器不该让「iPad 那层没人测」以绿色收场，也不该让它以一条 SKIP 记录收场 —— 那只是同一件事
# 换了个名字，还得有人在报告里分辨它。缺 Mac 时就照这条规矩拒绝，不再区分「哪一段可以不跑」。

steps = []
fail = 0
PREFLIGHT_BLOCKERS = []      # filled by require_env(), reused when the real-device section starts
t_start = time.time()

# A suite that goes quiet this long has lost its device, not its arithmetic. The numbers are a
# ceiling on waiting, not a budget: the slowest real run is 198 s (thirteen BDD scenarios on an AVD).
SUITE_TIMEOUT = 180
BDD_TIMEOUT = 600
# Per case, handed to pytest-timeout. A case that hangs (a modal nobody dismissed, a socket that
# never answers) fails under its own name with its stack, instead of killing the suite at the
# level timeout and leaving the reader to guess which of forty scenarios it was.
CASE_TIMEOUT = 90

# A case that disappears has to be a deliberate act. The floors live in `test/floors.json`, one
# count per level and layer, written by a run of that level with `--update-floors` and compared on
# every later run: a layer that shrinks below its recorded count is red until the file is updated in
# the same commit. Handwritten constants used to sit here and drifted -- `unit` was pinned at 334
# while 484 cases were running, so 150 of them could have been deleted without a red line.
FLOORS_FILE = ROOT / "test" / "floors.json"
UPDATE_FLOORS = "--update-floors" in args


def load_floors():
    """Recorded counts per level, or {} before the first `--update-floors`."""
    try:
        body = json.loads(FLOORS_FILE.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {}
    return body if isinstance(body, dict) else {}


def save_floors(floors):
    FLOORS_FILE.write_text(json.dumps(floors, ensure_ascii=False, indent=2, sort_keys=True) + "\n",
                           encoding="utf-8")


# `--level device` is the phone-and-iPad run on its own. It is not part of pre-release: the real devices
# are one machine someone unplugs when they need it, so the run that ships an artefact and the run that
# puts a pad in a game are two decisions, taken at two different times.
# `release-smoke` is not one of them: it installs the artefact and reads the screen, and an AVD answers
# both questions, so it rides along with the level that already has an AVD in front of it.
DEVICE_LAYERS = ("bdd-single", "bdd-cross", "ui", "device-real")

# Which layers each level owes. A layer with no records at all is as red as one that shrank:
# a suite can be dropped by a mistake in the step list, and nothing else would notice.
EXPECT_LAYERS = {
    "pre-commit": ("unit", "contract", "loopback", "bdd-module"),
    "pre-push": ("unit", "contract", "loopback", "bdd-module", "bdd-single", "ui-ipad"),
    "pre-release": ("unit", "contract", "loopback", "bdd-module", "bdd-single", "build", "ui-ipad",
                    "release-smoke"),
    "device": DEVICE_LAYERS,
}


def expected_layers(level):
    """Layers this run owes, minus the ones the command line took out with `--skip-*`."""
    want = list(EXPECT_LAYERS.get(level, ()))
    if skip_build:
        want = [l for l in want if l != "build"]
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

# Resource leases from the shared OS-temp lock directory. A gate-level lock only serializes runs
# in this checkout; these stop another worktree or agent from driving the same phone, iPad, AVD or
# Mac at the same time. Sections take only the resource they touch and release it when done.
LEASE_STACK = ExitStack()
atexit.register(LEASE_STACK.close)


def lease(resources, purpose):
    try:
        LEASE_STACK.enter_context(leases.hold(resources, purpose))
    except leases.Busy as e:
        print("\n%s" % e)
        print("资源被占用（%s），这一轮不启动。" % ", ".join(resources))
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


def no_daemon():
    """The Gradle daemon flag, or nothing. One definition, in `device_ui`, because the build there
    and the build here are the same build."""
    import device_ui
    return device_ui.no_daemon()


def gradle(*tasks):
    """Run Gradle tasks with the JDK that Gradle actually needs (17+), not whatever JAVA_HOME says."""
    import device_ui
    g, jh = device_ui.gradle(), device_ui.java_home()
    if not g or not jh:
        raise RuntimeError("need Gradle and a JDK 17+ (set JAVA_HOME_GRADLE and ANDROID_HOME in `.env`)")
    env = dict(os.environ)
    env["JAVA_HOME"] = jh
    env.setdefault("ANDROID_HOME", str(device_ui.sdk_dir() or ""))
    env.setdefault("ANDROID_SDK_ROOT", env["ANDROID_HOME"])
    r = subprocess.run([g] + no_daemon() + ["-q"] + list(tasks),
                       cwd=str(ROOT / "android"), env=env)
    if r.returncode != 0:
        raise RuntimeError("gradle %s exited with %d" % (" ".join(tasks), r.returncode))


def stage_apk(release=False):
    """Copy the package this level is about into out/DSiPad.apk.

    pre-release judges and archives the file people download, so it stages the release build; every
    other level stages the debug one. Either build answers the probes, because they go through root
    (`test/phone.py`) rather than through a debuggable package. Before this, the
    gate always staged the debug build and a release handed out by hand was a package no run had ever
    looked at — the device level then went red on a phone holding the shipped build, for reasons that
    were about packaging, not about the pad.
    """
    kind, name = ("release", "app-release.apk") if release else ("debug", "app-debug.apk")
    src = ROOT / "android" / "app" / "build" / "outputs" / "apk" / kind / name
    if not src.exists():
        raise RuntimeError("no APK at %s" % src)
    OUT.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(src, OUT / "DSiPad.apk")
    print("          产物：%s -> out/DSiPad.apk" % name)



def need_pytest():
    """Turn a missing test dependency into a refusal to start, not a red full of noise.

    Without this check `python -m pytest` dies with "No module named pytest" and the step reports a
    bare exit code 1 — the reader cannot tell a broken contract from an unprovisioned machine.
    require_env() asks this before the first case, so it normally answers yes.
    """
    import importlib.util
    missing = [m for m in ("pytest", "pytest_bdd", "pytest_timeout")
               if importlib.util.find_spec(m) is None]
    if missing:
        raise Absent("this Python (%s) lacks %s — run: %s" % (PY, ", ".join(missing), VENV_FIX))


VENV_FIX = "uv venv .venv && uv pip install -r test/requirements.txt"


def probe(kind):
    """(what is missing, how to fix it) for one dependency, or None when it is there."""
    if kind == "python":
        import importlib.util
        missing = [m for m in ("pytest", "pytest_bdd", "pytest_timeout")
                   if importlib.util.find_spec(m) is None]
        if missing:
            return ("这个 Python 缺 %s（%s）" % (", ".join(missing), PY), VENV_FIX)
        return None
    if kind == "signing":
        # What pre-release needs to hand out a package: the keystore and the three secrets around it.
        # Without them both build types fall back to the debug key, which installs and cannot ship.
        missing = [v for v in ("DSIPAD_KEYSTORE", "DSIPAD_STORE_PASSWORD",
                               "DSIPAD_KEY_ALIAS", "DSIPAD_KEY_PASSWORD")
                   if not (os.environ.get(v) or "").strip()]
        if missing:
            return ("没有签名环境变量 %s：release 包会退回 debug 签名，发不得" % ", ".join(missing),
                    "在 `.env` 里写 DSIPAD_KEYSTORE / DSIPAD_STORE_PASSWORD / "
                    "DSIPAD_KEY_ALIAS / DSIPAD_KEY_PASSWORD 再跑；只查产物不要签名时用 --skip-archive")
        return None
    if kind in ("gradle", "sdk"):
        import device_ui
        if kind == "gradle":
            if not device_ui.gradle() or not device_ui.java_home():
                return ("没有 Gradle 或 JDK 17+", "在 `.env` 写 ANDROID_HOME 与 JAVA_HOME_GRADLE")
        elif not device_ui.sdk_dir():
            return ("没有 Android SDK", "在 `.env` 写 ANDROID_HOME")
        return None
    if kind == "clang":
        import test_fakeipad
        if not test_fakeipad._clang():
            return ("没有 clang：环回套件要把 ios/test/fakeipad.c 编成本机程序",
                    "装 LLVM（scoop install llvm），或改 test/test_fakeipad.py 的 CLANG_CANDIDATES")
        return None
    if kind == "avd":
        dev = handset_for(avd_only=True)
        if dev:
            return None
        import device_ui
        sdk = device_ui.sdk_dir()
        # `ANDROID_SERIAL` is the one way to point a run at a machine; `EMULATOR_SERIAL` in `.env` is
        # where this computer writes down the lab's AVD, so the same level does not have to be told
        # the address again on every command line. Neither is guessed: both are names, and an
        # emulator started on this machine is refused either way.
        want = (os.environ.get("ANDROID_SERIAL") or localenv.get("EMULATOR_SERIAL") or "").strip()
        # Three refusals, each saying which mistake was made: nothing was named, what was named is a
        # phone, or what was named is an AVD started on this machine.
        if want and sdk and want in device_ui.devices(sdk):
            why = device_ui.local_avd_refusal(want)
            if why:
                return (why, "把 `ANDROID_SERIAL` 指到实验室的 Android10")
            return ("手机侧行为要一台 AVD，`ANDROID_SERIAL` 指的是 %s（手机）" % want,
                    "把 `ANDROID_SERIAL` 指到实验室的 Android10")
        return ("没有可用的 AVD：`ANDROID_SERIAL` 没设、`.env` 没有 EMULATOR_SERIAL，"
                "或它指向的设备不在 adb 里",
                "把这一档要用的 AVD 给到 `ANDROID_SERIAL` 或 `.env` 的 EMULATOR_SERIAL"
                "（实验室的 Android10）；gate 不会自己挑")
    if kind in ("mac", "xcode"):
        import machost
        try:
            machost.require()
            if kind == "xcode":
                rc, out = machost.ssh("xcodebuild -version | head -1", timeout=60)
                if rc != 0 or "Xcode" not in out:
                    return ("Mac 上没有 Xcode：%s" % machost.clean(out).strip()[-120:],
                            "在 Mac 装 Xcode，`.env` 的 MAC_SIMULATOR 指定一台模拟器")
        except machost.Absent as e:
            return ("Mac 不应答（%s）" % str(e)[:120],
                    "把到 Mac 的 ssh 隧道开起来（`.env` 的 MAC_HOST / MAC_PORT）")
        return None
    if kind == "real":
        import preflight
        global PREFLIGHT_BLOCKERS
        PREFLIGHT_BLOCKERS = preflight.report()
        if PREFLIGHT_BLOCKERS:
            return ("真机前置未就绪：%s" % "；".join(PREFLIGHT_BLOCKERS[:3]),
                    "按上面清单做完（python test\\preflight.py 可单独重查）")
        return None
    raise AssertionError("unknown dependency %r" % kind)


def require_env():
    """Ask every dependency this level needs, once, before the first case runs.

    Missing means refuse (exit 2): the run never starts, so nothing is recorded as skipped and no
    green line can describe a layer that was never exercised. `--skip-*` removes a section from
    the list instead of pretending it passed.
    """
    need = ["python"]
    if not skip_build:
        need += ["gradle", "sdk", "clang"]
    # The AVD section and the iPad UI section both sit inside `not skip_build`, so --skip-build
    # takes their dependencies out of the list too: asking for a Mac the run will never use is
    # the same mistake as recording a skip.
    if not skip_build and level != "pre-commit":
        need += ["avd"]
    # pre-release archives the package people download, so it has to be signed with the project key,
    # not the debug one. `--skip-archive` asks for the artefact check without the archive, and then
    # the debug-key fallback is fine.
    if level == "pre-release" and not skip_archive:
        need += ["signing"]
    # No Mac is not a missing dependency to be skipped: the two iPad sections need one, so it is a
    # dependency this level owes, and its absence is the same refusal as a missing AVD.
    if not skip_build and level != "pre-commit" and not skip_ipad_ui:
        need += ["mac", "xcode"]
    if device_only:
        # The `ui` section builds the two debug APKs itself — an instrumented case has to be compiled
        # from the same tree it is judging — so a device run needs Gradle and the SDK even though the
        # build section above is out of that level by construction.
        need += ["gradle", "sdk"]
        need += ["real"]
    # Ask in order and stop at the first miss when it is the venv itself: every later probe imports
    # through that venv, so continuing past it reports a missing clang or Mac as an ImportError
    # traceback instead of the refusal this function is for.
    missing = []
    failed = set()
    for kind in dict.fromkeys(need):
        # A Mac that is not there cannot be asked about its Xcode: the second answer would only
        # repeat the first refusal under a different name.
        if kind == "xcode" and "mac" in failed:
            continue
        m = probe(kind)
        if m:
            missing.append(m)
            failed.add(kind)
            if kind == "python":
                break
    if missing:
        print("\n拒绝运行：%s 缺 %d 项依赖，一条用例都不跑。" % (level, len(missing)))
        for what, fix in missing:
            print("   - %s" % what)
            print("     补：%s" % fix)
        print("\n环境不在场不是测试结果，所以这里不记 SKIP、也不写结果文件。"
              "这一档确实不要某一段时用 --skip-build / --skip-ipad-ui / --skip-archive；"
              "真机那一段是单独一档 --level device。")
        sys.exit(2)
    print("   依赖：%d 项都在场（%s）" % (len(set(need)), " / ".join(dict.fromkeys(need))))


def suite(*target, env=None, timeout=SUITE_TIMEOUT, case_timeout=CASE_TIMEOUT):
    """一个 pytest 套件，结果由 conftest 写成 `pytest-<run>.jsonl`。

    `--rootdir` 必须显式指到 test/：这个仓库根上有 .git，pytest 会把 rootdir 定到仓库根，
    用例 nodeid 就变成 test\\test_xxx.py，结果里的层和文件归属会多出一层。

    `env` 加在进程环境上，用来把 `ANDROID_SERIAL` 钉到这一档该跑的那台机器：同一个 `-m` 选择器
    在不同档位指向不同的设备（映射跑 AVD，扫描跑真机），而子进程只认环境变量。

    `case_timeout` 交给 pytest-timeout：卡住的那一条按自己的名字红，并带上它停在哪一行；`timeout`
    仍然是整场的天花板，只在解释器本身没起来时才用得上。

    A pytest run exits 0 even when every case inside skipped, so the gate has to read the counts
    itself. A skip fails the step at every level (`-rs` prints the reason each one gave): a case
    that skipped verified nothing, and this file no longer has a "let it through" flag.
    """
    need_pytest()
    run_env = dict(os.environ)
    run_env.update(env or {})
    try:
        r = subprocess.run([PY, "-X", "utf8", "-m", "pytest", "-q", "--no-header", "-rs",
                            "--timeout", str(case_timeout), "--timeout-method", "thread",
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


def suites(*target, env=None, timeout=SUITE_TIMEOUT, case_timeout=CASE_TIMEOUT):
    """Several suites in one pytest process, for the ones that need nothing but this machine.

    A pytest start costs ~1.2 s before the first assertion: pytest itself, pytest-bdd's gherkin
    parser and pytest-timeout all import first. Ten of those is twelve seconds spent on nothing,
    which is real money when the suite is meant to run every turn. The cases are unchanged and each
    still writes its own row, so the layers and the floors read the same.
    """
    need_pytest()
    run_env = dict(os.environ)
    run_env.update(env or {})
    try:
        r = subprocess.run([PY, "-X", "utf8", "-m", "pytest", "-q", "--no-header", "-rs",
                            "--timeout", str(case_timeout), "--timeout-method", "thread",
                            "--rootdir", str(ROOT / "test")] + list(target),
                           cwd=str(ROOT / "test"), capture_output=True, text=True,
                           encoding="utf-8", errors="replace", env=run_env, timeout=timeout)
    except subprocess.TimeoutExpired:
        raise RuntimeError("%s：%d 秒没有返回，已杀掉" % (" ".join(target), timeout))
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

    `ANDROID_SERIAL` decides, else `EMULATOR_SERIAL` from `.env`, so the level is not told the
    address again on every command line. Nothing is inferred from whatever adb happens to list: a
    gate that silently drove whichever answered first would hand back a verdict about a machine
    nobody chose.

    A local AVD is refused even when named. `EMULATOR_SERIAL` keeps the AVD on the lab's `Android10`;
    a local one shares a userdata image with it and paints a different status bar, so its green would
    be read as a verdict about the lab. There is no override.

    `real=True` drops every emulator, even a pinned and permitted one. The scan and the cross-machine
    scenarios fire UDP on the phone's own interface; an emulator sits behind a NAT that carries
    unicast to the LAN but drops the broadcast a freshly started end depends on, so a red there
    blames the code for the network.

    `avd_only=True` is the reverse: the local gate never touches a plugged phone, so a phone is not
    a substitute for the AVD this level asked for, pinned or not.
    """
    try:
        import device_ui
        sdk = device_ui.sdk_dir()
        if not sdk:
            return ""
        want = (os.environ.get("ANDROID_SERIAL") or localenv.get("EMULATOR_SERIAL") or "").strip()
        if not want or want not in device_ui.devices(sdk):
            return ""
        if device_ui.is_avd(sdk, want):
            return "" if real or device_ui.local_avd(want) else want
        return want if not avd_only else ""
    except (OSError, subprocess.SubprocessError, ImportError):
        return ""
    return ""


def device_label():
    """The phone attached right now: model / Android release / adb serial, or "none".

    Read-only: a missing phone stays "none", it is never guessed. The serial is part of it because
    the phone moves between addresses (a LAN link, a USB cable) and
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

    Read off the device itself rather than a typed label: the name is a label someone typed, the
    property is what the cases actually ran against. Absent device stays "none", never guessed.
    """
    try:
        import device_ui
        sdk = device_ui.sdk_dir()
        if sdk and device_ui.devices(sdk):
            return device_ui.android_release(sdk) or "unknown"
    except Exception:                              # noqa: BLE001
        return "none"
    return "none"




# 必须插着手机或点亮 iPad 才跑得动的层。用来把「这台机器上就能跑」和「设备在场才跑」两个分母分开。
# ui-ipad rides on a simulator, but it is still a screen: it needs the Mac and Xcode, and nothing
# about it runs on the machine that types the commit.
# Which layers need a device or a Mac at all, as opposed to the ones a plain checkout can run. Used
# for the "offline / needs to be there" split in the summary, and to name what a level never touched.
NEEDS_DEVICE = ("bdd-single", "bdd-cross", "device-emulator", "device-real", "ui", "ui-ipad",
                "release-smoke")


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
        "release-smoke": "发行包 · 上机",
    }
    order = ("unit", "contract", "loopback", "bdd-module", "bdd-single", "bdd-cross",
             "build", "device-emulator", "device-real", "ui", "ui-ipad", "release-smoke")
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
    if level != "device":
        # The real devices are a level of their own, so every non-device run names what it cannot
        # cover: a green here never means a pad was put in a game. The list is derived, not typed —
        # a layer that moves levels must not leave a sentence behind claiming the old arrangement.
        print("   要真机的那几层（%s）这一轮没有跑：它们在 --level device 上单独跑。"
              % " / ".join(DEVICE_LAYERS))
    if level not in ("pre-release", "device"):
        # Name only what this level really did not run. The iPad UI layer moved into pre-push, so a
        # fixed sentence that still lists it would tell the reader the opposite of what happened.
        absent = ["手机界面（instrumented）", "真机 E2E", "发行包上机"]
        if level == "pre-commit":
            absent.insert(0, "iPad 界面")
        print("   本阶段未执行：%s —— 更高档位才跑，所以「0 失败」只代表上面这几层"
              % " · ".join(absent))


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
        "device": device_label(),
        "android": android_label(),
        # A run that never touched a phone or an iPad says so in its own record: the release note
        # and anyone reading the archive later has to know which layers were not exercised.
        "layers_not_run": [l for l in NEEDS_DEVICE if l not in expected_layers(level)],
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
probe_locks = []
if device_only:
    probe_locks = ["phone", "ipad"]
elif not skip_build and level != "pre-commit":
    probe_locks.append("avd")
    if not skip_ipad_ui:
        probe_locks.append("mac")
if probe_locks:
    lease(probe_locks, "gate --level %s environment check" % level)
require_env()
if not device_only:
    LEASE_STACK.close()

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
    # The documents state numbers the code owns - the listening ports, the instrumented case count,
    # the .deb package type. Read the truth out of the code and assert the prose against it, so a
    # change on one side without the other is red here instead of stale in a reader's hands.
    run("文档与代码一致（端口 / 用例数 / 包类型）",
        lambda: suite("test_docs.py"))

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
    # pre-release hands out the release package, so it compiles that one too. Both are built: the
    # debug APK is what the probe suites read, the release APK is what people install.
    if level == "pre-release":
        tasks += [":app:assembleRelease"]

    def _unit_cases():
        gradle(*tasks)
        p = RESULTS / "junit5.jsonl"
        # A test task that does not run writes nothing, and merge() would then fold in the Python
        # rows only: a green gate over a suite that never executed. Refuse that here.
        if not p.exists() or p.stat().st_size == 0:
            raise RuntimeError("JUnit 5 wrote no rows (%s): the test task did not run, or the "
                               "listener did not load" % p.name)
        if level != "pre-commit":
            stage_apk(release=level == "pre-release")

    if level == "pre-commit":
        run("单元 · 纯计算（small）：Gradle 编译 + JUnit 5", _unit_cases)
    else:
        # androidTest 源集只有到 pre-release 的 connectedDebugAndroidTest 才会被编译。控件 id 改名、
        # 重构删掉测试依赖的类，于是都要等插上手机才发现；让它跟着同一趟进编译器。
        run("编译 · 单测 · 打包（一次调用）：JUnit 5 / APK / androidTest 进编译器", _unit_cases)
    # The iPad's pure logic is compiled and run on the Mac, so it belongs to the level that already
    # needs a Mac (pre-push). pre-commit promises "everything here runs on this machine".
    if level != "pre-commit" and not skip_ipad_ui:
        run("iPad 纯逻辑（small）：下标 / 探针字段 / 语言 / 收件人",
            lambda: suite("test_ipad_small.py"))

    # Twelve small suites that need nothing but this machine, in one pytest process: the interpreter
    # start costs more than the cases do (see `suites`). What they hold down, in order:
    # the iPad's tap hook answers instead of failing when it cannot find a control (26 UI cases ride
    # on it); JUnit XML keeps "did not run" and "ran and failed" two different things; the bench-side
    # adb-text parsers; the `.env` reader's quotes, `export` prefix and empty input; the .deb ar
    # member offsets and odd-size padding; build-tool resolution; the Mac ssh chatter filter; the two
    # getevent parsers staying in step; the Java/C string escapes the generators emit; node-id
    # normalization, which drives dedupe and report rows; the skills' frontmatter and the lease locks
    # that keep two agents off one device.
    run("离线小套（12 个套件，一次进程）：自点口子 / 报告 / 台架解析 / 本机配置 / 包解析 / "
        "构建工具 / Mac 连接 / 解析器一致 / 生成物转义 / 用例编号 / 技能 / 资源租约",
        lambda: suites("test_hook.py", "test_junit_xml.py", "test_pads_parse.py",
                       "test_localenv.py", "test_deb_ar.py", "test_apk_tools.py",
                       "test_machost.py", "test_parser_drift.py", "test_gen_helpers.py",
                       "test_testresults.py", "test_skills.py", "test_lease.py"))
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
    lease(["avd"], "gate --level %s AVD section" % level)
    dev = handset_for(avd_only=True)        # require_env() 已经确认这台 AVD 在场，真机不算
    # The mapping/combo scenarios bind a real iPad through a LAN scan; an emulator behind NAT cannot
    # reach it, so they are marked `real` and run only in the pre-release real-device section. The
    # AVD here proves the bench-side hotplug path instead.
    run("实体手柄的热插拔（small）：插上出卡、拔掉收卡、另一只不动",
        lambda s=dev: suite("-m", "bench", "bdd", timeout=BDD_TIMEOUT,
                            env={"ANDROID_SERIAL": s}))

    if level == "pre-release":
        # The artefact, on the AVD. The package people install would otherwise leave with two static
        # checks and no run; this installs it, puts the accessibility switch back and reads its screen.
        # Root comes from `adb root` on this image, the same way the probes get it. It goes after the
        # bench suite because installing it replaces the debug package, and an AVD is disposable —
        # unlike the phone.
        def shipped(s=dev):
            r = subprocess.run([PY, "-X", "utf8", str(ROOT / "test" / "release_smoke.py"),
                                "--serial", s, "--replace"],
                               capture_output=True, text=True, encoding="utf-8", errors="replace")
            out = (r.stdout or "") + (r.stderr or "")
            for line in out.strip().splitlines()[-10:]:
                print("          " + line)
            if r.returncode == 2:
                raise Absent(out.strip().splitlines()[-1] if out.strip() else
                             "the shipped package could not be installed")
            if r.returncode != 0:
                raise RuntimeError("not every shipped-package case passed")

        run("发行包上机（large）：装得上 / 不是调试包 / 起得来 / 版本行 / 地址行", shipped)

    LEASE_STACK.close()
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
    else:
        lease(["mac"], "gate --level %s iPad UI" % level)
        run("UI · iPad 屏幕（medium）：齿轮开设置页 / 主题页列出全部主题", ipad_ui)
        LEASE_STACK.close()

# 4) 产物校验 + 归档。真机那一段不在这里：它是 `--level device`，单独跑。
if level == "pre-release":
    head("产物校验")
    run("apk 包名 / 版本 / 签名", lambda: suite("test_apk.py"))
    # The .deb is the only thing that reaches the iPad, and nothing used to look inside it: a package
    # with the binaries alone still left the previous theme art on the device. Offline, and the file
    # is already on disk, so this costs nothing.
    run("ipad 包：三个二进制 / 主题图 / control 版本 / 安装脚本",
        lambda: suite("test_deb.py"))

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

# 4b) 真机：手机与 iPad 单独一档，设备空出来才跑
if device_only:
    # 前置清单不在这里重查：require_env() 已经跑过 preflight.report() 并把清单打在开跑之前。
    head("真机前置")

    # 先把包装上去，四段跑同一个产物：以前安装排在 `ui` 段最后，前面三段跑的是上一次装上去
    # 的那个包，一条绿了的用例说明不了本次构建。安装只花两秒（root `pm install`），重装与否
    # 由 sha256 决定，所以这一段装完之后 `ui` 段自己那一遍是空转。
    def install_ui_apks():
        rc = subprocess.run([PY, "-X", "utf8", str(ROOT / "test" / "device_ui.py"),
                             "--install-only"]).returncode
        if rc == 2:
            raise Absent("device environment absent: no phone, screen off, locked, or no root"
                         " to install with")
        if rc != 0:
            raise RuntimeError("the UI APKs did not install")

    run("真机 · 装包：app-debug 与 androidTest 两个 APK 由 root `pm install` 落地，四段共用同一个包",
        install_ui_apks)

    head("真机测试")
    run("设备 · 真机检查（large）：iPad 守护 / iPad 应答 / 手机 PING / 手机版本",
        lambda: suite("test_device.py"))
    # Behaviour scenarios: one Gherkin feature per user-visible interaction. Split by size so a
    # red line already says where to look: small broke on the iPad alone, medium spans both ends.
    run("BDD · 单机（small）：iPad 换肤 / 设置页齿轮 / 语言档位 / 包内插画 / 映射连招",
        lambda: suite("-m", "small and not bench", "bdd", timeout=BDD_TIMEOUT))
    # 跨端三组标了 `real`：扫描是 254 个 UDP 广播，emulator 的 NAT 发不出去，所以这一档
    # 必须把 `ANDROID_SERIAL` 钉在一台真机上。require_env() 的 real 一项已经保证真机与 iPad
    # 都在场，这里直接把串口钉上去。
    real_dev = handset_for(real=True)
    run("BDD · 跨端（medium）：手机跟随 / 后台追平 / 两端的冷启动被 HELLO 重新认领",
        lambda s=real_dev: suite("-m", "medium and real", "bdd", timeout=BDD_TIMEOUT,
                                 env={"ANDROID_SERIAL": s}))
    # The UI suite needs an attached phone. Exit code 2 means the environment changed after the
    # check at the top (screen off, locked, the phone lost its root): a red, and the reason belongs
    # in the probe rather than in a skip.
    def ui():
        rc = subprocess.run([PY, "-X", "utf8", str(ROOT / "test" / "device_ui.py")]).returncode
        if rc == 2:
            raise Absent("device environment absent: no phone, screen off, locked,"
                         " or no root to install with")
        if rc != 0:
            raise RuntimeError("not every device UI case passed")

    run("UI · 手机界面（large）：首页 / 配置页 / 屏幕手柄", ui)
    LEASE_STACK.close()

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
    floors = load_floors()
    if UPDATE_FLOORS:
        # Only a green run may set a floor. A level half-run (a suite that skipped, a device that
        # walked off) would otherwise bake "whatever happened to execute" in as the new minimum, and
        # the next red run would look normal because it matches the wreckage.
        bad = sum(1 for rec in payload.get("records", []) if rec.get("status") != "passed")
        if fail or bad:
            fail += 1
            print("\n[FAIL] 这一轮有 %d 条没通过、%d 个步骤失败：不写下限。先让它全绿。" % (bad, fail - 1))
        else:
            # One level at a time: a level's floors are the counts that level actually produced, so
            # `--level device --update-floors` writes what the phone and the iPad ran and leaves the
            # offline levels alone.
            recorded = floors.setdefault(level, {})
            recorded.update(seen)
            save_floors(floors)
            print("   下限已写入 %s [%s]：%s" % (FLOORS_FILE.name, level,
                                                " / ".join("%s %d" % kv for kv in sorted(seen.items()))))
    else:
        for layer, min_n in sorted(floors.get(level, {}).items()):
            if layer in seen and seen[layer] < min_n:
                short_layers.append("%s：%d 条，下限 %d" % (layer, seen[layer], min_n))
        # A floor only catches shrinkage. If the run has grown well past it, the guard has less to
        # stand on than it looks: say so instead of letting the number rot for another month.
        grown = ["%s %d→%d" % (layer, floors[level][layer], seen[layer])
                 for layer in sorted(floors.get(level, {}))
                 if layer in seen and seen[layer] > floors[level][layer]]
        if grown:
            print("   下限比实际低（%s）：跑一次 `--update-floors` 把登记数跟上。" % "，".join(grown))
        if level not in floors:
            print("   这一档还没有登记过下限：跑一次 `--update-floors` 才会开始守它。")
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
    print("\n[FAIL] 本轮用例比登记的少（删用例要在同一次提交里跑 --update-floors）：")
    for s in short_layers:
        print("   - " + s)

if fail:
    print("\n门禁未通过：%d 项失败" % fail)
    sys.exit(1)
print("\n门禁通过")
