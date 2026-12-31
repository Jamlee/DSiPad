# Offline guards for the .deb ar-archive parser test_deb owns.
#
# A .deb is an <ar> archive; test_deb.parse_ar reads member names and bodies without dpkg. The
# offsets (60-byte header, size field at 48:58), trailing-slash name stripping and odd-size
# padding are easy to mistype, so a hand-built minimal ar blob pins them without a real package.

import gzip
import io
import sys
import tarfile
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import test_deb  # noqa: E402

pytestmark = [
    pytest.mark.small,
    pytest.mark.parent_suite("测试工具 · 包解析（small）"),
    pytest.mark.epic("发行包解析"),
    pytest.mark.feature("发行包解析"),
    pytest.mark.suite("发行包解析"),
]


def _member(name, body):
    """One 60-byte ar header + body, padded to an even size like real ar archives."""
    hdr = bytearray(60)
    hdr[0:16] = name.ljust(16).encode()
    hdr[48:58] = str(len(body)).ljust(10).encode()
    return bytes(hdr) + body + (b"\n" if len(body) % 2 else b"")


@pytest.mark.title("ar 成员按偏移解析，去尾斜杠，奇数长度填充不串到下一台")
@pytest.mark.description(
    "手搓一段最小 ar：成员 a/（5 字节奇数）与 b（7 字节奇数）。期望：键名去掉尾斜杠，"
    "两台成员正文都原样取出，奇数长度的填充字节不被当成下一台正文。"
    "失败会怎样：解析偏移或填充算错，发行包检查会把成员正文读串，漏报缺二进制。")
def test_parse_ar_members_padding_and_slash():
    blob = b"!<arch>\n" + _member("a/", b"hello") + _member("b", b"world!!")
    members = test_deb.parse_ar(blob)
    assert members == {"a": b"hello", "b": b"world!!"}, "成员名与正文要对得上：%r" % members


@pytest.mark.title("不是 ar 归档当场报错")
@pytest.mark.description(
    "喂一段非 ar 头。期望：抛 AssertionError 说明不是 ar 归档，而不是静默给空表。"
    "失败会怎样：把损坏的 deb 当成空包，发行包缺文件被放过。")
def test_parse_ar_bad_magic():
    with pytest.raises(AssertionError):
        test_deb.parse_ar(b"XXXXXX not an archive")


@pytest.mark.title("只有 ar 头没有成员时给空表")
@pytest.mark.description(
    "期望：magic 之后没有成员头，解析成空字典。失败会怎样：空归档被当成解析崩溃。")
def test_parse_ar_empty():
    assert test_deb.parse_ar(b"!<arch>\n") == {}

def _gzip_tar(files, dirs=()):
    """Build a gzip tar blob: files = {name: bytes}, dirs = directory name list."""
    buf = io.BytesIO()
    with tarfile.open(fileobj=buf, mode="w") as tf:
        for name, body in files.items():
            info = tarfile.TarInfo(name)
            info.size = len(body)
            tf.addfile(info, io.BytesIO(body))
        for name in dirs:
            tf.addfile(tarfile.TarInfo(name))
    return gzip.compress(buf.getvalue())


@pytest.mark.title("tar 常规成员读出正文，目录条目去尾斜杠留空正文")
@pytest.mark.description(
    "造一个 gzip tar：常规文件 usr/bin/x 带 3 字节正文，目录 dir/ 无正文。期望：文件正文原样取出，"
    "目录条目键名去掉尾斜杠、正文为空字节。失败会怎样：目录条目带斜杠比对不上包内路径，或把目录当文件读出垃圾。")
def test_tar_names_regular_and_dir():
    blob = _gzip_tar({"usr/bin/x": b"abc"}, dirs=("dir/",))
    members = test_deb.tar_names(blob)
    assert members["usr/bin/x"] == b"abc"
    assert members["dir"] == b""


@pytest.mark.title("空 tar 给空表")
@pytest.mark.description(
    "期望：没有成员的 gzip tar 解析成空字典。失败会怎样：空包被当成解析崩溃。")
def test_tar_names_empty():
    assert test_deb.tar_names(_gzip_tar({})) == {}
