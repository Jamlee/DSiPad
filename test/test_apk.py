# 产物校验：编出来的 apk 是不是这一版、有没有签名。
#
#   python -m pytest test\test_apk.py
#
# 只在 pre-release 档跑（要先构建）。没构建就红：这个文件存在的理由就是判一个要发出去的包。

import json
import os
import re
import subprocess
from pathlib import Path

import pytest

import localenv

NT = os.name == "nt"


def tool(directory, name):
    """build-tools 里的可执行文件：Windows 带 .exe / .bat，其它平台不带。"""
    d = Path(directory)
    for cand in (d / (name + ".exe"), d / (name + ".bat"), d / name):
        if cand.exists():
            return cand
    return d / (name + (".exe" if NT else ""))


def cmdline(path, *args):
    p = str(path)
    if NT and p.lower().endswith((".bat", ".cmd")):
        return ["cmd", "/c", p, *args]
    return [p, *args]

def newest_build_tools(sdk):
    """The newest build-tools the SDK has, so a runner and this machine can differ."""
    root = Path(sdk) / "build-tools"
    versions = [p for p in root.iterdir() if p.is_dir()] if root.is_dir() else []
    if not versions:
        return root / "30.0.3"

    def num(p):
        return [int(n) if n.isdigit() else 0 for n in p.name.split(".")]

    return max(versions, key=num)

ROOT = Path(__file__).resolve().parent.parent
APK = ROOT / "out" / "DSiPad.apk"
CFG = json.loads((ROOT / "test" / "contract.json").read_text(encoding="utf-8"))
LOCAL = localenv.load()
SDK = Path(LOCAL.get("sdk") or os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or "")
BT = newest_build_tools(SDK)


@pytest.fixture(scope="module")
def apk():
    # A missing artefact is a red, not a skip: the only reason to run this file is to judge a package
    # somebody is about to hand out, and "there was nothing to judge" must not read as "it passed".
    assert APK.exists(), "还没有 %s，先构建" % APK
    return APK


@pytest.fixture(scope="module")
def badging_text(apk):
    aapt = tool(BT, "aapt")
    assert aapt.exists(), "找不到 aapt：%s（sdkmanager 装一份 build-tools）" % aapt
    r = subprocess.run([aapt, "dump", "badging", apk],
                       capture_output=True, text=True, encoding="utf-8", errors="replace")
    return r.stdout or ""


@pytest.fixture(scope="module")
def badging(badging_text):
    m = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'",
                  badging_text)
    assert m, "aapt 读不出包信息"
    return m.group(1), int(m.group(2)), m.group(3)


@pytest.mark.epic("交付质量")
@pytest.mark.feature("安装包")
@pytest.mark.suite("产物校验")
@pytest.mark.title("包名是 com.jamlee.ds4ipad")
@pytest.mark.description("包名必须是 com.jamlee.ds4ipad，改了会变成两个 App 并存、旧数据全丢。")
def test_包名是com_jamlee_ds4ipad(badging):
    name = badging[0]
    assert name == "com.jamlee.ds4ipad", "包名是 %s" % name


@pytest.mark.epic("交付质量")
@pytest.mark.feature("安装包")
@pytest.mark.suite("产物校验")
@pytest.mark.title("版本号与登记一致")
@pytest.mark.description("编出来的 APK 里的版本号要和登记表一致，防止「以为发了新版其实还是旧包」。")
def test_版本号与登记一致(badging):
    _, code, vname = badging
    assert vname == CFG["version"]["name"], "versionName %s ≠ %s" % (vname, CFG["version"]["name"])
    assert code == int(CFG["version"]["code"]), "versionCode %d ≠ %d" % (code, CFG["version"]["code"])


@pytest.mark.shipped
@pytest.mark.epic("交付质量")
@pytest.mark.feature("安装包")
@pytest.mark.suite("产物校验")
@pytest.mark.title("是 release 包，不是 debug 包")
@pytest.mark.description("out/DSiPad.apk 是要发出去的那一份：带 application-debuggable 就是 "
                         "assembleDebug 的产物被当成了发行包。失败说明归档的东西没人装过。")
def test_是release包不是debug包(badging_text):
    assert "application-debuggable" not in badging_text, (
        "这个 APK 是可调试的 debug 包，不能当发行包归档：在 pre-release 档上重新构建")


@pytest.mark.epic("交付质量")
@pytest.mark.feature("安装包")
@pytest.mark.suite("产物校验")
@pytest.mark.title("已签名")
@pytest.mark.description("apksigner verify 通过才装得上；签名不对的表现是安装时一句「应用未安装」。")
def test_已签名(apk):
    signer = tool(BT, "apksigner")
    # A missing tool is a red, not a skip: this file exists to judge the package, and "could not
    # check the signature" reported as a skip reads as a pass in every report that counts them.
    assert signer.exists(), "找不到 apksigner：%s（sdkmanager 装一份 build-tools）" % signer
    r = subprocess.run(cmdline(signer, "verify", "--print-certs", str(apk)),
                       capture_output=True, text=True)
    assert r.returncode == 0, "apksigner verify 失败：\n" + (r.stdout or "") + (r.stderr or "")


@pytest.mark.shipped
@pytest.mark.epic("交付质量")
@pytest.mark.feature("安装包")
@pytest.mark.suite("产物校验")
@pytest.mark.title("用的是项目密钥，不是 debug 密钥")
@pytest.mark.description("签名证书不能是 ANDROID DEBUG：退回 debug 密钥时包照样装得上，但升级时会因"
                         "签名不同装不过去。失败说明这台机器没有签名环境变量。")
def test_用的是项目密钥(apk):
    signer = tool(BT, "apksigner")
    assert signer.exists(), "找不到 apksigner：%s" % signer
    r = subprocess.run(cmdline(signer, "verify", "--print-certs", str(apk)),
                       capture_output=True, text=True)
    certs = (r.stdout or "") + (r.stderr or "")
    assert "CN=Android Debug" not in certs, "这个 APK 是 debug 密钥签的：\n" + certs[-400:]
