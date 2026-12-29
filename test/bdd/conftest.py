# Makes `import paddev` work no matter which directory pytest is started from.
#
# Also stamps every scenario with the labels the report filters on: the size as the parent suite,
# the machine it ran against as the suite, the feature as the sub-suite. Without them a device run
# and a unit run sit side by side with nothing saying which is which.
#
# The stamping happens in `pytest_bdd_after_scenario` because that is where the scenario name is
# known; the result writer reads the markers when the test ends, so they are present by then.

import sys
import os
import time
import re
from pathlib import Path

import pytest
from pytest_bdd import given, when, then, parsers

HERE = Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

import paddev as D  # noqa: E402
from domain import Pad, Phone  # noqa: E402

# Positions measured on this phone (1080 px wide): the slot chip on a home card, and the five rows
# of the「指到哪一位」dialog. Clicking by position, not by text, because `uiautomator dump` on this
# ROM often hands back the previous hierarchy — coordinates read off it miss, and the tap looks like
# "it did nothing", which is the hardest kind of red to read.
SLOT_CHIP = (175, 1578)
SLOT_ROW = [(156, 1287), (156, 1455), (156, 1623), (156, 1791), (156, 1959)]   # P1 P2 P3 P4 P空
SLOT_ROW_OF = {"P1": 0, "P2": 1, "P3": 2, "P4": 3, "P空": 4}


def pytest_configure(config):
    """Two sizes, two meanings. small runs on this iPad alone; medium needs the phone as well, so a
    red one has two ends to blame. The marker is what lets a person run `-m small` while the phone
    is out of reach instead of watching every cross-machine scenario skip."""
    config.addinivalue_line("markers", "small: one machine (the iPad alone) settles the verdict")
    config.addinivalue_line("markers", "medium: needs the phone too; the verdict spans two processes")
    config.addinivalue_line("markers",
                            "phone: drives the phone's own screen; the iPad is not involved, so the "
                            "report files it under the handset instead of the iPad")


def _phone_name():
    """The phone as the report should call it ("PBDM00 / Android 10")."""
    try:
        return D.phone_label(D.phone_serial())
    except Exception:                              # noqa: BLE001
        return "手机"


def _ipad_name():
    """The iPad as the report should call it. A missing iPad must not break the run: the scenario
    itself skips with the reason, and that is where a person looks for it."""
    try:
        return D.ipad_label()
    except Exception:                              # noqa: BLE001
        return "iPad"


@pytest.fixture(autouse=True)
def _a_real_case_needs_a_handset(request):
    """A `real` scenario refuses an emulator instead of failing on a broadcast that never left.

    `-m "medium and real"` selects the scenario; this fixture is what makes the selection honest.
    Without it, the gate could point `ANDROID_SERIAL` at an AVD, every cross-machine scenario would
    fail on the emulator's NAT, and the report would read as a product defect.
    """
    if request.node.get_closest_marker("real") is None:
        return
    if D.is_avd(D.phone_serial()):
        pytest.skip("这一条只能在真机上跑：扫描与跨端走手机自己的网卡，emulator 的 NAT 发不出广播。"
                    "把 `ANDROID_SERIAL` 指向真机再跑")


@pytest.hookimpl(tryfirst=True)
def pytest_bdd_before_step(request, feature, scenario, step, step_func):
    """Record where each step starts, so the slow ones can be named instead of guessed at.

    A scenario is fifty seconds and no report says which ten steps spend them; without this a
    "make it faster" change is measured by the total only, and that total moves when the device
    does. Off unless `BDD_TIME=1`, because the numbers belong to a person tuning the suite.
    """
    if os.environ.get("BDD_TIME") == "1":
        request.node._bdd_step_t0 = time.time()
        request.node._bdd_step_name = step.name if hasattr(step, "name") else str(step)


@pytest.hookimpl(tryfirst=True)
def pytest_bdd_after_step(request, feature, scenario, step, step_func, step_func_args):
    if os.environ.get("BDD_TIME") == "1":
        t0 = getattr(request.node, "_bdd_step_t0", None)
        if t0 is not None:
            print("\n  [step] %6.2fs  %s"
                  % (time.time() - t0, getattr(request.node, "_bdd_step_name", "")))


def _print_phone_totals():
    """Print where the phone side spent its wall clock. Called at the end of a run because a hook
    print can be swallowed by capture, and a number nobody sees is not a measurement."""
    totals = [(p.n_dump, p.t_dump, p.t_move) for p in Phone.INSTANCES]
    if not totals:
        return
    n, td, tm = (sum(t[i] for t in totals) for i in range(3))
    print("\n[phone] %d dumps in %.1fs, focus/settle %.1fs" % (n, td, tm))


def pytest_terminal_summary(terminalreporter):
    if os.environ.get("BDD_TIME") == "1":
        _print_phone_totals()


@pytest.hookimpl(tryfirst=True)
def pytest_bdd_after_scenario(request, feature, scenario):
    # Which machine settles this scenario: a phone-only one has nothing to do with the iPad, and
    # filing it under "iPad 12.5.8" would send a reader looking at the wrong device.
    name = _phone_name() if request.node.get_closest_marker("phone") else _ipad_name()
    # Size is the first dimension in the report: "BDD · 单机（small）" holds scenarios this iPad
    # settles alone, "BDD · 跨端（medium）" the ones that need the phone too. A red medium says
    # "look at both ends"; a red small says "the iPad broke" — that difference is the point.
    size = "跨端（medium）" if request.node.get_closest_marker("medium") else "单机（small）"
    # The static half (title, story, description, size, feature) can already be on the item: a
    # module that declares its scenarios one by one stamps them at import, because a setup-phase
    # skip would otherwise leave the record with no labels at all. Only fill what is missing.
    static = request.node.get_closest_marker("title") is None
    if static:
        # The report must read like a sentence, not like a function name: "a picked theme survives an
        # app restart", not `test_a_picked_theme_survives_an_app_restart`.
        request.node.add_marker(pytest.mark.title(scenario.name))
        request.node.add_marker(pytest.mark.parent_suite("BDD · %s" % size))
        # The epic is the product area a person would name ("换肤", "设置"); without one the
        # suite ledger has no home for the scenario.
        low = feature.name.lower()
        epic = ("换肤" if low.startswith("theme") else
                "设置" if low.startswith("setting") else "界面")
        request.node.add_marker(pytest.mark.epic(epic))
        request.node.add_marker(pytest.mark.feature(feature.name))
        request.node.add_marker(pytest.mark.sub_suite(feature.name))
        request.node.add_marker(pytest.mark.story(scenario.name))
        if (scenario.description or "").strip():
            request.node.add_marker(pytest.mark.description(scenario.description.strip()))
    # The machine is the one thing the item cannot know before it runs.
    request.node.add_marker(pytest.mark.suite(name))
    request.node.add_marker(pytest.mark.parameter("device", name))


# ---------------------------------------------------------------------------
# Step definitions live here, not in one test module: two modules (small / medium) share the same
# vocabulary, and copying the steps into both is how the two halves drift apart.
# ---------------------------------------------------------------------------

@given("iPad 已就绪", target_fixture="pad")
def ipad_up():
    return Pad().ready()


