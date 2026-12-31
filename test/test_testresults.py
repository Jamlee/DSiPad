# Case-id normalization guard.
#
# testresults.case_id_for turns a pytest node id into the stable id used for dedupe and reporting.
# The directory prefix must be stripped (so the same case in another checkout keeps one id),
# backslashes must be normalized, and repeated whitespace collapsed. A wrong split would make two
# suites share an id or one case split into two rows in the merged report.

import pytest

import testresults

pytestmark = [
    pytest.mark.small,
    pytest.mark.parent_suite("测试工具 · 用例编号（small）"),
    pytest.mark.epic("结果模型"),
    pytest.mark.feature("结果模型"),
    pytest.mark.suite("结果模型"),
]


@pytest.mark.title("case_id_for 去掉目录前缀保留类名与参数")
@pytest.mark.description(
    "nodeid 为 test/foo/test_x.py::Class::test_name[param]。期望只留文件名，类名与参数原样保留。"
    "失败会怎样：跨目录同用例编号相撞，合并报告去重把第二台吞掉。")
def test_strips_directory_prefix():
    assert testresults.case_id_for(
        "test/foo/test_x.py::Class::test_name[param]") == "test_x.py::Class::test_name[param]"


@pytest.mark.title("case_id_for 反斜杠路径归一为斜杠")
@pytest.mark.description(
    "nodeid 用 Windows 反斜杠。期望目录前缀被剥掉，不留下反斜杠。失败会怎样：Windows 下生成的编号 "
    "带反斜杠，与 Linux/CI 上的同一用例对不上，重复计数。")
def test_normalizes_backslashes():
    assert testresults.case_id_for(
        "test\\foo\\test_x.py::test_name") == "test_x.py::test_name"


@pytest.mark.title("case_id_for 折叠多余空白并去首尾")
@pytest.mark.description(
    "nodeid 首尾与片段间有重复空格。期望内部空白压成单个、首尾去掉。失败会怎样：同一用例因空白 "
    "不同产生两个编号，合并报告重复成行。")
def test_collapses_whitespace():
    assert testresults.case_id_for(
        "  test_x.py::Class  ::test_name  ") == "test_x.py::Class ::test_name"


@pytest.mark.title("case_id_for 裸文件名不被误截")
@pytest.mark.description(
    "nodeid 直接是 test_x.py::test_name，没有目录段。期望原样保留，不误删文件名。失败会怎样："
    "根目录用例编号变空或缺文件名，报告定位不到用例。")
def test_bare_file_name_kept():
    assert testresults.case_id_for("test_x.py::test_x") == "test_x.py::test_x"