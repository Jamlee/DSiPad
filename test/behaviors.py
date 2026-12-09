"""Count cases per declared behaviour, from `test-results/merged.json`.

`test/behaviors.json` is the only place a behaviour is declared. A case joins one by carrying one
of the behaviour's `keys` in its mounts (`epic`, `feature`, `story`, `sub_suite`, module), or by
carrying an explicit `behavior` label equal to its id. Cases are never listed by name: a case added
under an existing key joins on its own, and a rename shows up as a stale key instead of a silent
drop.

Nothing here renders a page: the judgement is one block of console text, and
that block comes from `console()`. It is rebuilt every run and is not a source.
"""

import datetime
import hashlib
import json
from pathlib import Path

import testresults

ROOT = Path(__file__).resolve().parent.parent
RESULTS = testresults.MERGED
REGISTRY = ROOT / "test" / "behaviors.json"
PROTOCOL = ROOT / "protocol.json"

# A case joins by any of these label values; `behavior` wins when present.
JOIN_LABELS = ("epic", "feature", "story", "sub_suite")

STATUS_WORD = {"green": "有通过", "amber": "全部跳过", "red": "有失败", "gap": "未覆盖", "scope": "本阶段未执行"}
STAGE_RANK = {"pre-commit": 0, "pre-push": 1, "pre-release": 2}


def load(path=None):
    """Read the registry. A missing or broken file is an error, not an empty list."""
    p = Path(path) if path else REGISTRY
    return json.loads(p.read_text(encoding="utf-8"))


def spec_hash():
    """First 12 hex digits of the protocol file, recorded next to the list."""
    return hashlib.sha256(PROTOCOL.read_bytes()).hexdigest()[:12]


def class_of(full_name):
    """Test class a case belongs to, without inventing a label.

    JUnit gives `com.jamlee.ds4ipad.PadProtoTest#themeNameTrimmed`; pytest gives
    `test_phone_ui.py::test_...`. The class is the second-to-last segment, or the file name before
    the `::` / `#`. This is the last resort for grouping when story and sub_suite are both empty.
    """
    text = str(full_name or "").replace("\\", "/")
    if "::" in text:
        text = text.split("::", 1)[0]
    if "#" in text:
        text = text.split("#", 1)[0]
    parts = [p for p in text.split(".") if p]
    return parts[-1] if parts else ""


def read_cases(results=None):
    """One entry per merged record, with the values a case can join on."""
    if isinstance(results, list):
        rows = results
    else:
        rows = testresults.read_merged(results or RESULTS)
    cases = []
    for j in rows:
        labels = j.get("labels") or {}
        def first(name):
            values = labels.get(name) or []
            return values[0] if values else ""
        mounts = [str(x) for x in (j.get("mounts") or [])]
        ids = [str(x) for x in (j.get("behaviors") or [])]
        values = set(mounts) | set(ids)
        cases.append({
            "name": j.get("title") or j.get("name") or "",
            "status": j.get("status") or "unknown",
            "behavior": ids[0] if len(ids) == 1 else None,
            "values": values,
            "story": first("story") or ((j.get("scenarios") or [""])[0] if j.get("scenarios") else ""),
            "sub": first("sub_suite"),
            "suite": first("suite"),
            "feature": first("feature"),
            "cls": class_of(j.get("case_id") or j.get("id") or ""),
            "message": (j.get("error") or "").strip(),
            "trace": (j.get("error") or "").strip(),
            "ms": int(j.get("duration_ms") or 0),
            "start": 0,
        })
    return cases


def joins(behavior, case):
    """An explicit label is final; otherwise any shared key is enough."""
    if case["behavior"]:
        return case["behavior"] == behavior["id"]
    return bool(case["values"] & set(behavior.get("keys") or []))


def measure(registry=None, cases=None, stage=None):
    """Rows: how many cases each behaviour has, and the worst status among them.

    A behaviour marked with a later `stage` has no case in this run by design. It is reported as
    `scope` instead of `gap`, so a pre-commit page does not call a device-only behaviour untested.
    """
    reg = registry if registry is not None else load()
    cases = cases if cases is not None else read_cases()
    current = STAGE_RANK.get(stage, -1) if stage else -1
    rows = []
    for b in reg.get("behaviors") or []:
        mine = [c for c in cases if joins(b, c)]
        row = {
            "id": b["id"],
            "name": b["name"],
            "level": b.get("level", "P2"),
            "decision": b.get("decision", "test"),
            "why": b.get("why", ""),
            "until": b.get("until", ""),
            "stage": b.get("stage", ""),
            "n": len(mine),
            "ok": sum(1 for c in mine if c["status"] == "passed"),
            "skip": sum(1 for c in mine if c["status"] == "skipped"),
            "bad": sum(1 for c in mine if c["status"] not in ("passed", "skipped")),
        }
        deferred = (current >= 0 and row["stage"] and
                    STAGE_RANK.get(row["stage"], 0) > current)
        if row["bad"]:
            row["state"] = "red"
        elif deferred and not mine:
            row["state"] = "scope"
        elif row["ok"]:
            row["state"] = "green"
        elif row["skip"]:
            row["state"] = "amber"
        else:
            row["state"] = "gap"
        rows.append(row)
    return rows