@given("手机已就绪，App 停在前台", target_fixture="phone")
def phone_up():
    phone = Phone().ready()
    # The phone is a second machine in the same scenario; keep its label in the record so
    # "which android was that" needs no guesswork.
    return phone


@when("手机退到后台")
def phone_background(phone):
    phone.to_background()
    if phone.in_front():
        pytest.fail("按了 HOME，App 还在前台：这一条要验「不在前台时收不到」，前台状态等于没验")


@when("手机回到前台")
def phone_foreground(phone):
    phone.to_front()


@when("手机上的 App 重启")
def phone_restart(phone):
    phone.restart()


@when("手机上的 App 被关掉")
def phone_stop(phone):
    phone.stop()


@when("手机上的 App 重新打开")
def phone_start(phone):
    phone.to_front()


@then("iPad 上原本有手柄卡片")
def ipad_has_cards(pad):
    """前置，不是结论，也不跳过：手机没连实体手柄就自己开一张虚拟手柄（它一样在发包），
    卡片照样会长出来。等 20 秒还是没有才算失败——说明手机那头根本没在发。"""
    if pad.wait_cards(True, timeout=20):
        return
    phone = Phone().ready()
    texts = [t for t, _, _ in phone.screen()]
    if not any(t in ("实体手柄", "虚拟手柄") for t in texts):
        phone_tap(phone, "＋ 虚拟手柄")
        phone.added_pad = True
        if not phone.wait(*_names("虚拟手柄"), timeout=8):
            pytest.fail("手机上一支手柄都没有，开虚拟手柄也没成功：现在有 %r"
                        % [t for t, _, _ in phone.screen()])
    phone.to_front()
    if not pad.wait_cards(True, timeout=25):
        pytest.fail("手机开着、也有手柄在发包，iPad 上 45 秒都没长出卡片 %r（收包断了，或者这条没绑对）"
                    % pad.cards())


@then("iPad 上的手柄卡片标成了离线")
def ipad_cards_offline(pad):
    if not pad.wait_online(False):
        pytest.fail("手机 App 关了 15 秒，iPad 上的卡片还显示在线 %r（离线判定没跑，或探针没更新）"
                    % pad.cards())


@then("iPad 上的手柄卡片回到在线")
def ipad_cards_online(pad):
    if not pad.wait_online(True, timeout=20):
        pytest.fail("手机 App 回来了，iPad 上的卡片还是离线 %r（PROBE 没恢复）" % pad.cards())


@when(parsers.parse('在 iPad 上选主题「{key}」'))
def pick_on_ipad(pad, key):
    pad.pick(key)


@when("iPad 上的 App 重启")
def restart_ipad(pad):
    pad.restart()


@when(parsers.parse('在 iPad 上点「{ident}」'))
def tap_on_ipad(pad, ident):
    pad.tap(ident)


@when(parsers.parse('在 iPad 上把语言选成「{label}」'))
def choose_language(pad, label):
    pad.choose_language(label)


@then("弹出设置页")
def settings_page_opens(pad):
    r = pad.tapped()
    assert r.get("modal") == "SettingsVC", (
        "点了齿轮，弹出来的是 %r，不是 SettingsVC（handler 连错，或者根本没弹）"
        % r.get("modal"))


@then(parsers.parse('iPad 记下语言档位「{mode}」'))
def ipad_remembers_language(pad, mode):
    got, zh = pad.wait_language(mode)
    assert got == mode, (
        "语言档位还是 %r，不是 %r（选了没落盘，或者落盘了没重建界面）。state.json=%s"
        % (got, mode, pad.language()))


@then("iPad 说的是英文")
def ipad_speaks_english(pad):
    mode, zh = pad.language()
    assert zh is False, "档位是 %r，但界面还在说中文（zh=%r）" % (mode, zh)


@then("iPad 说的是中文")
def ipad_speaks_chinese(pad):
    mode, zh = pad.language()
    assert zh is True, "档位是 %r，但界面没说中文（zh=%r）" % (mode, zh)


@then("点击落在控件本身上")
def tap_lands(pad):
    r = pad.tapped()
    assert r.get("found"), "界面上找不到 accessibilityIdentifier=%s 的控件（改名或没建出来）" % r.get("id")
    assert r.get("landed"), (
        "点 %s 的位置，hitTest 回来的是 %s —— 有别的东西盖在按钮上，用户点下去到不了这里"
        % (r.get("id"), r.get("topmost")))
    assert r.get("sent"), "%s 不是 UIControl 或者根本没派发动作：按钮没接 handler" % r.get("id")


@then("弹出主题页")
def theme_sheet_opens(pad):
    r = pad.tapped()
    assert r.get("modal") == "ThemePickVC", (
        "点了主题按钮，弹出来的是 %r，不是 ThemePickVC（handler 连错，或者根本没弹）"
        % r.get("modal"))


@then(parsers.parse('iPad 记下主题「{key}」'))
def ipad_remembers(pad, key):
    ok, got = pad.remembers(key)
    assert ok, "iPad 记下的下标是 %r，%s 应该是 %s（重启后读回旧值就是这条挂）" % (
        got, key, pad.theme_keys().index(key))


@then(parsers.parse('iPad 把背景换成「{key}」的插画'))
def ipad_repaints(pad, key):
    art = pad.art_for(key)
    pad.waiting_for_theme(key)
    seen = pad.repainted()
    assert seen, "App 没写出 state.json（探针没跑到：界面没重建，或装的是旧包）：\n%s" % pad.log()[-800:]
    theme, got_art = seen
    assert theme == key, "屏幕上还是 %s，不是 %s（选了没重建界面）：\n%s" % (theme, key, pad.log()[-600:])
    assert got_art == art, "背景没换成 %s 的插画 %s，实际是 %s" % (key, art, got_art)


@then("装上的 App 带着这次构建的全部背景图")
def app_ships_art(pad):
    """The log line only proves which file the app *asked* for. This checks the file itself: an
    install that copied the binary alone leaves last month's art in the bundle, the log stays
    truthful and the user still sees the old painting (the 2026-12-06 report)."""
    want = pad.shipped_art()
    got = pad.installed_art()
    assert want, "仓库里一张皮肤插画都没有，构建也就没得装"
    missing = sorted(set(want) - set(got))
    stale = sorted(n for n in want if n in got and got[n] != want[n])
    assert not missing and not stale, (
        "iPad 的插画不是这次构建带的：缺 %s，还是旧图 %s。装包只拷了二进制没带 assets，"
        "换肤就只换颜色不换画；重装一次 deb，它带全部 assets/*.jpg" % (missing, stale))


@then(parsers.parse('手机报告收到主题「{key}」'))
def phone_reports(phone, key):
    if not phone.got(key):
        pytest.fail("手机没收到 THEME %s（state.json: %s，logcat 末尾：%s）"
                    % (key, phone.state(), phone.events()[-600:]))


@then(parsers.parse('手机真的切到「{key}」'))
def phone_switches(phone, key):
    if not phone.applied(key):
        pytest.fail("手机收到 THEME %s 但没切过去（只收到不应用，界面就不会变）：state.json=%s"
                    % (key, phone.state()))


