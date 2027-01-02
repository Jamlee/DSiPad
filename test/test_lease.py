# Guards for the lease locks that serialize shared DSiPad resources across worktrees.
#
# `lease.py` lives with its skill, so it is loaded by path. Every case points `LOCK_ROOT` at a
# temporary directory: the real one is shared by every agent on the machine and a case must never
# read or delete somebody's lease.

import importlib.util
import json
import os
import subprocess
import sys
import time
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


@pytest.mark.title("有人持有手机租约时第二个人拿不到")
@pytest.mark.description(
    "前置：真机手机上 A 已拿到 `phone` 租约。期望：B 的 acquire 返回 3（忙），锁文件里记的是 A 的"
    "owner 和 purpose，锁没有被 B 覆盖。"
    "失败会怎样：两个 agent 同时驱动同一台真机，一个 run 的结论记在另一个 run 的名下。")
def test_second_acquire_is_busy(lease):
    assert lease.acquire("phone", "agent-a", "device gate", 3600) == 0
    assert lease.acquire("phone", "agent-b", "device gate", 3600) == 3
    holder = lease._read(lease._lock_path("phone")[0])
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
    "前置：A 的手机租约已经过期（ttl 为负）。期望：B 的 acquire 返回 0，锁里记的是 B。"
    "失败会怎样：一个死掉的 agent 永久占住设备，后来的人只能手工删锁文件。")
def test_expired_lease_is_taken_over(lease):
    assert lease.acquire("phone", "agent-a", "crashed run", -1) == 0
    assert lease.acquire("phone", "agent-b", "device gate", 3600) == 0
    assert lease._read(lease._lock_path("phone")[0])["owner"] == "agent-b"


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


@pytest.mark.title("真机手机被占时 iPad 和 AVD 仍可独立加锁")
@pytest.mark.description(
    "前置：A 持有 `phone` 租约。期望：B 拿 `ipad` 与 `avd` 返回 0，拿 `phone` 返回 3。"
    "失败会怎样：一把全局设备锁让性能分析独占手机时别人连 iPad 和 AVD 都不能用。")
def test_device_targets_are_independent(lease):
    assert lease.acquire("phone", "agent-a", "performance capture", 3600) == 0
    assert lease.acquire("ipad", "agent-b", "ipad UI", 3600) == 0
    assert lease.acquire("avd", "agent-b", "AVD bench", 3600) == 0
    assert lease.acquire("phone", "agent-b", "device gate", 3600) == 3


@pytest.mark.title("多资源加锁遇到占用会退回已拿到的锁")
@pytest.mark.description(
    "前置：A 持有 `phone` 租约。期望：B 一次拿 `phone` 与 `ipad` 返回 3，且 `ipad` 没被 B 留下。"
    "失败会怎样：真机门禁在手机上失败却把 iPad 锁也扣下，其他线程只能手工清锁。")
def test_acquire_many_rolls_back_on_busy(lease):
    assert lease.acquire("phone", "agent-a", "performance capture", 3600) == 0
    assert lease.acquire_many(["phone", "ipad"], "agent-b", "device gate", 3600) == 3
    assert lease.status("ipad") == 0
    assert lease._read(lease._lock_path("phone")[0])["owner"] == "agent-a"


@pytest.mark.title("一次拿两台真机并一起释放")
@pytest.mark.description(
    "前置：没有租约。期望：`acquire_many([\"phone\", \"ipad\"])` 后两把锁都在，`release_many` 后"
    "两把都空闲。失败会怎样：真机门禁只锁手机不锁 iPad，两端测试会被另一次运行打断。")
def test_acquire_and_release_many(lease):
    assert lease.acquire_many(["phone", "ipad"], "agent-a", "device gate", 3600) == 0
    assert lease.status("phone") == 3
    assert lease.status("ipad") == 3
    assert lease.release_many(["phone", "ipad"], "agent-a") == 0
    assert lease.status("phone") == 0
    assert lease.status("ipad") == 0


@pytest.mark.title("子进程不重复加锁，退出后外层仍持有")
@pytest.mark.description(
    "前置：gate 已持有 `phone` 租约并把 `DSIPAD_LEASES=phone` 传给子脚本。期望：子脚本再调用"
    "`leases.hold([\"phone\"])` 不报忙、也不提前释放；外层退出后 `phone` 才空闲。"
    "失败会怎样：门禁调用 device_ui.py 时被自己持有的锁挡住，真机测试根本跑不起来。")
def test_nested_hold_skips_ancestor_lease(lease, monkeypatch):
    import leases
    monkeypatch.setattr(leases, "_API", lease)
    monkeypatch.setenv(leases.HELD_ENV, "")
    monkeypatch.setenv(leases.OWNER_ENV, "")
    with leases.hold(["phone"], "gate --level device"):
        assert lease.status("phone") == 3
        with leases.hold(["phone"], "device_ui.py"):
            assert lease.status("phone") == 3
        assert lease.status("phone") == 3
    assert lease.status("phone") == 0


