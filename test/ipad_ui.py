"""The iPad's own UI: XCUITest on a simulator, built and run on the Mac.

Two things make this layer different from every other one. It is the only suite that clicks a real
control on the iPad build (the self-tap hook in `DsiPad.m` answers a verdict but never touches the
screen), and it needs Xcode, so it runs where Xcode lives — the Mac — not on this Windows box.

The cases are `ios/DsiPadUITests/DsiPadUITests.m`. They talk to the app the way a person does:
find a control by its `accessibilityIdentifier`, tap it, read what the screen says afterwards. The
table `CASES` below repeats the method names so that a deleted case cannot go green: a declared
case that never appears in the output is a failure, and a method that appears without a row fails
too. That rule is the same one `test_ipad_small.py` applies with its `EXPECTED` counts.

Exit codes: 0 every case passed, 1 something failed, 2 the environment is absent (no Mac, no
Xcode, no simulator) — nothing is written and the reason goes to stdout, which the gate reads as a
red step. A case that XCUITest itself reports as skipped becomes a failure: nothing was verified.
"""

import re
import subprocess
import sys
import tempfile
import time
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
sys.path.insert(0, str(HERE))

import leases  # noqa: E402
import machost  # noqa: E402
import testresults  # noqa: E402

LAYER = "ui-ipad"
SUITE = "iPad UI (XCUITest)"
METHODS = "DsiPadUITests"
REMOTE = "dsipad-ui"
CAP_S = 900

CASES = {
    "testGearOpensSettings": (
        "齿轮打开设置页",
        "Premise: the app has just launched on an iPad simulator and the top bar is on screen. "
        "Expectation: tapping the gear presents the settings sheet, and its language segment and "
        "clear button are visible. Consequence if it fails: the settings page is unreachable from "
        "the running app, so every setting can only be changed by editing saved defaults."),
    "testThemePickerListsTiles": (
        "主题页列出全部主题",
        "Premise: the app has just launched on an iPad simulator. Expectation: tapping the theme "
        "button presents the picker and it lists one tile per theme (30 today), each reachable by "
        "its `tile:<key>` identifier. Consequence if it fails: a user cannot switch the skin on the "
        "iPad itself, and cross-end theme sync has no local control to fall back on."),
}


def rows(status, reason=None, results=None):
    """One record per declared case, so a suite that did not run still says what it covers.

    When the suite did run, two shapes fail closed. A declared case that never reported did not
    pass — it was renamed, removed, or the run died before reaching it — and a method that reported
    without a row here was added to the test target without saying what it guards. Both are red,
    because a suite whose list shrinks quietly is the same as no suite at all.
    """
    out = []
    results = results or {}
    if status == "passed":
        for method in sorted(results):
            if method in CASES:
                continue
            out.append(testresults.record(
                case_id="ipad_ui.py::%s" % method, name=method, title="未登记的新用例",
                description="A case ran in DsiPadUITests.m without a row in test/ipad_ui.py, so "
                            "nothing says what it guards.",
                status="failed", layer=LAYER, mounts=[SUITE], labels={"suite": [LAYER]},
                error="not declared in test/ipad_ui.py: %s" % method,
                source="xcuitest"))
    for method, (title, description) in sorted(CASES.items()):
        hit = results.get(method)
        got = hit["status"] if hit else status
        err = (hit or {}).get("error")
        if status == "passed" and not hit:
            got, err = "failed", ("declared but never reported: the case was renamed or removed, "
                                  "or the run stopped before it")
        if got == "skipped":
            # 没跑就是没跑。报告里不留第三态：读的人不该替它决定这算不算通过。
            got, err = "failed", "XCUITest skipped it: %s" % (reason or "no reason given")
        out.append(testresults.record(
            case_id="ipad_ui.py::%s" % method,
            name=method,
            title=title,
            description=description,
            status=got,
            duration_ms=(hit or {}).get("ms", 0),
            layer=LAYER,
            mounts=[SUITE],
            labels={"story": [METHODS], "suite": [LAYER]},
            error=err if got == "failed" else None,
            source="xcuitest",
        ))
    return out


def publish(records):
    path = testresults.write_jsonl(testresults.OUT / "ipad-ui.jsonl", records)
    passed = sum(1 for r in records if r["status"] == "passed")
    print("   %d cases, %d passed -> %s" % (len(records), passed, path))
    for r in records:
        if r["status"] != "passed":
            print("   %-6s %s%s" % (r["status"].upper(), r["name"],
                                    "  — " + (r["skip_reason"] or r["error"] or "")[:160]))
    return passed


def pack():
    """One archive instead of a dozen scp calls: the app, its 30 theme images and the test target."""
    tmp = Path(tempfile.gettempdir()) / "dsipad-ui.zip"
    with zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED) as z:
        for f in sorted((ROOT / "ios").rglob("*")):
            if f.is_file():
                z.write(f, f.relative_to(ROOT / "ios").as_posix())
    return tmp


