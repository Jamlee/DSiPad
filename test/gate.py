#!/usr/bin/env python3
# 发版门禁。一个入口，三档强度：
#
#   --level pre-commit   ~15s  静态检查 + 单元 + 行为              （提交前跑）
#   --level pre-push     ~30s  再加整包构建（dex/aapt/签名）        （推之前跑）
#   --level pre-release  ~70s  再加产物校验、模拟器、真机场景、归档  （打 tag 前跑）
#
# pre-release 不是 git 的钩子名，是本项目给「发版前」这一档起的名字。
#
# 测试结果统一交给 Allure：Java 侧走 allure-junit5 适配器，Python 侧走 allure-pytest，
# 两边都往 android\out\allure-results 写结果，最后由 allure 命令行生成报告。
# 报告本身是 Allure 的静态站点（android\out\allure-report），不是我们画的。
#
# 设备不在场时 pytest.skip（Java 侧同样 skip），报告里记 skipped —— 跳过绝不算通过。
#
# 模拟器相关开关：--skip-emulator 跳过整个模拟器段；--emulator-ui 额外把 23 条界面用例
# 放到实验机那台 AVD 上跑（gradlew connectedDebugAndroidTest，约 3 分钟，默认不跑）。

import json
import os
import shutil
import subprocess
import sys
import time
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "android" / "out"
RESULTS = OUT / "allure-results"
REPORT_DIR = OUT / "allure-report"
PY = sys.executable

ALLURE_VER = "2.29.0"
ALLURE_ZIP = OUT / "lib" / ("allure-commandline-%s.zip" % ALLURE_VER)
ALLURE_CLI = OUT / "lib" / "allure-cli" / ("allure-%s" % ALLURE_VER)
ALLURE_MIRRORS = (
    "https://maven.aliyun.com/repository/public/io/qameta/allure/allure-commandline/"
    "%s/allure-commandline-%s.zip",
    "https://mirrors.cloud.tencent.com/nexus/repository/maven-public/io/qameta/allure/"
    "allure-commandline/%s/allure-commandline-%s.zip",
)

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
emulator_ui = "--emulator-ui" in args
open_report = "--open" in args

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


def connected_on_emulator():
    """Run the instrumentation suite on the lab device.

    Gradle installs both APKs itself here, so the ColorOS install workaround is not involved at
    all. ANDROID_SERIAL keeps it on one device: Gradle would otherwise fan out to every adb
    device that happens to be attached, including the real phone.
    """
    import device_ui
    import emutray

    dev, serial = emutray.ensure()
    g, jh = device_ui.gradle(), device_ui.java_home()
    if not g or not jh:
        raise RuntimeError("need Gradle and a JDK 17+ (set java_home_gradle / sdk in AGENTS.local.md)")
    env = dict(os.environ)
    env["JAVA_HOME"] = jh
    env["ANDROID_SERIAL"] = serial
    env.setdefault("ANDROID_HOME", str(device_ui.sdk_dir() or ""))
    env.setdefault("ANDROID_SDK_ROOT", env["ANDROID_HOME"])
    print("          %s @ %s" % (dev.get("id"), serial))
    r = subprocess.run([g, "--no-daemon", "-q", ":app:connectedDebugAndroidTest"],
                       cwd=str(ROOT / "android"), env=env)
    if r.returncode != 0:
        raise RuntimeError("connectedDebugAndroidTest exited with %d" % r.returncode)


def copy_apk():
    """assembleDebug writes a signed APK; the gate and test_apk.py expect android/out/DSiPad.apk."""
    src = ROOT / "android" / "app" / "build" / "outputs" / "apk" / "debug" / "app-debug.apk"
    if not src.exists():
        raise RuntimeError("no APK at %s" % src)
    OUT.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(src, OUT / "DSiPad.apk")


def suite(target):
    """一个 pytest 套件，结果直接写进 allure-results。

    `--rootdir` 必须显式指到 test/：这个仓库根上有 .git，pytest 会把 rootdir 定到仓库根，
    用例 nodeid 就变成 test\\test_xxx.py，allure 顺着 nodeid 记出的 parentSuite 也就变成 "test"，
    报告里多出一层看着像用例名的分组。
    """
    sh([PY, "-X", "utf8", "-m", "pytest", "-q", "--no-header",
        "--rootdir", ROOT / "test",
        "--alluredir", RESULTS, target], cwd=ROOT / "test")


def allure_cli():
    """取 allure 命令行（单个 zip，解压即用）；缺了就下。"""
    exe = ALLURE_CLI / "bin" / ("allure.bat" if os.name == "nt" else "allure")
    if exe.exists():
        return exe
    ALLURE_ZIP.parent.mkdir(parents=True, exist_ok=True)
    if not ALLURE_ZIP.exists():
        for mirror in ALLURE_MIRRORS:
            url = mirror % (ALLURE_VER, ALLURE_VER)
            try:
                print("下载 allure 命令行：%s" % url)
                urllib.request.urlretrieve(url, ALLURE_ZIP)
                break
            except Exception as e:                     # noqa: BLE001
                print("  失败：%s" % e)
        else:
            raise RuntimeError("拿不到 allure 命令行，手动下载后放到 %s" % ALLURE_ZIP)
    ALLURE_CLI.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(ALLURE_ZIP) as z:
        z.extractall(ALLURE_CLI.parent)
    if not exe.exists():
        raise RuntimeError("解压后找不到 %s" % exe)
    return exe


