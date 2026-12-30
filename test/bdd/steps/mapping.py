"""
Mapping page and combo page steps.

Both pages are drawn, so `uiautomator` hands back the previous hierarchy: the verdicts here read
`files/page.json`, which the page itself writes, and the taps use the points that same file reports
(`rowY` / `keyXy` / `tabXy` / `saveXy` / `macroRow` / `macroPick` / `wipeXy`). A 1080x2340 phone and a
1080x2400 AVD differ by those few rows of y, and a hard-coded one is right on exactly one of them.

The combo page proves a move is bound, written and still there after coming back in. Whether pressing
the buttons actually sends the packets lives in `android/app/appTest`'s `PadMacroPressTest`: two
fingers cannot be made over `adb`.
"""

import time

import pytest
from pytest_bdd import when, then, parsers

# ---------------------------------------------------------------------------
# 映射页：整页是画出来的，uiautomator 拿回来的是上一页的树，所以这一页的判断只认 App 自己
# 写下的 files/page.json（标签页、十二格、保存过没有）。点击只能给坐标，于是坐标也由这一页
# 自己报（`rowY` / `saveXy` / `keyXy` / `tabXy` / `macroRow` / `macroPick` / `wipeXy`）：
# 1080×2340 的手机和 1080×2400 的模拟器差的就是这几行 y，写死一个就只在那一台上对。
# ---------------------------------------------------------------------------

MAP_TAB_NO = {"按钮映射": 0, "连招": 1}
MAP_KEYS = ["✕", "○", "△", "□", "L1", "R1", "L2", "R2",
            "L3", "R3", "START", "SELECT"]
_MAP = {}


def _map_row_xy(phone, n):
    """The row's own number from `page.json`.

    No fallback constant: the page reports where its rows sit because the window height moves
    (1080x2340 on the phone, 1080x2400 on an AVD), and a hard-coded y then lands one row off — a
    tap that hits the row above looks exactly like "the mapping did not apply".
    """
    rows = (phone.page_state() or {}).get("rowY") or ""
    deadline = time.time() + 3
    while time.time() < deadline and not rows:
        time.sleep(0.2)
        rows = (phone.page_state() or {}).get("rowY") or ""
    ys = [v for v in rows.split(",") if v.strip()]
    if len(ys) < n:
        pytest.fail("映射页没报出第 %d 行的落点：page.json=%s" % (n, phone.page_state()))
    return 540, int(ys[n - 1])


def _map_key_xy(phone, i):
    """Centre of chip i in the open button sheet, as the page measured it."""
    deadline = time.time() + 3
    got = ""
    while time.time() < deadline:
        got = (phone.page_state() or {}).get("keyXy") or ""
        if got:
            break
        time.sleep(0.2)
    pairs = [p for p in got.split(",") if p.strip()]
    if len(pairs) >= 2 * (i + 1):
        return int(pairs[2 * i]), int(pairs[2 * i + 1])
    pytest.fail("按钮表没报出「%s」这一格的落点：page.json=%s"
                % (MAP_KEYS[i], phone.page_state()))


def _map_cells(phone):
    """手机上这一页报的十二格，切成列表。没报过就返回 None。"""
    raw = (phone.page_state() or {}).get("map")
    if not raw:
        return None
    try:
        return [int(v) for v in raw.split(",")]
    except ValueError:
        return None


@when("记下映射页现在报的那十二格")
def map_remember(phone):
    got = _map_cells(phone)
    if not got or len(got) != 12:
        pytest.fail("映射页没报出十二格（自检文件没写或页面没起来）：page.json=%s"
                    % (phone.page_state(),))
    _MAP["was"] = got


