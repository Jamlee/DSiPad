# Artefact checks for the iPad side: what the .deb actually carries.
#
#   python -m pytest test\test_deb.py
#
# Offline. The .deb is built on the Mac by `scripts\build_deb.py`; this file only reads it, so no Mac
# and no iPad are needed. Until now nothing but a version string in the README looked inside the
# package: a build that shipped the binaries alone still passed every check.

import gzip
import io
import json
import re
import tarfile
from pathlib import Path

import pytest

ROOT = Path(__file__).resolve().parent.parent
CFG = json.loads((ROOT / "test" / "contract.json").read_text(encoding="utf-8"))
VERSION = CFG["version"]["name"]
DEB = ROOT / "dist" / ("v%s" % VERSION) / ("dsipad_%s_iphoneos-arm.deb" % VERSION)

BINARIES = (
    "./chimera/demo/dsipadd",
    "./usr/lib/TweakInject/rdmfi.dylib",
    "./Applications/DsiPad.app/DsiPad",
)


def parse_ar(data):
    """`!<arch>` 里的成员：名字与内容。deb 就是三段，不需要 dpkg 工具。"""
    assert data[:8] == b"!<arch>\n", "不是 ar 归档：%r" % data[:8]
    off = 8
    members = {}
    while off + 60 <= len(data):
        header = data[off:off + 60]
        name = header[:16].decode("utf-8", "replace").strip().rstrip("/")
        size = int(header[48:58].decode("ascii").strip())
        members[name] = data[off + 60:off + 60 + size]
        off += 60 + size + (size % 2)
    return members


def tar_names(blob):
    """Member name -> bytes. Small archives (a few MB), so reading them out is simpler than seeking."""
    out = {}
    with tarfile.open(fileobj=io.BytesIO(gzip.decompress(blob)), mode="r:") as tf:
        for m in tf.getmembers():
            body = tf.extractfile(m) if m.isreg() else None
            out[m.name.rstrip("/")] = body.read() if body else b""
    return out


@pytest.fixture(scope="module")
def deb():
    # A missing package is a red, not a skip: this version cannot be installed on the iPad until a
    # Mac has built it, and "there was nothing to inspect" must not read as "it is fine".
    assert DEB.exists(), ("%s 不存在：先在有 Mac 的机器上跑 python scripts\\build_deb.py "
                          "把这一版打出来" % DEB)
    return parse_ar(DEB.read_bytes())


@pytest.fixture(scope="module")
def data(deb):
    assert "data.tar.gz" in deb, "deb 里没有 data.tar.gz：%s" % sorted(deb)
    return tar_names(deb["data.tar.gz"])


@pytest.fixture(scope="module")
def control(deb):
    assert "control.tar.gz" in deb, "deb 里没有 control.tar.gz：%s" % sorted(deb)
    return tar_names(deb["control.tar.gz"])


@pytest.mark.epic("交付质量")
@pytest.mark.feature("iPad 安装包")
@pytest.mark.suite("产物校验")
@pytest.mark.title("三个二进制都在包里")
@pytest.mark.description("守护进程、注入的 dylib、App 本体少一个，装上去要么游戏里没有手柄、要么桌面没有入口，"
                         "而设备上只表现为「没反应」。")
def test_三个二进制都在包里(data):
    missing = [p for p in BINARIES if p not in data]
    assert not missing, "包里缺：%s" % ", ".join(missing)


@pytest.mark.epic("交付质量")
@pytest.mark.feature("iPad 安装包")
@pytest.mark.suite("产物校验")
@pytest.mark.title("主题图跟着这一版一起发")
@pytest.mark.description("每个主题的插画要在 App 包里：只带二进制的包会把上一版的主题图留在设备上，"
                         "换肤换到一半是旧图，看起来像缓存 bug。")
def test_主题图跟着这一版一起发(data):
    themes = ROOT / "assets" / "themes"
    keys = sorted(p.name[: -len(".ios.jpg")] for p in themes.glob("*.ios.jpg"))
    assert keys, "assets/themes 里没有 *.ios.jpg：先跑 python scripts\\make_themes.py"
    missing = ["bg_%s.jpg" % k for k in keys
               if "./Applications/DsiPad.app/bg_%s.jpg" % k not in data]
    assert not missing, "包里缺主题图：%s" % ", ".join(missing)


@pytest.mark.epic("交付质量")
@pytest.mark.feature("iPad 安装包")
@pytest.mark.suite("产物校验")
@pytest.mark.title("control 里的版本号与登记一致")
@pytest.mark.description("包名里的版本和 control 里的 Version 不一致时，dpkg 记的版本和文件名的版本会各说各话；"
                         "用文件名判「装的是哪一版」的人会判错。")
def test_control里的版本与登记一致(control):
    body = control.get("./control")
    assert body, "control.tar.gz 里没有 ./control：%s" % sorted(control)
    hit = re.search(r"^Version:\s*(\S+)\s*$", body.decode("utf-8", "replace"), re.M)
    assert hit, "control 里没有 Version 一行：\n%s" % body[:400]
    assert hit.group(1) == VERSION, "Version %s ≠ contract.json 的 %s" % (hit.group(1), VERSION)


@pytest.mark.epic("交付质量")
@pytest.mark.feature("iPad 安装包")
@pytest.mark.suite("产物校验")
@pytest.mark.title("安装脚本在场")
@pytest.mark.description("没有 postinst 就没有守护进程开机自起，没有 prerm 就卸不干净；"
                         "两个脚本缺一个，装完之后手机会连得上、iPad 上却没有进程在听。")
def test_安装脚本在场(control):
    missing = [p for p in ("./postinst", "./prerm") if p not in control]
    assert not missing, "control.tar.gz 里缺：%s" % ", ".join(missing)