def categories():
    """把失败归类规则放进结果目录 —— allures 从结果目录里的 categories.json 读它。

    规则文件放 test\\allure\\categories.json（进仓库），这里只做拷贝。
    顺序有意义：先匹配到的分类生效。
    """
    src = ROOT / "test" / "allure" / "categories.json"
    if not src.exists():
        return
    shutil.copyfile(src, RESULTS / "categories.json")


def emulator_label():
    """AVD name in the Environment panel, or "none". Read-only: never starts a device to fill it."""
    try:
        import emutray
    except Exception:                              # noqa: BLE001
        return "none"
    return emutray.default_device() if emutray.base_url() else "none"


def environment():
    """写 Allure 的 environment.properties：档位、提交号、时间、Python。

    键值一律用 ASCII：Allure 按 ISO-8859-1 读这个文件，写中文会变成乱码。
    取不到 git（PATH 里没有、或不是 git 仓库）就不写提交号，不让它把整个门禁拖红。
    """
    commit = ""
    try:
        commit = subprocess.run(["git", "-C", str(ROOT), "rev-parse", "--short", "HEAD"],
                                capture_output=True, text=True).stdout.strip()
    except OSError:
        pass
    lines = {
        "Gate": level,
        "Commit": commit or "(uncommitted)",
        "Time": time.strftime("%Y-%m-%d %H:%M:%S"),
        "OS": sys.platform,
        "Python": sys.version.split()[0],
        "Emulator": emulator_label(),
    }
    RESULTS.mkdir(parents=True, exist_ok=True)
    (RESULTS / "environment.properties").write_text(
        "\n".join("%s=%s" % (k, v) for k, v in lines.items()), encoding="utf-8")


print("门禁 -- %s   (%s)" % (level, ROOT))

# 清上一轮结果，免得报告里出现「这次没跑、上次还在」的旧套件
for d in (RESULTS, REPORT_DIR):
    if d.exists():
        shutil.rmtree(d)
RESULTS.mkdir(parents=True, exist_ok=True)

# 1) 静态检查
if level != "pre-release" or not skip_build:
    head("静态检查")
    run("跨端一致性（生成物 / 主题 / 主题图 / 版本号）",
        lambda: suite("test_contract.py"))

# 2) 编译 + 单元 + 行为（JUnit 5，Gradle 的 JVM 测试任务）
if not skip_build:
    head("编译 + 用例")
    run("Gradle 编译 + 单元用例 + 行为场景（JUnit 5）",
        lambda: gradle(":app:testDebugUnitTest"))

# 3) 整包构建
apk = OUT / "DSiPad.apk"
if level != "pre-commit" and not skip_build:
    head("整包构建")
    run("Gradle assembleDebug + 取包",
        lambda: (gradle(":app:assembleDebug"), copy_apk()))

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
            lambda: suite("test_emulator.py"))
        # The 23 UI cases take about three minutes and Gradle uninstalls both APKs afterwards, so
        # they are opt-in: pre-release stays a two minute gate unless someone asks for the UI.
        if emulator_ui:
            run("模拟器界面：connectedDebugAndroidTest", connected_on_emulator)
        else:
            skip("模拟器界面：connectedDebugAndroidTest", "加上 --emulator-ui 才跑，约 3 分钟")

    head("真机行为")
    if skip_device:
        skip("真机场景", "指定了 --skip-device")
        skip("真机界面", "指定了 --skip-device")
    else:
        run("真机场景：iPad 守护 / iPad 应答 / 手机 PING / 手机版本",
            lambda: suite("test_device.py"))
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

        run("真机界面：首页 / 配置页 / 屏幕手柄", ui)

# 5) 出报告：allure 命令行读结果目录，生成静态站点
report_error = None
try:
    environment()
    categories()
    exe = allure_cli()
    sh([exe, "generate", RESULTS, "-o", REPORT_DIR, "--clean"])
    print("\n报告 -> %s" % (REPORT_DIR / "index.html"))
    print("看报告：python test\\gate.py --open   （allure 自带本地服务器，file:// 打不开）")
except Exception as e:                           # noqa: BLE001
    report_error = str(e)
    fail += 1
    print("\n[FAIL] 报告生成失败：%s" % report_error)
    import traceback
    traceback.print_exc()

print("\n步骤：")
for s in steps:
    print("   %-4s %s%s" % (s["state"].upper(), s["name"],
                            "  —— " + s["why"] if s.get("why") else ""))

if open_report:
    subprocess.Popen([str(allure_cli()), "open", str(REPORT_DIR)], cwd=str(ROOT))
if fail:
    print("\n门禁未通过：%d 项失败" % fail)
    sys.exit(1)
print("\n门禁通过")