@when(parsers.parse('在映射页点第 {n:d} 行'))
def map_tap_row(phone, n):
    """只有前六行在一屏里；后面几行要滚动，滚动的坐标没实测过，用例就别写第七行。

    点完要确认按钮表真的弹起来了：这一页的弹层是画出来的，点空一下只表现为「弹层没来」，
    而下一步找十二格的落点就会报「没报出落点」，读起来像探针坏了，其实是这一下没点上。
    弹层开着时 `keyXy` 有值、关了就清空，所以它是这个判据。
    """
    assert 1 <= n <= 6, "映射页一屏只露六行，用例只写 1–6 行"
    x, y = _map_row_xy(phone, n)
    for _ in (1, 2):
        phone.tap_xy(x, y, settle=1.2)
        if phone.page() != "MapActivity":
            pytest.fail("点第 %d 行之后不在映射页了（这一下点到了别的东西）：现在是 %r"
                        % (n, phone.page()))
        if (phone.page_state() or {}).get("keyXy"):
            return
        time.sleep(0.5)
    pytest.fail("点了第 %d 行两次，按钮表都没弹出来（keyXy 一直是空的）：page.json=%s"
                % (n, phone.page_state()))


@when(parsers.parse('在弹出的按钮表里点「{key}」'))
def map_pick_key(phone, key):
    assert key in MAP_KEYS, "按钮表里没有这一格：%s" % key
    x, y = _map_key_xy(phone, MAP_KEYS.index(key))
    phone.tap_xy(x, y, settle=1.2)


@then(parsers.parse('手机报的映射第 {n:d} 格是「{key}」'))
def map_cell_is(phone, n, key):
    want = MAP_KEYS.index(key)
    deadline = time.time() + 6
    got = None
    while time.time() < deadline:
        cells = _map_cells(phone)
        got = cells[n - 1] if cells else None
        if got == want:
            return
        time.sleep(0.4)
    pytest.fail("第 %d 格是 %r，不是「%s」(%d)：page.json=%s"
                % (n, got, key, want, phone.page_state()))


@then("手机报的映射和刚才记下的一模一样")
def map_unchanged(phone):
    was = _MAP.get("was")
    assert was, "上一步没记下十二格"
    deadline = time.time() + 6
    got = None
    while time.time() < deadline:
        got = _map_cells(phone)
        if got == was:
            return
        time.sleep(0.4)
    pytest.fail("十二格变成了 %r，原来记下的是 %r：没保存的改动不该留下来" % (got, was))


def map_switch_tab(phone, tab):
    """Tap a tab where the page says it is.

    The tab bar sits at the top of a page whose height follows the window, so its y moves with the
    device: this phone reports 1080x2340 and an AVD 1080x2400, and a hand-written y then lands on
    nothing and the page stays on tab 0 — which reads exactly like "the combos page is broken".
    """
    want = MAP_TAB_NO[tab]
    # The page reports twice: once when it is built (width still 0, so every point is empty) and
    # again once layout has run. Reading the file in between gets the empty first write, which
    # failed this step for a reason that had nothing to do with the app.
    deadline = time.time() + 3
    raw = ""
    while time.time() < deadline:
        raw = (phone.page_state() or {}).get("tabXy") or ""
        if raw:
            break
        time.sleep(0.2)
    spots = [p for p in raw.split(";") if "," in p]
    if len(spots) <= want:
        pytest.fail("映射页没报出「%s」标签的落点：page.json=%s" % (tab, phone.page_state()))
    x, y = spots[want].split(",")
    phone.tap_xy(int(x), int(y), settle=1.0)


def map_tab_is(phone, tab):
    want = MAP_TAB_NO[tab]
    deadline = time.time() + 6
    got = None
    while time.time() < deadline:
        got = (phone.page_state() or {}).get("tab")
        if got == want:
            return
        time.sleep(0.4)
    pytest.fail("映射页报的标签是 %r，不是「%s」(%d)：page.json=%s"
                % (got, tab, want, phone.page_state()))


@when("在映射页点「保存」")
def map_tap_save(phone):
    deadline = time.time() + 3
    xy = ""
    while time.time() < deadline:
        xy = (phone.page_state() or {}).get("saveXy") or ""
        if "," in xy:
            break
        time.sleep(0.2)
    if "," not in xy:
        pytest.fail("映射页没报出「保存」的落点：page.json=%s" % (phone.page_state(),))
    phone.tap_xy(int(xy.split(",")[0]), int(xy.split(",")[1]), settle=0.4)


@then("手机报的保存标记亮过")
def map_saved(phone):
    deadline = time.time() + 6
    while time.time() < deadline:
        if (phone.page_state() or {}).get("saved"):
            return
        time.sleep(0.3)
    pytest.fail("点了「保存」，App 没报保存过：page.json=%s" % (phone.page_state(),))