@pytest.mark.title("租约被占用时 hold 明确报忙")
@pytest.mark.description(
    "前置：A 持有 `phone` 租约。期望：B 的 `leases.hold([\"phone\"])` 抛出 `leases.Busy`，"
    "手机锁仍属于 A。失败会怎样：B 不报忙就继续驱动手机，两次测试互相覆盖设备状态。")
def test_hold_raises_busy(lease, monkeypatch):
    import leases
    monkeypatch.setattr(leases, "_API", lease)
    monkeypatch.setenv(leases.HELD_ENV, "")
    monkeypatch.setenv(leases.OWNER_ENV, "")
    assert lease.acquire("phone", "agent-a", "performance capture", 3600) == 0
    with pytest.raises(leases.Busy):
        with leases.hold(["phone"], "device_ui.py"):
            pass
    assert lease._read(lease._lock_path("phone")[0])["owner"] == "agent-a"


def _write_busy_lock(tmp_path, resource):
    locks = tmp_path / "dsipad-locks"
    locks.mkdir(parents=True, exist_ok=True)
    holder = {
        "resource": resource, "owner": "agent-a", "purpose": "busy test",
        "worktree": str(tmp_path), "target": None, "pid": 1,
        "acquired": "2026-01-01T00:00:00+00:00", "expires_epoch": time.time() + 3600,
    }
    (locks / ("%s.lock" % resource)).write_text(json.dumps(holder), encoding="utf-8")
    env = dict(os.environ)
    env.update({"TEMP": str(tmp_path), "TMP": str(tmp_path), "TMPDIR": str(tmp_path)})
    env.pop("DSIPAD_LEASES", None)
    env.pop("DSIPAD_LEASE_OWNER", None)
    return env


@pytest.mark.title("手机被占时 device_ui 直接退出 3 不碰设备")
@pytest.mark.description(
    "前置：临时锁目录里 `phone.lock` 由别人持有。期望：单独运行 `test/device_ui.py` 返回 3，"
    "输出里报 busy，不去探测或安装手机。"
    "失败会怎样：真机 UI 脚本没有自动加锁，两个 agent 同时装包跑用例。")
def test_device_ui_exits_busy_before_touching_phone(tmp_path):
    env = _write_busy_lock(tmp_path, "phone")
    r = subprocess.run([sys.executable, str(ROOT / "test" / "device_ui.py")],
                       capture_output=True, text=True, env=env, timeout=30)
    assert r.returncode == 3
    assert "busy" in (r.stdout + r.stderr).lower()


@pytest.mark.title("iPad 被占时 ipad 脚本直接退出 3 不连设备")
@pytest.mark.description(
    "前置：临时锁目录里 `ipad.lock` 由别人持有。期望：单独运行 `scripts/ipad.py status` 返回 3，"
    "输出里报 busy，不发起 ssh。"
    "失败会怎样：一个线程看日志时另一个线程正在装包或跑 iPad UI，设备状态被互相打断。")
def test_ipad_script_exits_busy_before_ssh(tmp_path):
    env = _write_busy_lock(tmp_path, "ipad")
    r = subprocess.run([sys.executable, str(ROOT / "scripts" / "ipad.py"), "status"],
                       capture_output=True, text=True, env=env, timeout=30)
    assert r.returncode == 3
    assert "busy" in (r.stdout + r.stderr).lower()


@pytest.mark.title("手工用 lease.py run 包住的子脚本不再撞上父锁")
@pytest.mark.description(
    "前置：用 `lease.py run --resource phone` 包住一个自己也会 `leases.hold([\"phone\"])` 的子脚本。"
    "期望：子进程的 `DSIPAD_LEASES` 含 `phone`，嵌套 hold 不报忙，整条命令返回 0，结束后锁释放。"
    "失败会怎样：照技能说明手工加锁包住 gate 或 device_ui.py 时，子进程撞上自己的父锁直接退出 3。")
def test_run_exports_held_leases_to_the_child(tmp_path):
    child = tmp_path / "child.py"
    child.write_text(
        "import sys\n"
        "sys.path.insert(0, sys.argv[1])\n"
        "import leases\n"
        "assert 'phone' in leases.held(), leases.held()\n"
        "with leases.hold(['phone'], 'child'):\n"
        "    print('nested-ok')\n",
        encoding="utf-8")
    env = dict(os.environ)
    env.update({"TEMP": str(tmp_path), "TMP": str(tmp_path), "TMPDIR": str(tmp_path)})
    env.pop("DSIPAD_LEASES", None)
    env.pop("DSIPAD_LEASE_OWNER", None)
    r = subprocess.run([sys.executable, str(LEASE), "run", "--resource", "phone",
                        "--owner", "agent-a", "--purpose", "wrapper", "--ttl", "60",
                        "--", sys.executable, str(child), str(ROOT / "test")],
                       capture_output=True, text=True, env=env, timeout=30)
    assert r.returncode == 0, r.stdout + r.stderr
    assert "nested-ok" in r.stdout
    assert not (tmp_path / "dsipad-locks" / "phone.lock").exists()

