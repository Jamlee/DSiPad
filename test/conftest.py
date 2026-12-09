"""Pytest metadata and one JSONL writer.

The runner already knows the status and duration; this file only adds what JUnit XML cannot carry:
which behaviour a case mounts to, which layer it ran in, and why it skipped. Every case is written
once, as one line, into `out/test-results/pytest.jsonl`; `testresults.merge()` folds it into
`merged.json`.

Markers supply what a bare status line cannot carry: `epic`, `feature`, `story`, `suite`, `title`,
`description`, `behavior`, `parent_suite`, `scenario`, `layer`. A marker carries the same string a
person wrote before, so `behaviors.json` keeps working without a translation table.
"""

import json
import re
from pathlib import Path

import pytest

import testresults

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "out" / "test-results"

BUCKETS = {
    "test_device": "设备 · 真机检查（large）",
    "test_emulator": "设备 · 模拟器检查（medium）",
    "test_apk": "构建产物 · 包检查（medium）",
    "test_contract": "契约 · 跨端一致性（small）",
    "test_ipad_small": "单元 · 纯计算（small）",
    "test_fakeipad": "环回 · 守护进程收包（medium）",
    "test_uipad": "模拟手柄 · uinput（medium）",
}

LAYER_OF = {
    "单元 · 纯计算（small）": "unit",
    "契约 · 跨端一致性（small）": "contract",
    "测试工具 · 自点口子（small）": "contract",
    "测试工具 · 报告（small）": "contract",
    "环回 · 守护进程收包（medium）": "loopback",
    "环回 · 弱网（medium）": "loopback",
    "环回 · 异常与并发（medium）": "loopback",
    "环回 · 探针应答（medium）": "loopback",
    "BDD · 单机（small）": "bdd-single",
    "BDD · 模块（medium）": "bdd-module",
    "BDD · 跨端（medium）": "bdd-cross",
    "设备 · 模拟器检查（medium）": "device-emulator",
    "模拟手柄 · uinput（medium）": "device-emulator",
    "设备 · 真机检查（large）": "device-real",
    "构建产物 · 包检查（medium）": "build",
}


def layer_for(bucket):
    if bucket in LAYER_OF:
        return LAYER_OF[bucket]
    if bucket and bucket.startswith("BDD · 单机"):
        return "bdd-single"
    if bucket and bucket.startswith("BDD · 跨端"):
        return "bdd-cross"
    return "unit"


def pytest_configure(config):
    for name in ("epic", "feature", "story", "suite", "title", "description",
                 "behavior", "parent_suite", "sub_suite", "scenario", "layer", "parameter"):
        config.addinivalue_line("markers", "%s(value): result metadata" % name)
    config.addinivalue_line("markers", "small: one machine settles the verdict")
    config.addinivalue_line("markers", "medium: needs the phone too")
    config.addinivalue_line("markers", "phone: drives the phone's own screen")
    # What a case needs, said as where it may run. `avd` is a case whose verdict comes from the
    # app's own probe or from the screen's texts, so an emulator settles it as well as a handset
    # does; `bench` needs a rootable kernel, which only the pad bench on an AVD provides; `real`
    # needs the LAN itself — the scan fires 254 UDP broadcasts and an emulator's NAT drops them.
    config.addinivalue_line("markers", "avd: an emulator settles this as well as a handset")
    config.addinivalue_line("markers", "bench: needs `android/simpad`, so a rootable AVD")
    config.addinivalue_line("markers", "real: needs a handset on the LAN; an emulator cannot")


def _values(item, name):
    out = []
    for marker in item.iter_markers(name):
        for value in marker.args:
            if isinstance(value, str) and value.strip():
                out.append(value.strip())
    return out


def _first(item, name, default=""):
    values = _values(item, name)
    return values[0] if values else default


def _skip_reason(report):
    text = str(getattr(report, "longrepr", "") or "")
    text = re.sub(r"^(?:Skipped|skipped):\s*", "", text).strip()
    return text.splitlines()[0][:500] if text else "no reason recorded"


def _error(report):
    text = str(getattr(report, "longrepr", "") or "")
    return text.strip()[:4000] if text.strip() else None


def _write(item, report):
    if getattr(item, "_ds4ipad_written", False):
        return
    item._ds4ipad_written = True
    bucket = getattr(item, "_ds4ipad_bucket", "") or _first(item, "parent_suite")
    mounts = list(getattr(item, "_ds4ipad_mounts", []) or [])
    for name in ("epic", "feature", "story", "suite", "sub_suite"):
        mounts.extend(_values(item, name))
    if bucket and not mounts:
        mounts.append(bucket)
    explicit = _values(item, "behavior")
    layer = _first(item, "layer") or layer_for(bucket)
    title = _first(item, "title", item.name)
    description = _first(item, "description")
    labels = {}
    # parent_suite 不进 labels：它是模块级的桶，只用来推 layer，不是这条用例自己声明的归属。
    # 写进去会让一份记录同时挂到两个套件名下，按 labels 统计的人和按 behaviors 统计的人
    # 会得到两个数（LOOP-01 16 条还是 25 条），然后各说各话。
    for name in ("epic", "feature", "story", "suite", "sub_suite"):
        vals = _values(item, name)
        if vals:
            labels[name] = vals
    case_id = testresults.case_id_for(item.nodeid)
    status = "failed" if report.failed else "skipped" if report.skipped else "passed"
    row = testresults.record(
        case_id, item.name, status=status, duration_ms=int(report.duration * 1000),
        layer=layer, mounts=mounts, behaviors=explicit,
        scenarios=_values(item, "scenario"),
        skip_reason=_skip_reason(report) if report.skipped else None,
        error=_error(report) if report.failed else None,
        title=title, description=description, source="pytest", labels=labels,
    )
    with (OUT / "pytest.jsonl").open("a", encoding="utf-8") as fh:
        fh.write(json.dumps(row, ensure_ascii=False) + "\n")


@pytest.hookimpl(tryfirst=True)
def pytest_runtest_setup(item):
    module = item.module.__name__.rsplit(".", 1)[-1]
    bucket = BUCKETS.get(module, "")
    item._ds4ipad_bucket = bucket
    item._ds4ipad_mounts = [module] if module else []
    if bucket:
        item.add_marker(pytest.mark.parent_suite(bucket))
        item.add_marker(pytest.mark.layer(layer_for(bucket)))


@pytest.hookimpl(hookwrapper=True)
def pytest_runtest_makereport(item, call):
    outcome = yield
    report = outcome.get_result()
    if report.when == "call":
        _write(item, report)
    elif report.when == "setup" and (report.skipped or report.failed):
        _write(item, report)
    elif report.when == "teardown" and not getattr(item, "_ds4ipad_written", False):
        _write(item, report)