@then(parsers.parse('手机最后落在「{key}」'))
def phone_ends_up(pad, phone, key):
    """Late arrival is allowed: after either end restarts, the phone is a stranger until its next
    HELLO (5s) and the skin is re-sent then. Twenty-five seconds is three ticks plus a round trip."""
    if not phone.applied(key, timeout=25):
        pytest.fail("手机最后没落到 %s（没报到、没收到补发，或者收到了没应用）："
                    "state.json=%s，iPad 记下的手机地址=%s"
                    % (key, phone.state(), (D.ipad_state(pad.docs) or {}).get("phoneIps")))



# ---------------------------------------------------------------------------
# 手机首页：按屏幕上的字点。中文/English 两套文案都在这里对一遍，App 跟系统语言走，
# 用例不该假定用户选了哪一种。
# ---------------------------------------------------------------------------

EN = {
    "手动填写地址": "Enter address manually",
    "← 返回扫描": "← Back to scan",
    "扫描局域网里的 iPad": "Scan for iPad",
    "重设": "Reset",
    "连接": "Connect",
    "主题": "Themes",
    "运行日志": "Logs",
    "＋ 虚拟手柄": "+ Virtual pad",
    "－ 虚拟手柄": "- Virtual pad",
    "默认": "Default",
    "水墨": "Ink",
    "关闭": "Close",
    "恢复": "Restore",
    "已关闭": "Closed",
    "虚拟手柄": "Virtual pad",
    "保存": "Save",
    "设置": "Settings",
    "语言": "Language",
    "界面语言": "Language",
    "跟随系统": "Follow system",
}


def _names(label):
    return (label,) + ((EN[label],) if label in EN else ())


@when(parsers.parse('在手机上点「{label}」'))
def phone_tap(phone, label):
    """先说清楚它找的是首页上的按钮：上一条场景可能把 App 停在映射页或连招页，
    那时屏幕上有的是「清空全部」「L1+A」这些，报「找不到该文案」等于把「没回首页」
    当成「文案改了」。所以找不到时先回首页再点一次，两次都不在才算真没有。"""
    if not phone.tap(*_names(label)):
        phone.home()
        if not phone.tap(*_names(label)):
            pytest.fail("手机首页上找不到「%s」（界面没切到这一步，或者文案改了）：屏幕上现在有 %r"
                        % (label, [t for t, _, _ in phone.screen()]))


@then(parsers.parse('手机上出现「{label}」'))
def phone_shows(phone, label):
    if not phone.wait(*_names(label), timeout=10):
        pytest.fail("等了 10 秒，屏幕上还是没出现「%s」：现在有 %r"
                    % (label, [t for t, _, _ in phone.screen()]))


@then(parsers.parse('手机上不再有「{label}」'))
def phone_hides(phone, label):
    time.sleep(1.5)          # 让上一步的界面切换画完，别在动画中间下结论
    if phone.has(*_names(label)):
        pytest.fail("「%s」还在屏幕上：这一步该把它收起来" % label)


# ---------------------------------------------------------------------------
# 无障碍提示条：开关关着的时候顶上该挂着一条，点它去系统设置。
# 开关只能人点，脚本改不动（ColorOS 上 settings put secure 被 WRITE_SECURE_SETTINGS 拒），
# 所以两个方向各一条场景，跑的时候不在这台设备的状态上就 skip 并说明。
# ---------------------------------------------------------------------------

ACC_BAR = "需要开启无障碍接受手柄消息"
ACC_HINT = "接上手柄就用"


@then(parsers.parse('首页挂着「{label}」'))
def phone_acc_bar_up(phone, label):
    if D.accessibility_on(phone.serial):
        pytest.skip("无障碍是开着的，这一条验的是关着时的提示：先在设置里关掉再跑")
    if not phone.wait(*_names(label), timeout=10):
        pytest.fail("无障碍关着，首页却没有「%s」：卡片照样绿、心跳照样走，人按手柄没反应，"
                    "界面一句不说。现在屏幕上有 %r" % (label, [t for t, _, _ in phone.screen()]))


@then(parsers.parse('「{upper}」在「{lower}」上面'))
def phone_text_above(phone, upper, lower):
    """顺序也是一句行为：先把「接上手柄就用」这行说明读完，再看到还差哪一步。
    反过来就是把待办压成了副标题，人扫一眼当作介绍，不会去做。"""
    ys = {}
    for t, _, y in phone.screen():
        if t.startswith(upper) and upper not in ys:
            ys[upper] = y
        if t.startswith(lower) and lower not in ys:
            ys[lower] = y
    missing = [k for k in (upper, lower) if k not in ys]
    if missing:
        pytest.fail("屏幕上找不到 %r：现在有 %r" % (missing, [t for t, _, _ in phone.screen()]))
    if not ys[upper] < ys[lower]:
        pytest.fail("「%s」在 y=%d，「%s」在 y=%d：说明那行跑到了提示下面"
                    % (upper, ys[upper], lower, ys[lower]))


@then(parsers.parse('首页上没有「{label}」'))
def phone_acc_bar_absent(phone, label):
    if not D.accessibility_on(phone.serial):
        pytest.skip("无障碍是关着的，这一条验的是开着时的界面：先在设置里打开再跑")
    if phone.has(*_names(label)):
        pytest.fail("无障碍开着，首页还挂着「%s」：用户会点进设置翻半天，发现开关本来就是开的"
                    % label)

@then("手机报的无障碍状态和系统里的一致")
def phone_acc_matches_system(phone):
    """App 自己那份判断（files/acc.json）必须和系统真值一样：提示条是按它亮灭的，
    这份判断错了，提示就是假信号——要么该提醒时不提醒，要么一直喊。"""
    truth = D.accessibility_on(phone.serial)
    said = phone.acc()
    if said is None:
        pytest.fail("手机没写 acc.json：App 自己都没在判断无障碍开没开，提示只能是假的")
    if said != truth:
        pytest.fail("App 报无障碍是 %d，系统里是 %d：提示按这份错的判断亮灭" % (said, truth))


@when("点那条无障碍提示")
def phone_tap_acc_bar(phone):
    if not phone.tap(ACC_BAR, "Turn on Accessibility"):
        pytest.fail("屏幕上找不到那条提示，点不了：现在有 %r"
                    % [t for t, _, _ in phone.screen()])


@then("手机停在了系统的无障碍页")
def phone_at_acc_settings(phone):
    deadline = time.time() + 8
    while time.time() < deadline:
        # 本 App 的 Activity 名读不到，说明已经离开；再确认屏幕上说的是「无障碍」，
        # 只判"离开了本 App"会把跳进桌面也算通过
        if not phone.page() and phone.has("无障碍", contains=True):
            return
        time.sleep(0.5)
    pytest.fail("点了提示之后前台是 %r，屏幕上也没有「无障碍」：这条跳转没落到系统设置"
                % (phone.page() or D.adb(phone.serial, "shell",
                                         "dumpsys window | grep mCurrentFocus").strip()))


