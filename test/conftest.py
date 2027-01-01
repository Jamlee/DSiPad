"""Pytest metadata and one JSONL writer.

The runner already knows the status and duration; this file only adds what JUnit XML cannot carry:
which behaviour a case mounts to, which layer it ran in, and why it skipped. Every case is written
once, as one line, into `out/test-results/pytest-<run>.jsonl`; `testresults.merge()` folds it into
`merged.json`.

Markers supply what a bare status line cannot carry: `epic`, `feature`, `story`, `suite`, `title`,
`description`, `behavior`, `parent_suite`, `scenario`, `layer`. A marker carries the same string a
person wrote before, so the report needs no translation table.
"""

import json
import os
import re
import sys
from pathlib import Path

import pytest

import testresults

ROOT = Path(__file__).resolve().parent.parent
# `bdd/paddev.py` is imported as a top-level module by the step files, so the directory they live
# in has to be on the path before the plugins below are imported.
sys.path.insert(0, str(Path(__file__).resolve().parent / "bdd"))

# A step definition is a pytest fixture, so a step module has to be registered as a plugin: importing
# it is not enough, and a module that is only imported is exactly how five bench scenarios ran with
# no definition at all. This is the top-level conftest (pytest 9 refuses `pytest_plugins` anywhere
# else), and `test/bdd/conftest.py` no longer imports these two, or every step would register twice.
pytest_plugins = ["bdd.steps.bench", "bdd.steps.mapping"]
OUT = ROOT / "out" / "test-results"
# The gate stamps its run into DSIPAD_RUN, so a pytest started by hand cannot append rows into the
# gate's file and be counted as a case the gate ran. A bare run writes pytest-manual.jsonl, which
# merge() ignores: two people looking at the same directory must not judge each other's half.
RUN_FILE = OUT / ("pytest-%s.jsonl" % (os.environ.get("DSIPAD_RUN") or "manual"))

BUCKETS = {
    "test_device": "设备 · 真机检查（large）",
    "test_apk": "构建产物 · 包检查（medium）",
    "test_deb": "构建产物 · iPad 包（medium）",
    "test_contract": "契约 · 跨端一致性（small）",
    "test_docs": "契约 · 跨端一致性（small）",
    "test_hook": "测试工具 · 自点口子（small）",
    "test_junit_xml": "测试工具 · 报告（small）",
    "test_pads_parse": "测试工具 · 台架解析（small）",
    "test_localenv": "测试工具 · 本机配置（small）",
    "test_deb_ar": "测试工具 · 包解析（small）",
    "test_apk_tools": "测试工具 · 构建工具解析（small）",
    "test_machost": "测试工具 · Mac 连接（small）",
    "test_parser_drift": "测试工具 · 解析器一致性（small）",
    "test_gen_helpers": "测试工具 · 生成物转义（small）",
    "test_testresults": "测试工具 · 用例编号（small）",
    "test_skills": "测试工具 · 技能（small）",
    "test_lease": "测试工具 · 资源租约（small）",
    "test_ipad_small": "单元 · 纯计算（small）",
    "test_fakeipad": "环回 · 守护进程收包（medium）",
    "test_uipad": "模拟手柄 · uinput（medium）",
}

