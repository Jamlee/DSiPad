"""The one result model every suite writes, and the only file the page reads.

A runner writes JSON Lines in `test-results/v1` shape; `merge()` folds those files into
`out/test-results/merged.json`. The page, the gate and the behaviour ledger read that one
file. JUnit XML is an input only where a runner cannot write JSON itself (Android instrumentation);
it is converted here once.

Fields are deliberately small. A field exists only when a reader makes a decision with it:
`status`/`duration_ms` for the verdict, `layer` for the scope line, `mounts`/`behaviors` for the
behaviour ledger, `skip_reason` so a skip cannot masquerade as a pass. Attachments live beside the
records under `artifacts/<id>/`, not inside the JSON.
"""

import datetime
import json
import re
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "out" / "test-results"
MERGED = OUT / "merged.json"
SCHEMA_VERSION = 1

STATUSES = ("passed", "failed", "skipped", "pending")
LAYERS = (
    "unit", "contract", "loopback", "bdd-single", "bdd-module", "bdd-cross",
    "device-emulator", "device-real", "build", "ui", "ui-ipad",
)


def record(case_id, name, status="passed", duration_ms=0, layer="unit", mounts=None,
           behaviors=None, scenarios=None, skip_reason=None, attempt=1, error=None,
           title=None, description=None, source="pytest", labels=None):
    """Build one record. `case_id` is stable across runs; `id` names this execution."""
    case_id = str(case_id)
    return {
        "id": "%s#%d" % (case_id, int(attempt)),
        "case_id": case_id,
        "name": str(name or case_id),
        "title": str(title or name or case_id),
        "description": str(description or ""),
        "status": status if status in STATUSES else "failed",
        "duration_ms": int(max(0, duration_ms or 0)),
        "layer": layer if layer in LAYERS else "unit",
        "mounts": [str(x) for x in (mounts or []) if str(x).strip()],
        "labels": {str(k): [str(x) for x in (v or []) if str(x).strip()]
                   for k, v in (labels or {}).items()},
        "behaviors": [str(x) for x in (behaviors or []) if str(x).strip()],
        "scenarios": [str(x) for x in (scenarios or []) if str(x).strip()],
        "skip_reason": (str(skip_reason).strip() if skip_reason else None),
        "attempt": int(attempt or 1),
        "error": (str(error).strip()[:4000] if error else None),
        "source": source,
    }


def write_jsonl(path, rows):
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8") as fh:
        for row in rows:
            fh.write(json.dumps(row, ensure_ascii=False) + "\n")
    return path


def read_jsonl(path):
    rows = []
    p = Path(path)
    if not p.exists():
        return rows
    for line in p.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line:
            continue
        try:
            rows.append(json.loads(line))
        except ValueError:
            continue
    return rows


def _registry(path=None):
    p = Path(path) if path else (ROOT / "test" / "behaviors.json")
    return json.loads(p.read_text(encoding="utf-8"))


def resolve_behaviors(rows, registry=None):
    """Map a case's mount values to declared behaviour ids.

    A case carries the values it was annotated with (`epic`, `feature`, `story`, `sub_suite`);
    the registry decides which behaviour owns them. An explicit `behavior` label wins.
    """
    reg = registry if registry is not None else _registry()
    by_key = {}
    for b in reg.get("behaviors") or []:
        for key in b.get("keys") or []:
            by_key.setdefault(key, []).append(b["id"])
    known = {b["id"] for b in reg.get("behaviors") or []}
    for row in rows:
        ids = list(row.get("behaviors") or [])
        for value in row.get("mounts") or []:
            if value in known:
                ids.append(value)
            ids.extend(by_key.get(value, []))
        row["behaviors"] = sorted(set(ids))
    return rows


def validate(rows, registry=None):
    """Return a list of human-readable problems; empty means the file is usable."""
    reg = registry if registry is not None else _registry()
    known = {b["id"] for b in reg.get("behaviors") or []}
    problems, seen = [], set()
    for i, row in enumerate(rows):
        where = row.get("case_id") or row.get("id") or "#%d" % i
        for field in ("id", "case_id", "name", "status", "duration_ms", "layer",
                      "mounts", "behaviors", "scenarios", "attempt"):
            if field not in row:
                problems.append("%s: 缺字段 %s" % (where, field))
        if row.get("status") not in STATUSES:
            problems.append("%s: 状态 %r 不在 %s" % (where, row.get("status"), STATUSES))
        if row.get("layer") not in LAYERS:
            problems.append("%s: layer %r 不在 %s" % (where, row.get("layer"), LAYERS))
        if row.get("status") == "skipped" and not (row.get("skip_reason") or "").strip():
            problems.append("%s: skipped 没写 skip_reason" % where)
        # 报告的唯一读者是"看结果的人"：一条没有说明的用例红了，他只知道一个名字。
        # 这条查的是写进结果里的 description，不是源码里的注解——两者会漂，漂了就是假绿。
        if not (row.get("description") or "").strip():
            problems.append("%s: 没写说明（description 为空）" % where)
        rid = row.get("id")
        if rid in seen:
            problems.append("%s: id 重复" % where)
        seen.add(rid)
        for bid in row.get("behaviors") or []:
            if bid not in known:
                problems.append("%s: 套件 %r 不在 behaviors.json" % (where, bid))
    return problems