def orphans(registry=None, cases=None):
    """Cases carrying a `behavior` label that names no declared behaviour."""
    reg = registry if registry is not None else load()
    cases = cases if cases is not None else read_cases()
    known = {b["id"] for b in reg.get("behaviors") or []}
    return [c["name"] for c in cases if c["behavior"] and c["behavior"] not in known]


def mapping(registry=None, cases=None):
    """Every case must land in exactly one behaviour; both misses are mapping bugs.

    None means the registry has a hole (a new label nobody declared); more than one means two
    behaviours share a key, and the same case is counted twice — coverage looks better than it is.
    """
    reg = registry if registry is not None else load()
    cases = cases if cases is not None else read_cases()
    none, many = [], []
    for c in cases:
        ids = [b["id"] for b in reg.get("behaviors") or [] if joins(b, c)]
        if not ids:
            none.append(c["name"])
        elif len(ids) > 1:
            many.append((c["name"], ids))
    return none, many


def chain(rows, registry=None):
    """The causal chain crossed with the risks that actually bit us, one cell at a time.

    A count answers "how many cases"; it cannot answer "where in the path from a button to a pixel
    is anything proven". Five links, four historical failure shapes, and every cell holds the suite
    that would catch it: `None` means nobody guards that pair, and a suite id whose cases are zero at
    this stage means it exists but has not run. Both are printed, so a full green stay cannot imply
    the whole path is covered.
    """
    reg = registry if registry is not None else load()
    meta = reg.get("chain") or {}
    links = meta.get("links") or []
    risks = meta.get("risks") or []
    cells = {(c["link"], c["risk"]): (c.get("suites") or [])
             for c in (meta.get("cells") or [])}
    have = {r["id"]: r for r in rows}
    grid = []
    for link in links:
        line = []
        for risk in risks:
            ids = cells.get((link["id"], risk["id"])) or []
            proved = [i for i in ids if have.get(i, {}).get("n")]
            declared = [i for i in ids if i in have and not have[i]["n"]]
            if proved:
                line.append("/".join(proved))
            elif declared:
                line.append("·" + declared[0])
            else:
                line.append("")
        grid.append(line)
    return links, risks, grid


def _wide(text):
    """Display width: a CJK glyph takes two columns, an ASCII one takes one."""
    return sum(2 if ord(ch) > 0x2E80 else 1 for ch in text)


def _pad(text, width):
    text = text if _wide(text) <= width else text[: max(1, width - 1)] + "…"
    return text + " " * max(0, width - _wide(text))


def chain_console(rows, registry=None):
    """The table as text lines. Empty cells are counted out loud; that number is the point."""
    links, risks, grid = chain(rows, registry)
    if not links or not risks:
        return []
    head = "   " + _pad("链路 \\ 风险", 16) + "".join(_pad(r["name"], 15) for r in risks)
    lines = ["", "== 因果链 ==", head.rstrip()]
    filled = total = 0
    for link, line in zip(links, grid):
        cells = ""
        for text in line:
            cells += _pad(text or "—", 15)
            total += 1
            if text:
                filled += 1
        lines.append("   " + _pad(link["name"], 16) + cells.rstrip())
    lines.append("   %d 格填了 %d 格（— 没人守，· 有套件但本阶段没跑）" % (total, filled))
    return lines