def _refuse_loopback(phone):
    """Fail at once when the phone is pointed at itself.

    `PadMacroPressTest` sets `Cfg.ip` to 127.0.0.1 to listen on a local socket and puts it back in
    `@After`. A run that was killed never got there, and every cross-machine scenario then fails as
    "the phone never got the theme": the packets do leave, nobody is listening on the other end, and
    the phone's home screen still shows a healthy card. Naming the address turns a mystery red into
    one line a person can act on.
    """
    ip = phone.cfg_ip()
    if ip and (ip.startswith("127.") or ip in ("0.0.0.0", "localhost")):
        pytest.fail("手机把 iPad 地址记成了 %s（自己）：上一次 instrumented 用例没收尾。"
                    "在首页点「重设」→「扫描局域网里的 iPad」重新绑一次，或跑 "
                    "`python test\\device_ui.py` 让它自己恢复" % ip)


@then("手机上正绑着这台 iPad")
def phone_is_bound(phone):
    """前置，不是结论，但也不许跳过：没绑就先扫一遍绑上，扫不到才算失败。
    跳过只会让「这台机器没绑」这种真问题长期藏起来，而后面每条用例都依赖绑定。"""
    _refuse_loopback(phone)
    if not phone.home():
        pytest.fail("手机退不回首页（现在这一页是 %r）：绑定状态看不出来" % phone.page())
    if phone.wait(*_names("重设"), timeout=6):
        return
    if not phone.has(*_names("扫描局域网里的 iPad")):
        phone.front()
    for t, x, y in phone.screen():
        if t.startswith("扫描局域网里的 iPad") or t.startswith("Scan for iPad"):
            D.adb(phone.serial, "shell", "input tap %d %d" % (x, y))
            break
    else:
        pytest.fail("首页既没有「重设」也没有「扫描局域网里的 iPad」：界面不在预期的两种状态里，"
                    "现在有 %r" % [t for t, _, _ in phone.screen()])
    phone_dialog(phone, "找到这些设备")
    phone_tap_device(phone)
    if not phone.wait(*_names("重设"), timeout=15):
        pytest.fail("扫到了 iPad、点了设备名，首页还是没出现「重设」：这次绑定没成，"
                    "现在有 %r" % [t for t, _, _ in phone.screen()])


@when("在手机上清掉 iPad 绑定")
def phone_unbind(phone):
    """退到「没绑 iPad」那一屏：绑着就点「重设」，本来就在扫描界面就什么都不做。

    扫描那条路（点「重设」再扫回来）已经有场景；这里是给「手填地址」当起点用的。
    收尾交给场景自己——退出时手机必须是绑着的，否则后面的真机用例没有目标。"""
    # 上一次手工尝试可能把「手动填写地址」那层留在屏幕上：那一层没有「重设」，
    # 直接找「重设」只会失败，而它其实已经在「没绑 iPad」这一屏了。先退回扫描列表。
    if phone.has("← 返回扫描"):
        phone_tap(phone, "← 返回扫描")
        phone.wait(*_names("手动填写地址"), timeout=6)
    if phone.unbind():
        return
    pytest.fail("点掉「重设」之后没回到扫描界面：现在有 %r" % [t for t, _, _ in phone.screen()])


def _ipad_ip(text):
    """`iPad 的地址` in a feature stands for `ipad.ip` from `AGENTS.local.md`.

    An address typed into a feature file breaks the day the LAN changes, and it names a house. The
    step reads the address the run is configured for; anything else in the quotes is used as typed.
    """
    if text == "iPad 的地址":
        return (D.IPAD or {}).get("ip") or ""
    return text


@when(parsers.parse('在地址框里填「{text}」'))
@then(parsers.parse('在地址框里填「{text}」'))
def phone_fill_address(phone, text):
    """点开「手动填写地址」，往第一格（iPad 地址）里逐字打进去。

    这台 ROM 上 `input text` 打出来的点号是全角「。」，跟中文输入法用户手填时遇到的是同一个坑：
    地址会变成 192。168。31。123，包永远发不出去，界面只回一句「没有回应，确认同网」。
    所以这一步不修输入，要的是 App 自己把点号清回来。"""
    text = _ipad_ip(text)
    if not phone.fill_address(text):
        pytest.fail("填不进地址框：没找到「手动填写地址」，或者地址格不在屏幕上（现在有 %r）"
                    % [t for t, _, _ in phone.screen()])
    got = phone.address_field()
    # 输入框里那串字允许是这台 ROM 打出来的全角「。」：这正是要交给 App 去清的样子，
    # 清不清是「点连接之后」那步的事。这里只确认字落进了第一格，没被键盘吞掉。
    if got.replace("。", ".").replace("．", ".").strip() != text:
        pytest.fail("地址格里现在写着 %r，不是刚敲进去的 %r：输入没落进这一格（点错了框，或者键盘把字吞了）"
                    % (got, text))


@then(parsers.parse('手机记下的 iPad 地址是「{ip}」'))
def phone_bound_address(phone, ip):
    """看 App 自己写到 prefs 里的地址，不看输入框：输入框里可能还留着全角句号，
    真正拿去发包的是 prefs 里那一份。等一会儿是给 WHOAMI 往返留时间（本地网内通常几十毫秒）。"""
    ip = _ipad_ip(ip)
    deadline = time.time() + 10
    while time.time() < deadline:
        if phone.bound_addr() == ip:
            return
        time.sleep(0.5)
    pytest.fail("手机记下的地址是 %r，不是 %r：全角句号没被清掉，或者压根没走手填这条路"
                % (phone.bound_addr(), ip))


@then("手机上出现这台 iPad 的名字")
def phone_shows_ipad_name(phone):
    """身份卡上的名字来自 iPad 回的 WHOAMI，不是用户填的那个地址——
    它出现才说明「手填地址 → 问一句是谁 → 认下这台机」整条路走通了。

    判据是卡上写着这台 iPad 真正在跑的系统版本（比如「iPad mini 2 · iOS 12.5.8」）：
    版本号只能来自对面自己的回报，抄不进来，所以它证明的是「认下了这一台」。
    """
    ver = D.ipad_label().split()[-1]                     # "iPad 12.5.8" -> "12.5.8"
    pat = re.compile(r"iPad.*iOS\s*%s" % re.escape(ver))
    deadline = time.time() + 10
    while time.time() < deadline:
        for text, _, _ in phone.screen():
            if pat.search(text):
                return
        time.sleep(0.5)
    pytest.fail("首页没出现这台 iPad 的名字（应含「iOS %s」）：现在有 %r（地址填对了但对面没应答，"
                "或者应答了却没认下来）" % (ver, [t for t, _, _ in phone.screen()]))


def _dialog_within(phone, title, timeout=10.0):
    deadline = time.time() + timeout
    while time.time() < deadline:
        if phone.has(title, contains=True):
            return True
        time.sleep(0.5)
    return False


@then(parsers.parse('手机上弹出「{title}」'))
def phone_dialog(phone, title):
    """按「包含」认对话框标题：位号那框的标题带着设备名（「Wireless Controller」指到哪一位），
    扫描那框是「找到这些设备」，按开头匹配只认得出后者。

    扫描这一下允许再点一次：它是 254 个一次性 UDP 包加 1.2 秒的收包窗口，路由器丢一个回包，
    App 就只弹一句「没有回应」。人在手机上也是再点一遍，不是换手机。"""
    if _dialog_within(phone, title):
        return
    if title == "找到这些设备" and phone.tap(*_names("扫描局域网里的 iPad")):
        if _dialog_within(phone, title):
            return
    pytest.fail("等了 10 秒没等到含「%s」的界面：现在有 %r（没弹出来，或者一台都没应答）"
                % (title, [t for t, _, _ in phone.screen()]))


