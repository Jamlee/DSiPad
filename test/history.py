"""Keep every run's result, so a case's history can be read back.

`merged.json` answers "what happened this run". Flakiness and "this assertion has never
failed" need the whole series, and a series cannot live in one file: each gate run wipes
`out/test-results`. So every run is appended to one SQLite database outside the repo
(`history.dir` in `AGENTS.local.md`, never committed), with the raw JSON kept beside it.

    python test/history.py --record     # append the current merged.json
    python test/history.py --report     # read the series back

Recording never fails the gate: a full disk or a locked database is a warning, not a verdict.
"""

import json
import os
import sqlite3
import statistics
import subprocess
import sys
import time
from pathlib import Path

import localenv
import testresults

ROOT = Path(__file__).resolve().parent.parent
SCHEMA = """
CREATE TABLE IF NOT EXISTS runs (
  id TEXT PRIMARY KEY, at TEXT, level TEXT, records INTEGER, problems INTEGER,
  commit_sha TEXT, spec_hash TEXT);
CREATE TABLE IF NOT EXISTS cases (
  run_id TEXT, case_id TEXT, name TEXT, layer TEXT, status TEXT,
  duration_ms INTEGER, skip_reason TEXT, mounts TEXT);
CREATE INDEX IF NOT EXISTS cases_by_case ON cases (case_id);
CREATE INDEX IF NOT EXISTS cases_by_run ON cases (run_id);
"""


def archive_dir():
    """Where history lives, or None when this machine has not configured it."""
    cfg = localenv.load()
    raw = (cfg.get("history") or {}).get("dir") or os.environ.get("DSIPAD_HISTORY") or ""
    return Path(raw) if raw else None


def connect(path):
    path.parent.mkdir(parents=True, exist_ok=True)
    conn = sqlite3.connect(str(path))
    conn.executescript(SCHEMA)
    return conn


def _head():
    """Short commit the run was made on, so two runs can be told apart by code, not by clock."""
    try:
        out = subprocess.run(["git", "rev-parse", "--short", "HEAD"], cwd=str(ROOT),
                             capture_output=True, text=True, timeout=5)
        return out.stdout.strip() if out.returncode == 0 else ""
    except (OSError, subprocess.SubprocessError):
        return ""


def record(merged=None, level="", at=""):
    """Append one run. Returns the run id, or "" when there is nowhere to put it."""
    where = archive_dir()
    if where is None:
        return ""
    merged = Path(merged) if merged else testresults.MERGED
    body = json.loads(merged.read_text(encoding="utf-8"))
    rows = body.get("records") or []
    level = level or body.get("level") or "unknown"
    at = body.get("started_at") or at or time.strftime("%Y-%m-%dT%H:%M:%S")
    commit = _head()
    run_id = time.strftime("%Y%m%dT%H%M%S") + "-" + level
    (where / "runs").mkdir(parents=True, exist_ok=True)
    (where / "runs" / (run_id + ".json")).write_text(
        json.dumps(body, ensure_ascii=False), encoding="utf-8")
    conn = connect(where / "dsipad.db")
    with conn:
        conn.execute("INSERT OR REPLACE INTO runs VALUES (?,?,?,?,?,?,?)",
                     (run_id, at, level, len(rows), len(body.get("problems") or []), commit,
                      body.get("spec_hash") or ""))
        conn.executemany(
            "INSERT INTO cases VALUES (?,?,?,?,?,?,?,?)",
            [(run_id, r.get("case_id") or r.get("id"), r.get("name") or "",
              r.get("layer") or "", r.get("status") or "pending",
              int(r.get("duration_ms") or 0), r.get("skip_reason") or "",
              json.dumps(r.get("mounts") or [], ensure_ascii=False)) for r in rows])
    conn.close()
    return run_id


def _runs(conn):
    return conn.execute(
        "SELECT id, at, level, records, commit_sha FROM runs ORDER BY id").fetchall()


def report(conn=None, min_runs=3):
    """Print what only a series can show: flips, dead assertions, skip clusters, slow cases."""
    where = archive_dir()
    if where is None:
        print("history.dir 没配（AGENTS.local.md），没有历史可读")
        return 1
    conn = conn or connect(where / "dsipad.db")
    runs = _runs(conn)
    if not runs:
        print("还没有任何一轮记录")
        return 1
    print("轮次 %d，最近一轮 %s（%s，%d 条，%s）" % (
        len(runs), runs[-1][0], runs[-1][2], runs[-1][3], runs[-1][4] or "无提交"))

    flips = conn.execute(
        "SELECT case_id, COUNT(DISTINCT run_id) n, COUNT(DISTINCT status) s,"
        " GROUP_CONCAT(DISTINCT status) FROM cases GROUP BY case_id"
        " HAVING s > 1 ORDER BY s DESC, n DESC").fetchall()
    print("\n状态翻转过（同一 case_id 在不同轮次给出不同结论）：%d 条" % len(flips))
    for case_id, n, s, kinds in flips[:15]:
        print("  %-52s %d 轮 / %d 种：%s" % (case_id[:52], n, s, kinds))

    dead = conn.execute(
        "SELECT case_id, COUNT(DISTINCT run_id) n FROM cases WHERE status = 'passed'"
        " GROUP BY case_id HAVING n >= ? ORDER BY n DESC", (min_runs,)).fetchall()
    total_passed = {c: n for c, n in dead}
    ever_failed = {r[0] for r in conn.execute(
        "SELECT DISTINCT case_id FROM cases WHERE status = 'failed'")}
    quiet = [(c, n) for c, n in total_passed.items() if c and c not in ever_failed]
    print("\n只在通过、从未失败过：%d 条（≥%d 轮才有意义；不是罪证，是抽查名单）"
          % (len(quiet), min_runs))
    if not quiet:
        print("  轮次不够：现有 %d 轮，攒到 %d 轮再看" % (len(runs), min_runs))
    for case_id, n in quiet[:10]:
        print("  %-52s %d 轮全过" % (case_id[:52], n))

    skips = conn.execute(
        "SELECT skip_reason, COUNT(*) c, COUNT(DISTINCT case_id) k FROM cases"
        " WHERE status = 'skipped' GROUP BY skip_reason ORDER BY c DESC").fetchall()
    print("\n跳过原因聚类：%d 类" % len(skips))
    for reason, c, k in skips[:10]:
        print("  %3d 次 / %2d 条用例：%s" % (c, k, (reason or "（没写原因）")[:80]))

    latest = runs[-1][0]
    slow = conn.execute(
        "SELECT case_id, layer, duration_ms FROM cases WHERE run_id = ? AND status = 'passed'"
        " AND duration_ms >= 200", (latest,)).fetchall()
    by_layer = {}
    for case_id, layer, ms in slow:
        by_layer.setdefault(layer, []).append((case_id, ms))
    print("\n耗时离群（最近一轮，同层中位数 3 倍以上且 ≥200 ms）：")
    shown = 0
    for layer, items in sorted(by_layer.items()):
        if len(items) < 5:
            continue
        mid = statistics.median([ms for _, ms in items])
        for case_id, ms in sorted(items, key=lambda x: -x[1]):
            if mid > 0 and ms >= 3 * mid:
                print("  %-40s %-12s %6d ms（中位 %d）" % (case_id[:40], layer, ms, mid))
                shown += 1
    if not shown:
        print("  无")
    conn.close()
    return 0


def main(argv):
    if "--record" in argv:
        run_id = record()
        print("记下 %s" % run_id if run_id else "history.dir 没配，没记")
        return 0
    return report()


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))