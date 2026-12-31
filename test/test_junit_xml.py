# JUnit XML 怎么写。离线用例：喂几行假的合并结果，断言 XML 里「没跑」和「跑了没过」分得开。
#
# 为什么要有：CI、IDE 和任何统计脚本读的是 XML，读不懂我们控制台打的那段字。两者混成一个
# 状态，最坏的形状是「红的一路绿灯合并」。所以这里有三种写法各一条：失败、跳过（带原因）、
# 声明了但这一轮没有结果（NOT_RUN）。

import xml.etree.ElementTree as ET

import pytest

import testresults

pytestmark = [
    pytest.mark.small,
    pytest.mark.parent_suite("测试工具 · 报告（small）"),
    pytest.mark.epic("JUnit XML 报告"),
    pytest.mark.feature("JUnit XML 报告"),
    pytest.mark.suite("JUnit XML 报告"),
]


def row(case_id, status="passed", layer="unit", skip_reason=None, error=None):
    return testresults.record(case_id, "用例 %s" % case_id, status=status, layer=layer,
                              skip_reason=skip_reason, error=error, description="说明")


def write(tmp_path, rows):
    path = tmp_path / "junit.xml"
    testresults.write_junit(rows, path=path, level="pre-commit")
    return ET.parse(str(path)).getroot()


def valid_row(**over):
    """A row that passes every validation rule, then one field is mutated for the rule under test."""
    row = testresults.record("v::1", "校验样例", description="说明")
    row.update(over)
    return row


@pytest.mark.title("失败写成 failure，不是 skipped")
@pytest.mark.description(
    "一行 failed 的记录。期望：<failure> 带着错误文本，且没有任何 <skipped>。"
    "失败会怎样：CI 把红的读成跳过，红的构建一路绿灯合并。")
def test_failure_stays_failure(tmp_path):
    root = write(tmp_path, [row("a::b", status="failed", error="java.lang.AssertionError: 报文第 3 位不对")])
    case = root.find("./testsuite/testcase")
    assert case.find("failure") is not None, "failed 必须写 <failure>"
    assert "报文第 3 位不对" in case.find("failure").get("message"), "错误文本要带上"
    assert case.find("skipped") is None, "失败不许同时是跳过"


@pytest.mark.title("跳过带原因，且不算通过")
@pytest.mark.description(
    "一行 skipped、写了原因。期望：<skipped> 的 message 就是那句原因，套件的 skipped 计数是 1、failures 是 0。"
    "失败会怎样：跳过显示成通过，或者只剩一个光秃秃的 skipped 让人不知道为什么没跑。")
def test_skip_keeps_the_reason(tmp_path):
    root = write(tmp_path, [row("a::c", status="skipped", layer="bdd-single",
                                skip_reason="手机不在 adb 上")])
    suite = root.find("./testsuite")
    assert suite.get("skipped") == "1" and suite.get("failures") == "0"
    assert suite.find("./testcase/skipped").get("message") == "手机不在 adb 上"


@pytest.mark.title("没拿到结果的那条写 NOT_RUN")
@pytest.mark.description(
    "一行 pending（用例声明了但这一轮没有结果）。期望：<skipped> 的 message 以 NOT_RUN 开头。"
    "失败会怎样：没跑的和跳过的混成一种灰色，谁也说不清是机器不在还是用例没写。")
def test_pending_is_not_run(tmp_path):
    root = write(tmp_path, [row("a::d", status="pending", layer="ui")])
    message = root.find("./testsuite/testcase/skipped").get("message")
    assert message.startswith("NOT_RUN"), "pending 要写成 NOT_RUN：%r" % message


# ---------------- validate(): the report model's own invariants ----------------

@pytest.mark.title("一条合规记录不产生任何问题")
@pytest.mark.description(
    "一行字段齐全、状态/档位合法、带说明、带跳过原因的记录。期望：validate 返回空问题列表。"
    "失败会怎样：合规记录被误判成坏数据，门禁把正常一轮标红。")
def test_valid_row_has_no_problems():
    assert testresults.validate([valid_row()]) == []


@pytest.mark.title("跳过却没写原因要被挑出来")
@pytest.mark.description(
    "一行 skipped 但 skip_reason 为空。期望：validate 给出 skip_reason 相关问题。"
    "失败会怎样：设备不在场的跳过显示成无源灰色，事后分不清是环境缺还是用例没写。")
def test_skipped_without_reason_flagged():
    problems = testresults.validate([valid_row(status="skipped", skip_reason=None)])
    assert any("skip_reason" in p for p in problems), problems


@pytest.mark.title("说明为空要被挑出来")
@pytest.mark.description(
    "一行 description 为空。期望：validate 给出说明相关问题。"
    "失败会怎样：红用例只剩一个名字，报告读者不知道前提、期望和失败后果。")
def test_empty_description_flagged():
    problems = testresults.validate([valid_row(description="")])
    assert any("description" in p for p in problems), problems


@pytest.mark.title("非法状态要被挑出来")
@pytest.mark.description(
    "一行不在 passed/failed/skipped/pending 内的状态。期望：validate 给出状态相关问题。"
    "失败会怎样：未知状态被当成可接受状态，红的记录混进绿灯。")
def test_unknown_status_flagged():
    row = valid_row()
    row["status"] = "weird"
    problems = testresults.validate([row])
    assert any("状态" in p for p in problems), problems


@pytest.mark.title("非法档位要被挑出来")
@pytest.mark.description(
    "一行不在已知 LAYERS 内的 layer。期望：validate 给出档位相关问题。"
    "失败会怎样：新档位漏登记，结果在报告里落不到任何一层。")
def test_unknown_layer_flagged():
    row = valid_row()
    row["layer"] = "nope"
    problems = testresults.validate([row])
    assert any("layer" in p for p in problems), problems


@pytest.mark.title("重复记录 id 要被挑出来")
@pytest.mark.description(
    "两行相同 case_id，因此生成相同 id。期望：validate 给出 id 重复相关问题。"
    "失败会怎样：同一用例被记两次，计数和通过率被抬高。")
def test_duplicate_id_flagged():
    problems = testresults.validate([valid_row(), valid_row()])
    assert any("id 重复" in p for p in problems), problems


@pytest.mark.title("缺字段要被挑出来")
@pytest.mark.description(
    "一行删掉 name 字段。期望：validate 给出缺字段相关问题。"
    "失败会怎样：缺字段的记录直接进合并结果，报告渲染时取空值或崩掉。")
def test_missing_field_flagged():
    row = valid_row()
    del row["name"]
    problems = testresults.validate([row])
    assert any("缺字段" in p for p in problems), problems