def merge(out_dir=None, registry=None, strict=True, level=""):
    """Read every writer's file, resolve mounts, validate, and publish `merged.json`."""
    out_dir = Path(out_dir) if out_dir else OUT
    out_dir.mkdir(parents=True, exist_ok=True)
    reg = registry if registry is not None else _registry()
    started = datetime.datetime.now().astimezone().isoformat(timespec="seconds")
    rows = []
    for f in sorted(out_dir.glob("*.jsonl")):
        rows.extend(read_jsonl(f))
    for f in sorted(out_dir.glob("*.json")):
        if f.name == "merged.json":
            continue
        try:
            body = json.loads(f.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            continue
        if isinstance(body, list):
            rows.extend(body)
        elif isinstance(body, dict) and isinstance(body.get("records"), list):
            rows.extend(body["records"])
    rows = [r for r in rows if isinstance(r, dict)]
    resolve_behaviors(rows, registry)
    problems = validate(rows, registry)
    # A result file without the registry's hash cannot say which declaration it was measured
    # against: the ledger can be edited after the run and the file still looks green.
    payload = {
        "schema_version": SCHEMA_VERSION,
        "spec_hash": (reg or {}).get("spec_hash") or "",
        "level": level,
        "started_at": started,
        "records": rows,
        "problems": problems,
    }
    MERGED.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    if strict and problems:
        raise ValueError("结果文件有 %d 个问题：\n%s" % (len(problems), "\n".join(problems[:20])))
    return payload


def read_merged(path=None):
    p = Path(path) if path else MERGED
    if not p.exists():
        return []
    try:
        body = json.loads(p.read_text(encoding="utf-8"))
    except ValueError:
        return []
    return body.get("records") or []


def case_id_for(nodeid):
    """Stable id from a pytest node id: path/to/test_x.py::Class::test[param] -> test_x.py::Class::test[param]."""
    text = str(nodeid).replace("\\", "/")
    parts = text.split("::")
    parts[0] = parts[0].rsplit("/", 1)[-1]
    return re.sub(r"\s+", " ", "::".join(parts)).strip()


def write_junit(rows, path=None, ledger=None, level=""):
    """Publish the merged rows as JUnit XML — the shape CI and every IDE already read.

    Three states must stay distinguishable, because "not run" and "failed" lead to opposite
    decisions: a case that could not run is `<skipped message=...>`, a case that ran and failed is
    `<failure>`, and a declared suite with no case at all is a `<skipped>` carrying `NOT_RUN` in a
    suite of its own. Nothing becomes a green testcase, so no reader can count 457 green ticks
    where 46 of them never opened a socket.
    """
    path = Path(path) if path else (OUT / "junit.xml")
    path.parent.mkdir(parents=True, exist_ok=True)
    by_layer = {}
    for row in rows:
        by_layer.setdefault(row.get("layer") or "unknown", []).append(row)
    suites = ET.Element("testsuites", {"name": "DSiPad", "level": str(level or "")})
    for layer in sorted(by_layer):
        mine = by_layer[layer]
        suite = ET.SubElement(suites, "testsuite", {
            "name": layer,
            "tests": str(len(mine)),
            "failures": str(sum(1 for r in mine if r.get("status") == "failed")),
            "skipped": str(sum(1 for r in mine if r.get("status") != "passed")),
            "time": "%.3f" % (sum(r.get("duration_ms") or 0 for r in mine) / 1000.0),
        })
        for row in mine:
            case = ET.SubElement(suite, "testcase", {
                "classname": "%s.%s" % (layer, row.get("case_id") or ""),
                "name": row.get("name") or row.get("case_id") or "",
                "time": "%.3f" % ((row.get("duration_ms") or 0) / 1000.0),
            })
            description = ET.SubElement(case, "properties")
            ET.SubElement(description, "property",
                          {"name": "description", "value": (row.get("description") or "")[:1000]})
            status = row.get("status")
            if status == "failed":
                ET.SubElement(case, "failure", {"message": row.get("error") or "failed"}).text = \
                    row.get("error") or ""
            elif status == "passed":
                pass
            else:
                ET.SubElement(case, "skipped", {
                    "message": row.get("skip_reason") or ("NOT_RUN" if status == "pending" else "skipped")})
    not_run = [r for r in (ledger or []) if not r.get("n")]
    if not_run:
        suite = ET.SubElement(suites, "testsuite", {
            "name": "未执行", "tests": str(len(not_run)),
            "failures": "0", "skipped": str(len(not_run)), "time": "0.000",
        })
        for r in not_run:
            why = "NOT_RUN: 本阶段未执行（stage %s）" % (r.get("stage") or "?") \
                if r.get("state") == "scope" else "NOT_RUN: 还没有用例"
            ET.SubElement(ET.SubElement(suite, "testcase", {
                "classname": "behaviour.%s" % r["id"], "name": "%s %s" % (r["id"], r.get("name", "")),
                "time": "0.000"}), "skipped", {"message": why})
    ET.ElementTree(suites).write(path, encoding="utf-8", xml_declaration=True)
    return path


if __name__ == "__main__":
    payload = merge(strict=False)
    print("%d records -> %s" % (len(payload["records"]), MERGED))
    for problem in payload["problems"][:20]:
        print("  " + problem)
