# Offline guards for the Mac ssh chatter filter machost owns.
#
# clean() strips the interactive-auth chatter ssh mixes into a failed-login stderr, so a failure
# reason shown to the reader carries the real error instead of a password prompt. Pure regex over
# text; no Mac, no ssh needed.

import sys
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import machost  # noqa: E402

pytestmark = [
    pytest.mark.small,
    pytest.mark.parent_suite("测试工具 · Mac 连接（small）"),
    pytest.mark.epic("Mac 连接诊断"),
    pytest.mark.feature("Mac 连接诊断"),
    pytest.mark.suite("Mac 连接诊断"),
]


@pytest.mark.title("过滤登录/口令提示 chatter，保留真正的报错行，顺序不变")
@pytest.mark.description(
    "喂一段混了 ssh 交互提示的 stderr。期望：含 authentication / prompts 的行（不分大小写）被去掉，"
    "真正的报错行保留且顺序不变。失败会怎样：报错理由被口令提示淹没，排查时看错方向。")
def test_clean_drops_auth_chatter_keeps_real_error():
    text = "Password: prompts to continue\nreal error line\nAUTHENTICATION failed"
    out = machost.clean(text)
    assert out.splitlines() == ["real error line"], "只应留下真正的报错行：%r" % out


@pytest.mark.title("None 或空文本给空串")
@pytest.mark.description(
    "期望：None 与空串都返回空串，不抛异常。失败会怎样：连接缺席时诊断理由变成空指针。")
def test_clean_empty():
    assert machost.clean(None) == ""
    assert machost.clean("") == ""