# ---------------------------------------------------------------------------
# 连招页：四行各绑哪条招、弹层里每条招落在哪儿，同样只认 page.json。
# 这一页只能证明「绑上了、写进去了、重进还在」；「按下去真的把报文发出去」在
# android/app/appTest 的 PadMacroPressTest 里，PC 侧 adb 造不出两根手指。
# ---------------------------------------------------------------------------

MACRO_SLOTS = ["L1+A", "L1+B", "L1+C", "L1+D"]


def _macro_row_xy(phone, n):
    """第 n 行的中心点，由页面自己量。没量到就报失败，不退回手写坐标：
    这一页的行高跟着字体重排变，写死的 y 点偏一行，和「没绑上」看起来一模一样。"""
    raw = (phone.page_state() or {}).get("macroRow") or ""
    pairs = [p for p in raw.split(",") if p.strip()]
    if len(pairs) >= 2 * n:
        return int(pairs[2 * (n - 1)]), int(pairs[2 * (n - 1) + 1])
    pytest.fail("连招页没报出第 %d 行的落点：page.json=%s" % (n, phone.page_state()))


@when(parsers.parse('在映射页切到「{tab}」'))
def macro_open_tab(phone, tab):
    map_switch_tab(phone, tab)


@then(parsers.parse('映射页的标签是「{tab}」'))
def macro_tab_is(phone, tab):
    map_tab_is(phone, tab)


@when(parsers.parse('在连招页点第 {n:d} 行'))
def macro_tap_row(phone, n):
    assert 1 <= n <= 4, "连招页只有四行（L1+A…L1+D）"
    phone.tap_xy(*_macro_row_xy(phone, n))
    if phone.page() != "MapActivity":
        pytest.fail("点第 %d 行之后不在映射页了（这一下点到了别的东西）：现在是 %r"
                    % (n, phone.page()))


@when(parsers.parse('在连招表里点「{name}」'))
def macro_pick(phone, name):
    """按名字点，不按坐标常量：弹层里的招会随分组和屏高挪位置。"""
    deadline = time.time() + 5
    xy = None
    while time.time() < deadline:
        raw = (phone.page_state() or {}).get("macroPick") or ""
        for item in raw.split(";"):
            if ":" not in item:
                continue
            nm, pos = item.split(":", 1)
            if nm == name and "," in pos:
                xy = (int(pos.split(",")[0]), int(pos.split(",")[1]))
                break
        if xy:
            break
        time.sleep(0.3)
    if not xy:
        pytest.fail("连招弹层里没有「%s」的落点：page.json=%s" % (name, phone.page_state()))
    phone.tap_xy(*xy)


@then(parsers.parse('手机报的连招第 {n:d} 格是「{name}」'))
def macro_slot_is(phone, n, name):
    deadline = time.time() + 6
    got = None
    while time.time() < deadline:
        parts = ((phone.page_state() or {}).get("macroNow") or "").split("|")
        got = parts[n - 1] if len(parts) >= n else None
        if got == name:
            return
        time.sleep(0.4)
    pytest.fail("连招第 %d 格是 %r，不是「%s」：page.json=%s"
                % (n, got, name, phone.page_state()))


@then("手机报的连招四格都空着")
def macro_all_empty(phone):
    deadline = time.time() + 6
    got = None
    while time.time() < deadline:
        got = ((phone.page_state() or {}).get("macroNow") or "").split("|")
        if len(got) >= 4 and all(not v.strip() for v in got[:4]):
            return
        time.sleep(0.4)
    pytest.fail("清空之后四格还绑着东西 %r：用户换角色时按这一下，按键还是旧招" % (got,))


@when("在连招页点「清空全部」")
def macro_tap_wipe(phone):
    xy = (phone.page_state() or {}).get("wipeXy") or ""
    if "," not in xy:
        pytest.fail("连招页没报「清空全部」的落点：page.json=%s" % (phone.page_state(),))
    phone.tap_xy(int(xy.split(",")[0]), int(xy.split(",")[1]), settle=1.0)


