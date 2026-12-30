"""
Physical-pad hot-plug steps, driven by the simulator bench.

A real pad's cable cannot be pulled by a test, and the phone's own input layer is the thing under
test — so the pad has to appear as a device the system itself reports. `pads.lab()` attaches a
`/dev/uinput` device with a DS4's vendor and product ids, and Android then classifies it exactly as
it classifies a Bluetooth one. The bench only exists on an AVD (it needs root); elsewhere the step
says so and fails with that reason rather than pretending the product has no hot-plug path.
"""

import time

import pytest
from pytest_bdd import given, when, then, parsers

import paddev as D

# ---------- 实体手柄的热插拔：bench 造一只内核级手柄，插拔都成一个可以重来的动作 ----------
#
# A real pad's cable cannot be pulled by a test, and the phone's own input layer is the thing under
# test — so the pad has to appear as a device the system itself reports. `pads.lab()` attaches a
# `/dev/uinput` device with a DS4's vendor and product ids, and Android then classifies it exactly
# as it classifies a Bluetooth one. The bench only exists on an AVD (it needs root); elsewhere the
# step skips with that reason rather than pretending the product has no hot-plug path.

BENCH_MODEL = {
    "ds4": "ds4",
    "xbox": "xbox",
    "joycon_l": "joycon_l",
    "joycon_r": "joycon_r",
    "joycon2_l": "joycon2_l",
    "joycon2_r": "joycon2_r",
}


@given("手柄 bench 已就绪", target_fixture="bench")
def pad_bench(phone):
    import pads
    try:
        lab = pads.lab(D.phone_serial())
    except pads.Absent as e:
        pytest.skip("手柄 bench 不在场：%s（它要 root 与 /dev/uinput，只有 AVD 备得出来）" % e)
    lab.open_slots = {}
    # Start from an empty bench. A previous run, or a person poking at the tool, can leave a pad
    # attached for as long as the bench's process lives — and then "the card went away" fails on a
    # card that was never this scenario's.
    lab.close()
    # The bench's own activity keeps the simpad process alive and stays in front; without this the
    # clear-card loop below dumps the bench screen, whose non-idle animation fails the dump instead
    # of reading DSiPad's cards.
    _refocus(phone)
    end = time.time() + 10
    while time.time() < end and _phys_cards(phone):
        time.sleep(0.4)
    try:
        yield lab
    finally:
        try:
            lab.close()
        except Exception:
            # A bench that cannot clean up must not turn the scenario's own verdict into this one.
            pass
        # Stop the bench itself. On a 2 GB AVD its four uinput devices and its screen are enough to
        # get `uiautomator` killed ("Killed", empty output, no hierarchy), and then every later
        # scenario fails in the dump instead of in the product. The pads die with the process, which
        # is what the bench is designed for.
        D.adb(D.phone_serial(), "shell", "am force-stop com.jamlee.simpad")


def _bench_slot(bench, n):
    return bench.open_slots.get(n)


def _refocus(phone):
    """Put DSiPad back in front after the bench acted.

    `pads.Lab` opens the bench's own screen and leaves it there — it has to, because a uinput device
    lives exactly as long as the process that made it. Every read after an attach therefore used to
    see the bench: two pads were "on screen", none of them DSiPad's cards, and the scenario failed
    on the tool instead of on the product.
    """
    if not phone.in_front():
        phone.to_front()
    if not phone.in_front():
        pytest.fail("bench 动过之后 DSiPad 抢不回前台：后面读到的都是 bench 的界面")


def _bench_attach(phone, bench, n, kind):
    if kind not in BENCH_MODEL:
        pytest.fail("bench 只认 %s 几种手柄，收到 %r" % (", ".join(BENCH_MODEL), kind))
    bench.send("attach %d %s" % (n, kind))
    bench.open_slots[n] = kind
    _refocus(phone)


@when(parsers.parse('bench 上插一只「{kind}」手柄'))
def bench_attach_first(phone, bench, kind):
    """First free slot, so the same line reads the same before and after a detach."""
    free = [n for n in (1, 2, 3, 4) if n not in bench.open_slots]
    if not free:
        pytest.fail("bench 四个槽都用完了，没有空位可插")
    _bench_attach(phone, bench, free[0], kind)


@when(parsers.parse('bench 上在第 {n:d} 槽插一只「{kind}」手柄'))
def bench_attach_at(phone, bench, n, kind):
    _bench_attach(phone, bench, n, kind)


@when("bench 上把它拔掉")
def bench_detach_last(phone, bench):
    if not bench.open_slots:
        pytest.fail("bench 上一个槽都没插，没有东西可拔")
    n = max(bench.open_slots)
    bench.send("detach %d" % n)
    bench.open_slots.pop(n, None)
    _refocus(phone)


@when(parsers.parse("bench 上把第 {n:d} 槽拔掉"))
def bench_detach_at(phone, bench, n):
    bench.send("detach %d" % n)
    bench.open_slots.pop(n, None)
    _refocus(phone)


