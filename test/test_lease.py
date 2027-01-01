# Guards for the lease locks that serialize shared DSiPad resources across worktrees.
#
# `lease.py` lives with its skill, so it is loaded by path. Every case points `LOCK_ROOT` at a
# temporary directory: the real one is shared by every agent on the machine and a case must never
# read or delete somebody's lease.

import importlib.util
import sys
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
LEASE = ROOT / ".agents" / "skills" / "resource-lock" / "scripts" / "lease.py"

pytestmark = [
    pytest.mark.small,
    pytest.mark.parent_suite("测试工具 · 资源租约（small）"),
    pytest.mark.epic("资源租约"),
    pytest.mark.feature("资源租约"),
    pytest.mark.suite("资源租约"),
]


def _load():
    spec = importlib.util.spec_from_file_location("dsipad_lease", str(LEASE))
    module = importlib.util.module_from_spec(spec)
    sys.modules["dsipad_lease"] = module
    spec.loader.exec_module(module)
    return module


@pytest.fixture
def lease(tmp_path):
    module = _load()
    module.LOCK_ROOT = tmp_path / "locks"
    return module


@pytest.mark.title("有人持租约时第二个人拿不到")
@pytest.mark.description(
    "前置：一台设备上 A 已拿到 `device` 租约。期望：B 的 acquire 返回 3（忙），锁文件里记的是 A 的"
    "owner 和 purpose，锁没有被 B 覆盖。"
    "失败会怎样：两个 agent 同时驱动同一台设备，一个 run 的结论记在另一个 run 的名下。")
def test_second_acquire_is_busy(lease):
    assert lease.acquire("device", "agent-a", "device gate", 3600) == 0
    assert lease.acquire("device", "agent-b", "device gate", 3600) == 3
    holder = lease._read(lease._lock_path("device")[0])
    assert holder["owner"] == "agent-a"
    assert holder["purpose"] == "device gate"


@pytest.mark.title("别人不能替你释放租约")
@pytest.mark.description(
    "前置：`workspace` 租约由 A 持有。期望：B 的 release 返回 4，锁还在，A 的 release 返回 0。"
    "失败会怎样：一个 agent 释放掉另一个 agent 正持有的锁，互斥在最需要它的时刻失效。")
def test_release_by_another_owner_is_refused(lease):
    assert lease.acquire("workspace", "agent-a", "edit", 3600) == 0
    assert lease.release("workspace", "agent-b") == 4
    assert lease.status("workspace") == 3
    assert lease.release("workspace", "agent-a") == 0
    assert lease.status("workspace") == 0


@pytest.mark.title("过期租约可以被接手")
@pytest.mark.description(
    "前置：A 的租约已经过期（ttl 为负）。期望：B 的 acquire 返回 0，锁里记的是 B。"
    "失败会怎样：一个死掉的 agent 永久占住设备，后来的人只能手工删锁文件。")
def test_expired_lease_is_taken_over(lease):
    assert lease.acquire("device", "agent-a", "crashed run", -1) == 0
    assert lease.acquire("device", "agent-b", "device gate", 3600) == 0
    assert lease._read(lease._lock_path("device")[0])["owner"] == "agent-b"


@pytest.mark.title("两棵工作树的租约互不相干")
@pytest.mark.description(
    "前置：两个不同的工作树目录。期望：`workspace` 租约落在两个不同的锁文件上，一个被持有不影响"
    "另一个。失败会怎样：所有工作树挤在一把锁上，谁也没法和别人并行编辑自己的树。")
def test_workspace_locks_are_per_tree(lease, tmp_path):
    one, two = tmp_path / "one", tmp_path / "two"
    assert lease.acquire("workspace", "agent-a", "edit", 3600, str(one)) == 0
    assert lease.acquire("workspace", "agent-b", "edit", 3600, str(two)) == 0
    assert lease._lock_path("workspace", str(one))[0] != lease._lock_path("workspace", str(two))[0]
    assert lease.status("workspace", str(one)) == 3