@when("在设备列表里点这台 iPad")
def phone_tap_device(phone):
    """对话框里列的是设备名，点第一条「iPad …」。卡片标题「iPad 地址」不算，别点成它。"""
    for t, x, y in phone.screen():
        if t.startswith("iPad") and t != "iPad 地址":
            D.adb(phone.serial, "shell", "input tap %d %d" % (x, y))
            time.sleep(3)
            return
    pytest.fail("设备列表里没有一条 iPad：现在有 %r" % [t for t, _, _ in phone.screen()])




# ---------------------------------------------------------------------------
# 位号对话框与熄屏：都只动手机，判据是屏幕上的字。
# ---------------------------------------------------------------------------

_PORT = {"was": None}


def _chip(phone):
    """卡片上那个位号小方块：两三个字，P1–P4（选了空位时是 P空）。"""
    for t, _, _ in phone.screen():
        if t and t[0] == "P" and t[1:] in ("1", "2", "3", "4", "空"):
            return t
    return None


@when("记下卡片现在的位号")
def phone_chip_remember(phone):
    _PORT["was"] = _chip(phone)
    if not _PORT["was"]:
        pytest.fail("记不下位号：卡片上没找到 P1–P4")


@then(parsers.parse('卡片上写着位号「{port}」'))
def phone_card_port(phone, port):
    """只认卡片上那个小方块，不认屏幕上的字。

    对话框一开，里面四行也写着 P1–P4，按文字等「P1」会在对话框还开着的时候立刻为真——
    那是假绿：卡片其实还停在 P2。所以先等对话框关掉，再读小方块。
    """
    deadline = time.time() + 10
    while time.time() < deadline:
        if phone.has("指到哪一位", contains=True):
            time.sleep(0.5)
            continue
        got = _chip(phone)
        if got == port:
            return
        time.sleep(0.5)
    pytest.fail("卡片上的位号还是 %r，不是 %s：现在有 %r"
                % (_chip(phone), port, [t for t, _, _ in phone.screen()]))


@then("对话框里列着 P1 到 P4 和「P空」")
def phone_dialog_options(phone):
    texts = [t for t, _, _ in phone.screen()]
    missing = [w for w in ("P1", "P2", "P3", "P4", "P空") if w not in texts]
    assert not missing, "对话框里缺 %s（位号选不全就没法把这一路挪走）：现在有 %r" % (missing, texts)


@then("手机首页上绑着一台 iPad")
def phone_home_bound(phone):
    """前提：首页是「已连接」那张身份卡。没绑就先绑上（和「手机上正绑着这台 iPad」同一套做法），
    绑不上算失败——这一条不能跳过，它后面每一条都靠这张卡。"""
    phone_is_bound(phone)


@when("记下「重设」按钮的位置")
def phone_note_reset(phone):
    xy = phone.point_of("重设")
    if not xy:
        pytest.fail("找不到「重设」：现在有 %r" % [t for t, _, _ in phone.screen()])
    _PORT["reset"] = xy


@when("点刚才记下的位置")
def phone_tap_saved(phone):
    xy = _PORT.get("reset")
    if not xy:
        pytest.fail("没有记下位置（上一步没跑到）")
    phone.tap_at(xy)


@then("手机上还写着「重设」")
def phone_reset_survives(phone):
    time.sleep(1.0)
    if not phone.has(*_names("重设")):
        pytest.fail("黑幕下的「重设」被点到了：绑定已经没了，说明这层没挡住输入")


@when("把卡片位号归到「P1」")
@then("把卡片位号归到「P1」")
def phone_slot_to_p1(phone):
    """前置归一，不是结论：上一次手工点试或上一轮用例可能把这一路留在「P空」，
    那时手机一条包都不发，iPad 上自然长不出卡——那是上一轮留下的状态，不是这一轮的结论。
    已经在 P1 就什么都不做。

    这里按位置点，不按文字找：这台 ROM 的 uiautomator dump 时常返回上一次的层级，
    靠它的坐标点「位号方块」会点到别处，人看到的就是「明明点了却没反应」。
    """
    if _chip(phone) == "P1":
        return
    phone_tap_port_chip(phone)
    xy = phone.desc_point("slot:P1")
    if xy:
        phone.tap_at(xy)
    else:
        phone.tap_xy(*SLOT_ROW[0])
    deadline = time.time() + 8
    while time.time() < deadline:
        # 对话框里也写着「P1」：等它关掉再看卡片，否则「对话框还开着、卡片没改」
        # 会被当成改成功了，下一步又找不到位号可点
        if not phone.has("指到哪一位", contains=True) and _chip(phone) == "P1":
            return
        time.sleep(0.5)
    pytest.fail("点了 P1 卡片上还是没写 P1：现在有 %r"
                % [t for t, _, _ in phone.screen()])


@when("点卡片上的位号")
def phone_tap_port_chip(phone):
    """位号是卡片上那个 P1–P4 的小方块，点它才弹对话框。按文字点，不按固定位置：
    固定位置是按某一版布局量出来的，首页多一条提示就整块下移，点到的就成了别的东西
    （2026-12-09 实测：位号方块写着 P1，按旧坐标点下去落到了「＋ 虚拟手柄」上）。"""
    xy = None
    for t, x, y in phone.screen():
        if len(t) == 2 and t[0] == "P" and (t[1] in "1234" or t[1] == "空"):
            xy = (x, y)
            break
    if not xy:
        pytest.fail("卡片上没有位号可点：现在有 %r" % [t for t, _, _ in phone.screen()])
    phone.tap_at(xy)
    time.sleep(1.8)


@when(parsers.parse('在对话框里点「{label}」'))
def phone_tap_in_dialog(phone, label):
    """One definition only. pytest-bdd silently lets the last one win instead of raising the way
    Cucumber's AmbiguousStepDefinitionsException does, so a second copy here would quietly turn the
    coordinate branch into dead code — and this ROM's `uiautomator dump` is exactly what the
    coordinates exist for. `test_contract.py` fails the build if a pattern appears twice."""
    if label in SLOT_ROW_OF:
        xy = phone.desc_point("slot:" + label)
        if xy:
            phone.tap_at(xy)
            return
        phone.tap_xy(*SLOT_ROW[SLOT_ROW_OF[label]])
        return
    if not phone.tap_exact(label) and not phone.tap(label):
        pytest.fail("对话框里没有「%s」：现在有 %r" % (label, [t for t, _, _ in phone.screen()]))


@when(parsers.parse('在屏幕中间按住 {ms:d} 毫秒'))
def phone_long_press(phone, ms):
    phone.press_center(ms)





# ---------------------------------------------------------------------------
# 主题页 13 格逐个点：判据是每一格换完之后，屏幕上真的是它自己那张插画。
# ---------------------------------------------------------------------------

_TILES = {}