def _phys_ports(phone):
    """The slot chip of every physical-pad card, in card order (top card first).

    Read off the screen, not from `own<n>`: the prefs table only gets written when a pad is bound,
    and a pad that is merely present occupies a chip on its card without one. Pairing each chip with
    the card it sits on is what makes "which pad is P2" answerable with two pads on screen — the
    chips alone are just four glyphs somewhere in the list.
    """
    texts = phone.screen()
    cards = [(y, t) for t, _, y in texts if t in ("实体手柄",)]
    chips = [(y, t) for t, _, y in texts if t in ("P1", "P2", "P3", "P4")]
    ports = []
    for cy, _ in sorted(cards):
        near = [(abs(y - cy), t) for y, t in chips if abs(y - cy) < 400]
        ports.append(min(near)[1] if near else "")
    return ports


def _port_of(phone, n):
    """Who owns slot n, as the app recorded it: "" (nobody), "phys:hw:<id>" or "virt"."""
    return phone.prefs("own%d" % (n - 1))


def _phys_cards(phone):
    return [t for t, _, _ in phone.screen()].count("实体手柄")


# A spare right half renders as a quiet second line, not a drawn physical pad. The label follows
# the app's language, so either wording counts here.
_RIGHT_HALF_LABELS = ("右半 · 等左手柄", "Right half only")


def _right_half_rows(phone):
    texts = [t for t, _, _ in phone.screen()]
    return sum(texts.count(label) for label in _RIGHT_HALF_LABELS)


@then("首页上出现一只实体手柄的卡片")
@then("首页上又出现实体手柄的卡片")
def phone_shows_phys_card(phone):
    if not phone.wait("实体手柄", timeout=10):
        pytest.fail("bench 插上手柄了，首页却没有实体手柄卡：现在有 %r"
                    % [t for t, _, _ in phone.screen()])


@then("首页上没有实体手柄的卡片")
def phone_hides_phys_card(phone):
    """Gone, and stays gone: the card is drawn from the device list, so a slow redraw is not the
    same claim as a card that comes back."""
    deadline = time.time() + 10
    while time.time() < deadline:
        if _phys_cards(phone) == 0:
            return
        time.sleep(0.4)
    pytest.fail("手柄拔掉了，首页还挂着实体手柄卡：现在有 %r"
                % [t for t, _, _ in phone.screen()])


@then("手机上写着「还没有手柄」")
def phone_says_no_pad(phone):
    if not phone.wait("还没有手柄", timeout=10):
        pytest.fail("拔掉手柄后首页没有那句空态提示：现在有 %r"
                    % [t for t, _, _ in phone.screen()])


@then(parsers.parse("首页上有{count}只实体手柄的卡片"))
def phone_counts_phys(phone, count):
    want = {"一": 1, "两": 2, "二": 2, "三": 3, "四": 4}.get(count)
    if want is None:
        pytest.fail("这条只认一到四只，收到 %r" % count)
    deadline = time.time() + 10
    while time.time() < deadline:
        if _phys_cards(phone) == want:
            return
        time.sleep(0.4)
    pytest.fail("首页上有 %d 只实体手柄卡，应该是 %d：现在有 %r"
                % (_phys_cards(phone), want, [t for t, _, _ in phone.screen()]))


@then("首页上只有一只实体手柄的卡片")
def phone_counts_one_phys(phone):
    phone_counts_phys(phone, "一")


@then("首页上出现一张合并的 Joy-Con 整只卡")
def phone_shows_merged_pair(phone):
    if not phone.wait("Joy-Con (L+R)", timeout=10):
        pytest.fail("左右半柄插上后没合成整只卡：现在有 %r"
                    % [t for t, _, _ in phone.screen()])


@then("首页上出现右半备用行")
def phone_shows_right_half(phone):
    if not phone.wait(*_RIGHT_HALF_LABELS, timeout=10):
        pytest.fail("右半半柄没有出现为备用行：现在有 %r"
                    % [t for t, _, _ in phone.screen()])


@then("首页上没有右半备用行")
def phone_hides_right_half(phone):
    deadline = time.time() + 10
    while time.time() < deadline:
        if _right_half_rows(phone) == 0:
            return
        time.sleep(0.4)
    pytest.fail("屏上还挂着右半备用行：现在有 %r"
                % [t for t, _, _ in phone.screen()])


def _dump_texts(phone):
    """Fresh uiautomator hierarchy, as (text, x, y). The probe snapshot can lag the rebuilt card
    after a bench attach, so a tap read off it can miss the button by its y; the dump reflects the
    current layout."""
    return phone._texts(phone._dump())


@then("成对卡片上有「选右」按钮")
def phone_shows_pick_right(phone):
    if not phone.wait("选右", "Right", timeout=10):
        pytest.fail("成对卡片上没有「选右」按钮：现在有 %r"
                    % [t for t, _, _ in phone.screen()])