def summary(rows, today=None):
    """Count the ledger. `today` is `YYYY-MM-DD`; a blocked waiver past its date is a gap again.

    A `blocked` entry means "wanted to test it, something outside the repo stops us" and by itself
    never fails the gate. Without a date that promise is permanent: the same suite can say
    `blocked` for two years and every run still looks like it was decided. So `until` is required,
    and once the date passes the entry is counted with the uncovered ones — the waiver ran out.
    """
    today = today or datetime.date.today().isoformat()
    bad = sum(r["bad"] for r in rows)
    p0 = [r for r in rows if r["level"] == "P0"]
    gaps = [r for r in rows if r["state"] == "gap"]
    scope = [r for r in rows if r["state"] == "scope"]
    # decision: test = 要有用例; accept = 人决定不测; blocked = 想测但外部卡住（带到期日，过期即缺口）。
    # 第三种是本项目自定义的，不是通用做法。
    open_gaps = [r for r in gaps if r["decision"] == "test"]
    blocked = [r for r in gaps if r["decision"] == "blocked"]
    expired = [r for r in blocked if not r["until"] or r["until"] < today]
    open_gaps = open_gaps + expired
    # A suite whose cases all skipped is not "covered with skips": nothing about it was proven
    # this round. Calling that green is how "0 failed" turns into a false all-clear.
    unproven = [r for r in rows if r["n"] and not r["ok"]]
    unproven_all = [r for r in rows if not r["ok"]]
    if bad:
        word = "本阶段不可合并：有 %d 条用例失败" % bad
    elif open_gaps:
        word = "本阶段需补测：%d 个套件未覆盖" % len(open_gaps)
    elif unproven_all:
        word = "本阶段可以合并：%d 个套件未证明" % len(unproven_all)
    else:
        word = "本阶段可以合并"
    return {
        "word": word,
        "declared": len(rows),
        "covered": sum(1 for r in rows if r["ok"]),
        "bad": bad,
        "p0_ok": sum(1 for r in p0 if r["ok"]),
        "p0_n": len(p0),
        "p0_scope": sum(1 for r in p0 if r["state"] == "scope"),
        "p0_blocked": sum(1 for r in p0 if r["state"] == "gap" and r["decision"] == "blocked"),
        "gaps": gaps,
        "open_gaps": open_gaps,
        "blocked": blocked,
        "expired": expired,
        "scope": scope,
        "unproven": unproven,
    }


def summary_line(stage=None):
    """ASCII only: the page prints this line in a fixed-width slot."""
    try:
        rows = measure(stage=stage)
    except (OSError, ValueError, KeyError):
        return "registry unreadable"
    if not rows:
        return "0 declared"
    s = summary(rows)
    return ("%d declared / %d covered / %d failed / P0 %d of %d"
            % (s["declared"], s["covered"], s["bad"], s["p0_ok"], s["p0_n"]))


def _freshness():
    try:
        recorded = load().get("spec_hash") or "(missing)"
    except (OSError, ValueError):
        return "读不到清单"
    now = spec_hash()
    if recorded == now:
        return "协议哈希 %s，与清单一致" % now
    return "协议哈希 %s，清单记的是 %s —— 协议改过，重看一遍清单" % (now, recorded)


def console(registry=None, cases=None, stage=None):
    """The block gate.py prints. Short enough to read without scrolling."""
    reg = registry if registry is not None else load()
    cases = cases if cases is not None else read_cases()
    rows = measure(reg, cases, stage)
    s = summary(rows)
    lines = ["", "== 自动化测试 =="]
    if not rows:
        lines.append("   清单是空的：test/behaviors.json 还没写")
        return "\n".join(lines)
    for r in rows:
        name = r["name"] if len(r["name"]) <= 34 else r["name"][:33] + "…"
        lines.append("   %-3s %-34s %3d 条用例 | 过 %2d 跳 %2d 败 %2d | %s" % (
            r["level"], name, r["n"], r["ok"], r["skip"], r["bad"],
            STATUS_WORD[r["state"]]))
    lines.append("   P0 覆盖 %d/%d | 失败 %d | %s" % (s["p0_ok"], s["p0_n"], s["bad"], s["word"]))
    if s["p0_scope"]:
        lines.append("   P0 本阶段未执行 %d 个（%s）" % (
            s["p0_scope"], "、".join(r["id"] for r in s["scope"] if r["level"] == "P0")))
    for r in s["open_gaps"]:
        lines.append("   未覆盖：%s %s —— %s" % (r["id"], r["name"][:30], r["why"] or "没写原因"))
    for r in s.get("expired") or []:
        lines.append("   豁免过期：%s 的 blocked 到期日 %s 已过，按未覆盖算"
                     % (r["id"], r["until"] or "（没写）"))
    lines.extend(chain_console(rows, reg))
    none, many = mapping(reg, cases)
    if none or many:
        lines.append("   归不进去：%d 条没有任何套件接住，%d 条同时归了两个以上"
                     % (len(none), len(many)))
    return "\n".join(lines)