@when("把 13 套皮肤挨个换一遍")
def swap_every_theme(pad):
    """13 套逐套换、逐套看屏幕上是哪一套。不按名字抽查——抽查过的正是没人验的地方。

    这里走 picktheme 那条口子，不走主题页的格子：点一格主题页就自己关掉（pick: 里 dismiss），
    要 13 格就得开关 13 次，每次都在 present/dismiss 动画里抢点，hitTest 会命中底下的卡片。
    「按钮 → 格子 → handler」那一截由上一条场景单独盯，这条只管「13 套各自对不对」。
    """
    keys = pad.theme_keys()
    before = pad.repainted()
    _TILES.clear()
    _TILES["_restore"] = before[0] if before else None
    for key in keys:
        pad.pick(key)
        pad.waiting_for_theme(key, timeout=8)
        # The model field flips first; the view layer follows on the next frame. Reading it
        # once here caught the previous skin about one run in ten (galaxy reported "the screen
        # still shows ink"), so wait for the view before believing it.
        pad.wait_painted(key, timeout=8)
        seen = pad.repainted()
        _TILES[key] = (seen[0] if seen else None,
                       None if seen else "没写出 state.json（界面没重建）")


@then("每一格都换成了它自己的插画")
def every_tile_paints(pad):
    keys = pad.theme_keys()
    bad = []
    for key in keys:
        theme, why = _TILES.get(key, (None, "没点到"))
        if why:
            bad.append("%s：%s" % (key, why))
        elif theme != key:
            bad.append("%s：屏幕上还是 %s" % (key, theme))
    restore = _TILES.get("_restore")
    if restore in keys:
        pad.pick(restore)                   # 换回原样，别把用户停在最后一格
    assert not bad, "13 格里有 %d 格没换到位：\n  %s" % (len(bad), "\n  ".join(bad))








# ---------------------------------------------------------------------------
# 设置页：清空事件流。判据读探针 logCount，不读「按钮点得动」。
# ---------------------------------------------------------------------------

@then("记下事件流现在有多少条")
def ipad_log_not_empty(pad):
    """前置：条数不能靠假设。一条都没有就无从对照——「清空」有没有清到数据，只能靠真实
    条数说话，不许跳过。"""
    st = D.ipad_state(pad.docs) or {}
    n = st.get("logCount") or 0
    assert n, "进入设置页时事件流已是空的：清空动作无从对照，这条用例缺少前置事件"
    pad.log_before = n


@then("iPad 报的事件流条数比刚才少很多")
def ipad_log_cleared(pad):
    """清完不可能只剩 0：App 一秒内又会记几条（这一下「已清空」本身也算一条）。
    所以判据是「比清空前少得多」，而不是「一定是 0」。"""
    before = getattr(pad, "log_before", 0)
    deadline = time.time() + 6
    got = None
    while time.time() < deadline:
        st = D.ipad_state(pad.docs) or {}
        got = st.get("logCount")
        if got is not None and got <= 3 and got < before:
            return
        time.sleep(0.7)
    pytest.fail("点了清空，条数从 %d 只降到 %r（清空没清到数据，或者清完马上又灌回来了）"
                % (before, got))


@then("设置页关上了")
def ipad_settings_closed(pad):
    """关没关不能只看「点了没报错」：再从齿轮打开一次，能重新弹出才算真关上了；
    最后再关一次，别把 iPad 留在设置页上。"""
    assert pad.tapped().get("sent"), "点「关闭」没派发动作：按钮没接 handler"
    time.sleep(1.2)
    again = pad.tap("gear")
    assert again.get("modal") == "SettingsVC", (
        "关掉之后再点齿轮，弹出来的不是设置页（modal=%r）：上一次关闭其实没生效" % again.get("modal"))
    time.sleep(0.8)
    pad.tap("closeSettings")




@when("手机按一下返回键")
def phone_back(phone):
    phone.back()


@then("手机首页上已经有一支手柄")
def phone_has_one_pad(phone):
    """前置：一支都没有的时候「多出来一张」无从比较。也不跳过——自己开一张虚拟手柄，
    记下来，场景末尾再收回去，不让测试给用户留下一个多出来的手柄。"""
    texts = [t for t, _, _ in phone.screen()]
    if any(t in ("实体手柄", "虚拟手柄") for t in texts):
        phone.added_pad = False
        return
    phone_tap(phone, "＋ 虚拟手柄")
    if not phone.wait(*_names("虚拟手柄"), timeout=8):
        pytest.fail("点了「＋ 虚拟手柄」，列表里还是没出现虚拟手柄：现在有 %r"
                    % [t for t, _, _ in phone.screen()])
    phone.added_pad = True


@then("把测试时加的虚拟手柄收回去")
def phone_drop_added_pad(phone):
    """收尾：只收测试自己加的那张。原来就有的那张不许动。"""
    if not getattr(phone, "added_pad", False):
        return
    phone_tap(phone, "－ 虚拟手柄")
    if not phone.wait(*_names("＋ 虚拟手柄"), timeout=8):
        pytest.fail("点了「－ 虚拟手柄」，按钮没变回「＋」：虚拟手柄没收掉")


@when("点卡片右上角的「✕」")
def pad_forget(pad):
    """记下是哪一张卡，再按名字点它的 ✕。名字是 forget:<设备键>，一张卡一个。"""
    st = D.ipad_state(pad.docs) or {}
    devs = st.get("devices") or []
    assert devs, "iPad 上现在没有卡片，没得点"
    key = devs[0]["key"]
    pad.forgot_key = key
    r = pad.tap("forget:" + key)
    assert r.get("found"), "按名字找不到这张卡的 ✕（标识没挂上，或者这张卡不是它）"
    assert r.get("landed"), "✕ 被别的东西盖住了：最上层是 %r" % r.get("topmost")


@then("那张卡片从 iPad 上消失，等三秒也不回来")
def pad_forgot_gone(pad):
    key = getattr(pad, "forgot_key", None)
    assert key, "上一步没记下是哪一张卡"
    deadline = time.time() + 3.0
    while time.time() < deadline:
        st = D.ipad_state(pad.docs) or {}
        keys = [d["key"] for d in (st.get("devices") or [])]
        if key in keys:
            time.sleep(0.5)
            continue
        time.sleep(1.0)
        st = D.ipad_state(pad.docs) or {}
        keys = [d["key"] for d in (st.get("devices") or [])]
        assert key not in keys, "卡片删掉又自己回来了：手机那头还在发包（这条要先关掉手机 App）"
        return
    pytest.fail("点了 ✕，卡片还在名单里：%r" % keys)



@when("手机回到首页")
def phone_home(phone):
    """From anywhere back to the home page. Judged by the window name, because the home page's
    text can sit under the leftovers of the page before it.

    Not a BACK loop: a `MapActivity` an earlier scenario left in the task is what BACK lands on,
    not what it closes, so the loop once returned with the mapping page in front and the step after
    it tapped there. `home()` clears the task down to `MainActivity` in one call.
    """
    if not phone.home():
        pytest.fail("清到首页之后，手机还在 %r，没回到首页" % (phone.page(),))


@then(parsers.parse('手机当前这一页是「{name}」'))
def phone_page_is(phone, name):
    want = phone.PAGE.get(name)
    assert want, "用例写了一个认不出来的页面名：%s" % name
    deadline = time.time() + 8
    while time.time() < deadline:
        if phone.page() == want:
            return
        time.sleep(0.5)
    pytest.fail("现在这一页是 %r，不是%s（%s）" % (phone.page(), name, want))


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