@when("点开「选右」")
def phone_opens_pick_right(phone):
    deadline = time.time() + 10
    opened = False
    while time.time() < deadline:
        row = next(((x, y) for t, x, y in _dump_texts(phone)
                    if t.startswith("选右") or t.startswith("Right")), None)
        if row:
            phone.tap_xy(*row, settle=0.8)
        time.sleep(0.6)
        texts = [t for t, _, _ in _dump_texts(phone)]
        if any(t.startswith("这对用哪只右手柄") or t.startswith("Which right half")
               for t in texts):
            opened = True
            break
        time.sleep(0.4)
    if not opened:
        pytest.fail("点「选右」后弹层没打开：现在有 %r"
                    % [t for t, _, _ in _dump_texts(phone)])


@then("弹层标题是「这对用哪只右手柄」")
def phone_shows_right_sheet(phone):
    deadline = time.time() + 10
    while time.time() < deadline:
        texts = [t for t, _, _ in _dump_texts(phone)]
        if any(t.startswith("这对用哪只右手柄") or t.startswith("Which right half")
               for t in texts):
            return
        time.sleep(0.5)
    pytest.fail("选右弹层没打开：现在有 %r"
                % [t for t, _, _ in _dump_texts(phone)])


@then("弹层里有「清空，回到没选过」")
def phone_shows_clear_right(phone):
    texts = [t for t, _, _ in _dump_texts(phone)]
    if not any(t.startswith("清空，回到没选过") or t.startswith("Clear the pick")
               for t in texts):
        pytest.fail("选右弹层里没有清空行：现在有 %r" % texts)


@then(parsers.parse("这只手柄占着 {port}"))
@then(parsers.parse("这只手柄仍占着 {port}"))
def pad_owns_port(phone, port):
    """The top card's chip reads `port`."""
    deadline = time.time() + 10
    while time.time() < deadline:
        ports = _phys_ports(phone)
        if ports and ports[0] == port:
            return
        time.sleep(0.4)
    pytest.fail("最上面那张实体手柄卡的位号不是 %s，现在读 %r" % (port, _phys_ports(phone)))


@then(parsers.parse("剩下的这只占着 {port}"))
def rest_owns_port(phone, port):
    deadline = time.time() + 10
    while time.time() < deadline:
        ports = _phys_ports(phone)
        if ports == [port]:
            return
        time.sleep(0.4)
    pytest.fail("剩下那张实体手柄卡的位号不是 %s，现在读 %r" % (port, _phys_ports(phone)))


# 位号不是写死的：一个空的位号给谁，取决于插上那一刻哪几位空着——虚拟手柄在家时就占着 P1，
# 于是第一只实体手柄拿到 P2。场景要守的是「同一个手柄的位号不因别人的插拔而变」，不是某个数字。
_PHYS = {"one": "", "two": []}


@when("记下这只手柄占着哪一位")
@then("记下这只手柄占着哪一位")
def pad_port_remember(phone):
    deadline = time.time() + 10
    while time.time() < deadline:
        ports = [p for p in _phys_ports(phone) if p]
        if ports:
            _PHYS["one"] = ports[0]
            return
        time.sleep(0.4)
    pytest.fail("卡片上读不到位号，记不下：现在有 %r" % [t for t, _, _ in phone.screen()])


@then("这只手柄占着刚才记下的那一位")
def pad_keeps_remembered_port(phone):
    want = _PHYS["one"]
    if not want:
        pytest.fail("没有记下位号（上一步没跑到）")
    deadline = time.time() + 10
    while time.time() < deadline:
        ports = [p for p in _phys_ports(phone) if p]
        if ports and ports[0] == want:
            return
        time.sleep(0.4)
    pytest.fail("插回来的手柄不在 %s 了，现在读 %r：拔一根线把整排位号重排了"
                % (want, _phys_ports(phone)))


@when("记下两张实体手柄卡各占哪一位")
@then("记下两张实体手柄卡各占哪一位")
def two_ports_remember(phone):
    deadline = time.time() + 10
    while time.time() < deadline:
        ports = [p for p in _phys_ports(phone) if p]
        if len(ports) >= 2:
            _PHYS["two"] = ports
            return
        time.sleep(0.4)
    pytest.fail("两张卡上读不全位号，记不下：现在有 %r" % _phys_ports(phone))


@then("剩下的这只还在刚才那一位")
def rest_keeps_its_port(phone):
    before = _PHYS["two"]
    if len(before) < 2:
        pytest.fail("没有记下两张卡的位号（上一步没跑到）")
    deadline = time.time() + 10
    while time.time() < deadline:
        now = [p for p in _phys_ports(phone) if p]
        if len(now) == len(before) - 1 and set(now) <= set(before):
            return
        time.sleep(0.4)
    pytest.fail("拔掉一只之后剩下的位号从 %r 变成了 %r：一次拔线把整排卡片重排了"
                % (before, _phys_ports(phone)))

