# Generator escape-guard helpers.
#
# gen_proto.need_quote renders Java string literals; gen_devices.c_literal renders C string
# literals. These run before javac / clang, so a broken escape would surface late in the build.
# Lock the two escape rules here with synthetic inputs so a regression fails in the offline gate.

import sys
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import gen_devices  # noqa: E402
import gen_proto  # noqa: E402

pytestmark = [
    pytest.mark.small,
    pytest.mark.parent_suite("测试工具 · 生成物转义（small）"),
    pytest.mark.epic("生成物生成器"),
    pytest.mark.feature("生成物生成器"),
    pytest.mark.suite("生成物生成器"),
]


@pytest.mark.title("need_quote 可打印 ASCII 原样保留并包双引号")
@pytest.mark.description(
    "输入普通字母数字与空格。期望输出仍是双引号包裹的原串，未插入转义。失败会怎样：Java 常量被多加 "
    "转义，javac 报错或字符串值变样，只能等到编译阶段才暴露。")
def test_need_quote_plain_ascii():
    assert gen_proto.need_quote("ab 9") == '"ab 9"'


@pytest.mark.title("need_quote 反斜杠与双引号转义")
@pytest.mark.description(
    "输入含一个反斜杠和一个双引号。期望反斜杠写成两个反斜杠，双引号写成 \\\"。失败会怎样：生成的 "
    "Java 字符串提前闭合，编译断裂。")
def test_need_quote_escapes_backslash_and_quote():
    assert gen_proto.need_quote('a\\b"c') == '"a\\\\b\\"c"'


@pytest.mark.title("need_quote 非 ASCII 转 \\uXXXX")
@pytest.mark.description(
    "输入中文。期望输出为对应的小写 \\uXXXX 码位，不依赖源文件编码。失败会怎样：中文被按字节直写，"
    "不同 javac 版本/编码下字符漂移。")
def test_need_quote_non_ascii_escaped():
    assert gen_proto.need_quote("中") == '"\\u4e2d"'


@pytest.mark.title("c_literal 反斜杠与双引号转义")
@pytest.mark.description(
    "输入含反斜杠和双引号。期望 C 串里两者都被转义后包双引号。失败会怎样：生成的 C 头文件字符串 "
    "提前闭合，clang 编译报错。")
def test_c_literal_escapes_backslash_and_quote():
    assert gen_devices.c_literal('x\\y"z') == '"x\\\\y\\"z"'


@pytest.mark.title("c_literal 空串给出空双引号")
@pytest.mark.description(
    "期望空输入渲染为 \"\"。失败会怎样：空设备名生成缺引号的裸串，C 编译失败。")
def test_c_literal_empty():
    assert gen_devices.c_literal("") == '""'