LAYER_OF = {
    "单元 · 纯计算（small）": "unit",
    "契约 · 跨端一致性（small）": "contract",
    "测试工具 · 自点口子（small）": "contract",
    "测试工具 · 报告（small）": "contract",
    "测试工具 · 台架解析（small）": "contract",
    "测试工具 · 本机配置（small）": "contract",
    "测试工具 · 包解析（small）": "contract",
    "测试工具 · 构建工具解析（small）": "contract",
    "测试工具 · Mac 连接（small）": "contract",
    "测试工具 · 解析器一致性（small）": "contract",
    "测试工具 · 生成物转义（small）": "contract",
    "测试工具 · 用例编号（small）": "contract",
    "测试工具 · 技能（small）": "contract",
    "测试工具 · 资源租约（small）": "contract",
    "环回 · 守护进程收包（medium）": "loopback",
    "环回 · 弱网（medium）": "loopback",
    "环回 · 异常与并发（medium）": "loopback",
    "环回 · 探针应答（medium）": "loopback",
    "BDD · 单机（small）": "bdd-single",
    "BDD · 模块（medium）": "bdd-module",
    "BDD · 跨端（medium）": "bdd-cross",
    "模拟手柄 · uinput（medium）": "device-emulator",
    "设备 · 真机检查（large）": "device-real",
    "构建产物 · 包检查（medium）": "build",
    "构建产物 · iPad 包（medium）": "build",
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
    # A case about the package people download, as opposed to any package that builds. CI assembles
    # the debug APK and says so (`-m "not shipped"`), because that job has no keystore to sign with.
    config.addinivalue_line("markers", "shipped: judges out/DSiPad.apk as the release artefact")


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
    """The human half of a skipped report.

    pytest hands back a tuple repr — `('/path/test_x.py', 222, 'Skipped: ...')` — so the whole
    string reads like a stack frame. Pull out the sentence after `Skipped:`; a reader needs the
    reason the case did not run, not where the call happened to sit.
    """
    text = str(getattr(report, "longrepr", "") or "")
    hit = re.search(r"Skipped:\s*(.+?)(?:'\)?)?\s*$", text, re.S)
    body = (hit.group(1) if hit else text).strip()
    body = re.sub(r"^(?:Skipped|skipped):\s*", "", body).strip()
    return body.splitlines()[0][:500] if body else "no reason recorded"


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
    # 写进去会让一份记录同时挂到两个套件名下，按 labels 数人头的人会得到两个数
    # （LOOP-01 16 条还是 25 条），然后各说各话。
    for name in ("epic", "feature", "story", "suite", "sub_suite"):
        vals = _values(item, name)
        if vals:
            labels[name] = vals
    case_id = testresults.case_id_for(item.nodeid)
    # 跳过就是没跑，写进结果只能是失败：报告里留着 skipped 这个第三态，读的人还得判断它算不算
    # 通过，这正是原来那套机制难管的地方。环境不在该由 gate 开跑前拒绝，不该走到这里。
    if report.skipped:
        status = "failed"
        error = "case skipped, so nothing was verified: %s" % _skip_reason(report)
    elif report.failed:
        status, error = "failed", _error(report)
    else:
        status, error = "passed", None
    row = testresults.record(
        case_id, item.name, status=status, duration_ms=int(report.duration * 1000),
        layer=layer, mounts=mounts, behaviors=explicit,
        scenarios=_values(item, "scenario"),
        error=error,
        title=title, description=description, source="pytest", labels=labels,
    )
    OUT.mkdir(parents=True, exist_ok=True)
    with RUN_FILE.open("a", encoding="utf-8") as fh:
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


def pytest_addoption(parser):
    """`--fail-on-skip` makes a skipped case exit non-zero.

    The gate catches skips by reading the rows it writes, which works because it always reads them.
    A plain `pytest` run (a CI step, a person at a prompt) exits 0 with "13 skipped" instead, and that
    reads as green. Any runner that is not the gate passes this flag.
    """
    parser.addoption("--fail-on-skip", action="store_true", default=False,
                     help="a skipped case becomes a failure: it verified nothing")


@pytest.hookimpl(hookwrapper=True)
def pytest_runtest_makereport(item, call):
    outcome = yield
    report = outcome.get_result()
    if report.skipped and item.config.getoption("fail_on_skip"):
        report.outcome = "failed"
        report.longrepr = "skipped, so nothing was verified: %s" % _skip_reason(report)
    if report.when == "call":
        _write(item, report)
    elif report.when == "setup" and (report.skipped or report.failed):
        _write(item, report)
    elif report.when == "teardown" and not getattr(item, "_ds4ipad_written", False):
        _write(item, report)