# ---------------------------------------------------------------------------
# 手机首页的另外两件事：卡片上的「关闭 / 恢复」，和点卡片换主卡。
# ---------------------------------------------------------------------------

@then("手机上出现「已关闭」，卡片上的按钮变成「恢复」")
def phone_card_closed(phone):
    if not phone.wait(*_names("已关闭"), timeout=8):
        pytest.fail("点「关闭」之后卡片没显示「已关闭」：现在有 %r"
                    % [t for t, _, _ in phone.screen()])
    if not phone.has(*_names("恢复")):
        pytest.fail("卡片关了却没有「恢复」按钮，用户没法把它弄回来：现在有 %r"
                    % [t for t, _, _ in phone.screen()])


@then("卡片上的「已关闭」又没了，「关闭」回来")
def phone_card_restored(phone):
    deadline = time.time() + 10
    while time.time() < deadline:
        if not phone.has(*_names("已关闭")) and phone.has(*_names("关闭")):
            return
        time.sleep(0.5)
    pytest.fail("点了「恢复」，卡片还是关着的（或者没有「关闭」按钮）：现在有 %r"
                % [t for t, _, _ in phone.screen()])


@when("首页上的卡片都是开着的")
@then("首页上的卡片都是开着的")
def phone_cards_open(phone):
    """前置归一，不是结论：上一轮用例或手工点试可能把卡片留在「已关闭」，那张卡上既没有
    「映射」也没有「关闭」，后面每一步都找不到按钮。先按「恢复」让它回到开着的状态。"""
    if not phone.has(*_names("已关闭")):
        return
    if not phone.tap(*_names("恢复")):
        pytest.fail("卡片停在「已关闭」，点不到「恢复」：现在有 %r"
                    % [t for t, _, _ in phone.screen()])
    if not phone.wait(*_names("关闭"), timeout=8):
        pytest.fail("点了「恢复」，卡片还是关着的：现在有 %r"
                    % [t for t, _, _ in phone.screen()])


@when("关掉正在用的那支手柄")
def phone_close_card(phone):
    """结论要能自己收尾：关的是用户正在用的手柄，恢复不回来就是真问题，所以这里失败比跳过好。"""
    if not phone.tap(*_names("关闭")):
        pytest.fail("卡片上没有「关闭」：现在有 %r" % [t for t, _, _ in phone.screen()])


def _card_y(phone, name="虚拟手柄"):
    """这张卡的纵坐标。按钮「＋/－ 虚拟手柄」是另一段文字，按开头筛掉。"""
    ys = [y for t, _, y in phone.screen() if t == name]
    return max(ys) if ys else None


def _virt_card_y(phone):
    return _card_y(phone)


@when("记下「虚拟手柄」这张卡的位置")
def phone_note_virt(phone):
    y = _virt_card_y(phone)
    if y is None:
        pytest.fail("列表里没有「虚拟手柄」这张卡：现在有 %r" % [t for t, _, _ in phone.screen()])
    _MAP["virt_y"] = y


@when("点「虚拟手柄」这张卡")
def phone_tap_virt_card(phone):
    y = _virt_card_y(phone)
    if y is None:
        pytest.fail("列表里没有「虚拟手柄」这张卡")
    phone.tap_xy(540, y, settle=1.2)


@when("点「实体手柄」这张卡")
def phone_tap_phys_card(phone):
    """把它顶到最前面再改位号。

    「位号方块」是按固定坐标点的，两张卡同时在时那个坐标属于最上面那张；不先选中，
    点下去改的是别人的位号——这条用例就会在改错的对象上通过或失败。
    """
    y = _card_y(phone, "实体手柄")
    if y is None:
        pytest.fail("列表里没有「实体手柄」这张卡：现在有 %r" % [t for t, _, _ in phone.screen()])
    phone.tap_xy(540, y, settle=1.2)


def _virt_port(phone):
    """屏幕手柄现在占着第几位（1 起），读手机上记下的归属 `own<n>=virt`。

    它落在哪一位由「开的时候哪一位空着」决定，用例写死 P1 会在别的布局下假绿或假红。
    """
    xml = D.adb(phone.serial, "shell",
                "run-as com.jamlee.ds4ipad cat shared_prefs/ds4ipad.xml")
    m = re.search(r'name="own(\d)">virt<', xml or "")
    return int(m.group(1)) + 1 if m else None


@when("把实体手柄的位号改成屏幕手柄占着的那一位")
def phone_phys_takes_virt_slot(phone):
    """实体手柄去抢屏幕手柄现在占的那一位——用户就是把 P3 的实体手柄指到屏幕手柄那一位。"""
    port = _virt_port(phone)
    assert port, "手机上没有任何屏幕手柄占着位号，这一步没有对象可抢"
    phone_tap_phys_card(phone)
    phone.tap_xy(*SLOT_CHIP)
    time.sleep(1.8)
    phone.tap_xy(*SLOT_ROW[SLOT_ROW_OF["P%d" % port]])
    time.sleep(1.2)


@when(parsers.parse('等 {n:d} 秒'))
def wait_seconds(n):
    """按秒等一段固定的时间：离线时限、淡出动画这类「时间本身」才是前提的步骤用它。

    不用「多等一会儿」这种说法：时限是写死的数，等不到就是产品没做到，不该被一次重试掩盖。
    """
    time.sleep(n)


@then("「虚拟手柄」这张卡跑到最前面去了")
def phone_virt_on_top(phone):
    was = _MAP.get("virt_y")
    assert was, "上一步没记下这张卡的位置"
    deadline = time.time() + 6
    y = None
    while time.time() < deadline:
        y = _virt_card_y(phone)
        if y is not None and y < was - 60:
            return
        time.sleep(0.4)
    pytest.fail("点完卡片它还在 y=%r（原来是 %r）：没有挪到最前面，说明点击没换成主卡"
                % (y, was))




# ---------------------------------------------------------------------------
# 手机设置页：界面语言三档在轮转，只有点「保存」才落盘。这一页在手机上，不需要 iPad。
# ---------------------------------------------------------------------------

@when("打开手机设置页")
def phone_open_settings(phone):
    if not phone.open_settings():
        pytest.fail("点齿轮没进设置页：现在这一页是 %r，屏幕上有 %r"
                    % (phone.page(), [t for t, _, _ in phone.screen()]))


@when(parsers.parse('把手机界面语言切成「{want}」'))
def phone_set_language(phone, want):
    key = phone.LY.get(want)
    assert key, "用例写了一个认不出来的档位：%s" % want
    if not phone.set_language(key):
        pytest.fail("点了「界面语言」也切不到「%s」：现在写着 %r"
                    % (want, phone.settings_language()))


@then(parsers.parse('手机设置页的语言档位写着「{want}」'))
def phone_language_shown(phone, want):
    key = phone.LY.get(want)
    assert key, "用例写了一个认不出来的档位：%s" % want
    cur = phone.settings_language()
    if cur != key:
        pytest.fail("设置页上写着 %r，不是「%s」" % (cur, want))