def simulator():
    """UUID of the iPad simulator to drive: `mac.simulator` if set, else the first iPad listed.

    The destination is pinned by UUID, not display name: simulator names carry parentheses (e.g.
    `iPad (8th generation)`) that the destination specifier parses as syntax. An Xcode upgrade retires
    old device types, so the list is asked every run rather than pinned.
    """
    named = machost.MAC.get("simulator")
    rc, out = machost.ssh("xcrun simctl list devices available", timeout=120)
    if rc != 0:
        raise machost.Absent("simctl will not list devices: %s" % machost.clean(out)[-200:])
    rows = []
    for line in out.splitlines():
        m = re.search(r"^\s+(.+?)\s+\(([0-9A-F-]{36})\)", line)
        if m and m.group(1).strip().startswith("iPad"):
            rows.append((m.group(1).strip(), m.group(2)))
    if named:
        for name, uuid in rows:
            if named == uuid or named == name:
                return uuid
    if not rows:
        raise machost.Absent("no iPad simulator is installed on this machine")
    return rows[0][1]


def install_and_run():
    """Copy the tree over, then build and test. Returns (output, seconds)."""
    archive = pack()
    rc, out = machost.push(archive, "/tmp/dsipad-ui.zip")
    if rc != 0:
        raise machost.Absent("cannot copy the ios tree to the Mac: %s" % machost.clean(out)[-200:])
    sim = simulator()
    script = ("rm -rf ~/%s && mkdir -p ~/%s/ios && cd ~/%s/ios && unzip -q /tmp/dsipad-ui.zip && "
              "xcodebuild test -project DsiPad.xcodeproj -scheme DsiPad "
              "-destination 'platform=iOS Simulator,id=%s' -derivedDataPath ~/%s/dd 2>&1"
              % (REMOTE, REMOTE, REMOTE, sim, REMOTE))
    t0 = time.time()
    try:
        rc, out = machost.ssh(script, timeout=CAP_S)
    except subprocess.TimeoutExpired:
        # A cap that expires means the machine could not answer in time, not that a case went red:
        # xcodebuild is still running over there, or this Mac is too slow for one round. Reporting it
        # as `Absent` keeps "never finished" apart from "failed" and exits 2 instead of a traceback.
        raise machost.Absent("xcodebuild test did not finish within %d s on the Mac; the run may "
                             "still be going there, or the machine is too slow for this cap"
                             % CAP_S)
    return out, (time.time() - t0), rc


RESULT = re.compile(
    r"Test Case '-\[(\w+) (\w+)\]' (passed|failed|skipped)(?: \(([\d.]+) seconds\))?")


def parse(output):
    """Cases by method name, plus the error lines that belong to a failing one.

    `xcodebuild` prints a case's complaints between its `started` line and its verdict line, so the
    block is tracked from the start; reading it after the verdict would collect nothing.
    """
    found, current = {}, None
    for line in output.splitlines():
        m = RESULT.search(line)
        if m:
            _suite, method, verdict, secs = m.groups()
            seen = found.get(method) or {}
            kept = seen.get("error")
            if (kept or "").startswith("started but never reported"):
                kept = None           # the verdict arrived, the placeholder is stale
            found[method] = {
                "status": "passed" if verdict == "passed" else
                          "skipped" if verdict == "skipped" else "failed",
                "ms": int(float(secs or 0) * 1000),
                "error": kept,
            }
            current = None
            continue
        start = re.search(r"Test Case '-\[\w+ (\w+)\]' started", line)
        if start:
            current = start.group(1)
            found.setdefault(current, {"status": "failed", "ms": 0,
                                       "error": "started but never reported a verdict"})
            continue
        if current and "error:" in line:
            kept = found[current].get("error") or ""
            if kept.startswith("started but never reported"):
                kept = ""
            found[current]["error"] = (kept + "\n" + line.strip()).strip()[-2000:]
    return found


def main():
    # 环境不在就拒绝：不写任何记录，直接 exit 2，让门禁把它当红。写一行 skipped 只会把同一件
    # 事换个名字塞进报告，读的人还得再判断一次它算不算通过。
    try:
        machost.require()
        rc, ver = machost.ssh("xcodebuild -version | head -1", timeout=60)
        if rc != 0 or "Xcode" not in ver:
            raise machost.Absent("no Xcode on the Mac: %s" % machost.clean(ver).strip()[-160:])
        output, secs, code = install_and_run()
    except machost.Absent as e:
        print(str(e))
        return 2

    if "Unable to find a destination matching" in output:
        why = [l for l in output.splitlines() if "Unable to find a destination" in l][:1]
        print("no such simulator: %s (MAC_SIMULATOR in `.env`)"
              % (why[0].strip() if why else "?"))
        return 2

    recs = rows("passed", results=parse(output))
    publish(recs)
    print("   %d s on the Mac, xcodebuild exit %d" % (int(secs), code))
    bad = [r for r in recs if r["status"] != "passed"]
    if bad:
        tail = [l for l in output.splitlines() if "error:" in l or "** TEST" in l][-8:]
        print("\n".join("          " + l for l in tail))
        return 1
    return 0


if __name__ == "__main__":
    testresults.OUT.mkdir(parents=True, exist_ok=True)
    try:
        with leases.hold(["mac"], "ipad_ui.py"):
            sys.exit(main())
    except leases.Busy as e:
        print(str(e), file=sys.stderr)
        sys.exit(3)