@when("在设置页点「保存」")
def phone_settings_save(phone):
    if not phone.tap(*_names("保存")):
        pytest.fail("设置页上找不到「保存」：现在有 %r" % [t for t, _, _ in phone.screen()])


@then(parsers.parse('手机记下的语言档位是「{want}」'))
def phone_language_saved(phone, want):
    """看 prefs，不看界面：界面这一刻是什么样子由当前进程决定，落没落盘由这里决定。"""
    deadline = time.time() + 8
    while time.time() < deadline:
        if phone.prefs("lang") == want:
            return
        time.sleep(0.4)
    pytest.fail("prefs 里记的语言档位是 %r，不是 %r：保存没写进去"
                % (phone.prefs("lang"), want))


@then("手机首页说的是英文")
def phone_home_english(phone):
    """首页切到英文的判据是那句只有英文版才有的分区标题，不是「有没有英文单词」。
    同时要求中文那几处（开屏就画好的静态标签）一个都不在——半中半英是最容易蒙过关的坏法：
    正文重建了、静态标签留在旧语言，人看到的是「Theme」和「手柄源」同屏。"""
    if not phone.wait("Controllers", "Physical pad", "On-screen pad", timeout=8):
        pytest.fail("首页还是中文：现在有 %r" % [t for t, _, _ in phone.screen()])
    leftover = [t for t, _, _ in phone.screen()
                if t in ("手柄源", "熄屏", "已连接", "重设", "主题", "虚拟手柄")]
    if leftover:
        pytest.fail("首页半数还写着中文 %r：语言换了但界面没整页重建，静态标签留在旧语言"
                    % leftover)


@then("手机首页说的是中文")
def phone_home_chinese(phone):
    if not phone.wait("手柄源", "实体手柄", "虚拟手柄", timeout=8):
        pytest.fail("首页还是英文：现在有 %r" % [t for t, _, _ in phone.screen()])
    leftover = [t for t, _, _ in phone.screen()
                if t in ("Controllers", "Dim", "Connected", "Reset", "Theme", "On-screen pad")]
    if leftover:
        pytest.fail("首页半数还写着英文 %r：语言换了但界面没整页重建，静态标签留在旧语言"
                    % leftover)


@then("手机首页说的还是英文")
def phone_home_still_english(phone):
    """重启之后再验一次：这一条才是「落盘」的意思，第一次切过去只说明内存里改了。"""
    if not phone.wait("Controllers", "Physical pad", "On-screen pad", timeout=10):
        pytest.fail("重启之后首页变回中文了：语言没落盘，只有这一次会话里生效。现在有 %r"
                    % [t for t, _, _ in phone.screen()])

# ---------------------------------------------------------------------------
# 「P空」：卡片上指到空位，这一路就一条包都不发；iPad 那头必须把卡片收掉，不能留个幽灵。
# 判据两端各一份——手机看小方块上写着 P空，iPad 看 devices 名单少了一条。
# ---------------------------------------------------------------------------

@when("记下 iPad 上现在有哪几张卡片")
def ipad_note_cards(pad):
    keys = [c["key"] for c in pad.cards()]
    if not keys:
        pytest.fail("iPad 上一张卡都没有，无从比较：先确认手机那头在发包")
    _PORT["cards"] = keys


@then("iPad 上少了一张卡片，等三秒也不回来")
def ipad_one_card_gone(pad):
    """少了一张，而且「少」是稳的：手机不再发那一路，卡片就不该自己长回来。"""
    was = _PORT.get("cards")
    assert was, "上一步没记下 iPad 上原来的卡片"
    deadline = time.time() + 15
    left = was
    while time.time() < deadline:
        left = [c["key"] for c in pad.cards()]
        if len(left) == len(was) - 1:
            break
        time.sleep(1)
    if len(left) != len(was) - 1:
        pytest.fail("iPad 上的卡片是 %r，应该比原来的 %r 少一张（P空 那一路没被收掉）"
                    % (left, was))
    gone = [k for k in was if k not in left]
    _PORT["gone"] = gone
    time.sleep(3)
    still = [c["key"] for c in pad.cards()]
    if any(k in still for k in gone):
        pytest.fail("收掉的那张 %r 三秒后又回来了：手机还在往这个位号发" % gone)


@then("iPad 上又多回一张卡片，就是刚才收掉的那张")
def ipad_card_back(pad):
    """改回原来的位号，iPad 要按老编号长回来——编号变了用户会以为多了一支手柄。"""
    gone = _PORT.get("gone") or []
    assert gone, "上一步没记下被收掉的是哪张"
    deadline = time.time() + 20
    left = []
    while time.time() < deadline:
        left = [c["key"] for c in pad.cards()]
        if all(k in left for k in gone):
            return
        time.sleep(1)
    pytest.fail("改回原来的位号之后，iPad 上没有长回 %r：现在有 %r" % (gone, left))


@then("等到 iPad 上的卡片比刚才多一张")
def ipad_card_added(pad):
    """开一支新手柄之后必须等到它真的出现在 iPad 上，再拿这张新卡当基准。

    `记下` 是立刻读的：不等这一下，虚拟手柄的第一包还没到，基准就只有原来那几张，
    后面「少了一张」会对着一个根本没数到新手柄的基准算，失败信息会指错方向。
    """
    was = _PORT.get("cards")
    assert was is not None, "上一步没有记下 iPad 上原来的卡片"
    deadline = time.time() + 20
    left = was
    while time.time() < deadline:
        left = [c["key"] for c in pad.cards()]
        if len(left) > len(was):
            return
        time.sleep(1)
    pytest.fail("新开的这支手柄在 iPad 上没有长出卡片：原来 %r，现在 %r" % (was, left))


@then("手机上插着一支实体手柄")
def phone_has_physical(phone):
    """前置，不是结论。没插实体手柄就没有那张带「关闭」的卡，这一条在这里没有可看的东西。
    按「环境不在场」跳过并说清缺什么：跳过的用例在报告里是灰的，不算通过。"""
    if phone.wait(*_names("实体手柄"), timeout=4):
        return
    pytest.skip("这台机器上没插实体手柄（屏幕上没有「实体手柄」那张卡），"
                "先在手机上接一支手柄再跑这一条")


@given("确保首页没有虚拟手柄")
@when("确保首页没有虚拟手柄")
@then("确保首页没有虚拟手柄")
def phone_no_virtual(phone):
    """加一张之前先收掉残留的那张。上一次手工操作或上一轮用例可能留着一张虚拟手柄卡，
    按钮那时已经是「－ 虚拟手柄」，点「＋」无从谈起——那是上一轮的状态，不是这一轮的结论。

    先回首页再找按钮：上一条场景可能把 App 停在映射页或设置页，那时屏幕上根本没有这个按钮，
    报「找不到」会把「没回首页」读成「文案改了」。
    """
    phone.home()
    if not phone.has(*_names("－ 虚拟手柄")):
        return
    phone_tap(phone, "－ 虚拟手柄")
    if not phone.wait(*_names("＋ 虚拟手柄"), timeout=8):
        pytest.fail("收残留的虚拟手柄失败，按钮没变回「＋」：现在有 %r"
                    % [t for t, _, _ in phone.screen()])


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

