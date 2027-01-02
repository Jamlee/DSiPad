# Semantic layer for the BDD suite: Pad and Phone speak in theme actions, not in ssh and adb.
#
# A step asks "pick jianqi" or "which theme do you remember"; how that is spelled on the wire (a
# flag file, a log line, a logcat tag) is decided here and nowhere else. Rename a line in the app
# and only this file has to follow; add a scenario and nothing repeats a command string.
#
# paddev stays pure plumbing: sockets, plink, adb, files. This file is the vocabulary on top.

import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET

import pytest

import paddev as D

# Log text a scenario still depends on: only the one line that says the app went to the background
# and stopped polling. Everything else is read from the probe files.
WENT_BACKGROUND = "进入后台"

# Once the iPad has proved it is asleep, every later scenario says so at once. Six scenarios each
# paying the same 25s of ssh wake-up attempts turns a locked screen into a three-minute run.
_ASLEEP = {}


def tap_verdict(rep, ident):
    """读一份自点报告，说清它意味着什么；空字符串才是「真的按到了、也发出去了」。

    钩子找不到控件时不报错、只写 `found: 0`，`landed: false` 表示上面盖着别的东西，
    `sent: false` 表示控件没有处理函数。这三种以前都要调用方自己记得去看，
    忘了看就变成一条「没崩」的绿——判断只写在这一处，Pad.tap 默认就用它。
    """
    if not rep:
        return "自点钩子没有报告（%s）：App 没在跑，或者这一版没有自点口子" % ident
    if not rep.get("found"):
        return "找不到控件 %s：identifier 写错了、这一版没有它，或者界面还停在上一页" % ident
    if rep.get("landed") is False:
        return "控件 %s 在，但点没落到它身上：最上层是 %r" % (ident, rep.get("topmost"))
    if rep.get("sent") is False:
        return "控件 %s 在、也点到了，但没有处理函数（sent: false）" % ident
    return ""


def ui_verdict(rep, ident, before, after, field):
    """一次点击算不算真的做成了：钩子说点到了，**并且**探针说那个字段变了。

    只信钩子就是自证——钩子和被测的无障碍树在同一侧，控件换个位置、handler 挂空、界面上什么都没
    发生，钩子照样报 `sent: true`。二十六条 UI 用例曾经全都停在这一层，红了才知道，绿了不算数。
    这里要求第二个来源：点完之后 App 自己写下的数字必须跟点之前不一样，两种说法都对上才算过。
    """
    why = tap_verdict(rep, ident)
    if why:
        return why
    if before == after:
        return ("点到了 %s，但探针 %s 没变（还是 %r）：点到了不等于生效" % (ident, field, after))
    return ""


class Pad:
    """The iPad side: one app, one theme index, one log."""

    def __init__(self):
        self._docs = None
        self._mark = "00:00:00"

    @property
    def docs(self):
        if self._docs is None:
            self._docs = D.ipad_docs()
        return self._docs

    # ---------- lifecycle ----------

    def ready(self):
        """Put the app in the foreground with no leftover flags; skip with a reason if it cannot.

        A suspended app keeps its pid in `ps` yet stops polling the pick flag, and that silent
        sleep is exactly how "the theme did not follow" looked from the outside.
        """
        D.need_ipad()
        if _ASLEEP.get("reason"):
            pytest.skip(_ASLEEP["reason"])
        D.clear_flags(self.docs)
        self._mark = D.log_mark(self.docs)
        try:
            D.restart_app(self.docs, timeout=40)
        except subprocess.TimeoutExpired:
            # A hung plink means the device stopped answering mid-command, not that the app is
            # broken. Fail fast and say so: waiting out the default 90s per step just makes a
            # locked iPad look like a five-minute test run.
            pytest.skip(self._sleep("iPad 对启动命令 40 秒没回（锁屏休眠时会这样），解锁并保持亮屏后再跑"))
        if not D.app_running():
            pytest.skip(self._sleep("iPad 上的 App 起不来（锁屏时 iOS 会立刻挂起它），先把屏幕解锁再跑"))
        if WENT_BACKGROUND in self.log():
            # A cold start never writes 回到前台, so this line on its own cannot tell a
            # suspended app from one that SpringBoard put in the background for a moment
            # after `uiopen` and then brought forward again -- which is what happens on a
            # perfectly awake iPad, and it used to skip every scenario on one.
            # The log heartbeat is the honest answer; ask it before blaming the screen.
            if not D.app_awake(self.docs, self._mark):
                pytest.skip(self._sleep("iPad 的画面睡了或被锁着：重启之后 App 不再写日志"
                                        "（换肤轮询不会跑）。点亮屏幕、自动锁定设成永不，再跑"))
        return self

    @staticmethod
    def _sleep(reason):
        _ASLEEP["reason"] = reason
        return reason

    def restart(self):
        self._mark = D.log_mark(self.docs)
        D.restart_app(self.docs)
        assert D.app_running(), "重启之后 App 没起来"

    def running(self):
        return D.app_running()

    # ---------- themes ----------

    def theme_keys(self):
        return D.theme_keys()

    def art_for(self, key):
        return D.theme_bg(key)

    def pick(self, key):
        """Pick a theme the way the on-screen tile does: drop the flag, the app consumes it."""
        assert key in self.theme_keys(), "源码里没有主题 %s" % key
        self._mark = D.log_mark(self.docs)
        D.pick_theme(self.docs, key)
        assert D.app_running(), "选完 %s 之后 App 没了（选了皮肤就退出，背景当然不跟）" % key

    def tap(self, ident, segment=None, must_land=True, probe=None):
        """Press one control by accessibilityIdentifier and keep the app's report.

        `must_land` is on by default: a control that was not found, was covered by something else,
        or has no handler is a failure, not a report to look at later. Twenty-six UI cases ride on
        this hook, and a hook that answers "found: 0" while the scenario goes on to pass means the
        whole screen suite is measuring nothing but "the app did not crash". The three places that
        genuinely need to look at a missing control pass `must_land=False` and poll.

        `probe=(field, before)` adds the second source: after the tap the app's own probe field must
        have changed from `before`. A click that lands on a control whose handler does nothing looks
        identical to a working one from the hook's side, and `probe` is how a scenario tells them
        apart. Pass it wherever the tap is supposed to change something.
        """
        self._tap = D.tap(self.docs, ident, segment=segment)
        if must_land:
            why = tap_verdict(self._tap, ident)
            if why:
                raise AssertionError(why)
        if probe is not None and must_land:
            field, before = probe
            after = (D.ipad_state(self.docs) or {}).get(field)
            why = ui_verdict(self._tap, ident, before, after, field)
            if why:
                raise AssertionError(why)
        return self._tap

    def tapped(self):
        return getattr(self, "_tap", {})

    # ---------- language ----------

    def language(self):
        """(mode, speaks_chinese) as the app's probe reports it; (None, None) before it writes."""
        st = D.ipad_state(self.docs)
        if not st or "langMode" not in st:
            return None, None
        return st["langMode"], bool(st.get("zh"))

    def wait_language(self, mode, timeout=10.0):
        """Poll until the probe reports this mode — the switch rebuilds the root, so it lands late."""
        deadline = time.time() + timeout
        got = (None, None)
        while time.time() < deadline:
            got = self.language()
            if got[0] == mode:
                return got
            time.sleep(0.7)
        return got

    def choose_language(self, label):
        """Pick one segment of the language control by its label, the way a person reads it.

        A language change rebuilds the root and re-opens the sheet ~0.3s later, so the control is
        briefly absent; a person also cannot press a control that is not on screen yet. Retry
        instead of reporting "找不到控件" for a view that is simply being rebuilt.
        """
        segments = {"Auto": 0, "跟随系统": 0, "中文": 1, "English": 2}
        assert label in segments, "界面上没有 %r 这一段（只有 Auto / 中文 / English）" % label
        deadline = time.time() + 12
        while True:
            r = self.tap("langPick", segment=segments[label], must_land=False)
            if r.get("found"):
                return r
            if time.time() > deadline:
                return r
            time.sleep(1.5)

    def remembered(self):
        """The index the app wrote down, as text; empty when it never wrote one."""
        return D.theme_index(self.docs)

    def remembers(self, key, timeout=8.0):
        """True once the stored index equals this key's position in the theme table."""
        want = str(self.theme_keys().index(key))
        got = D.wait_index(self.docs, want, timeout)
        return got == want, got

    def repainted(self):
        """The theme and art the app says it is showing: (theme, art) or None before it writes.

        Reads the probe file, not the log: a log line is for people, and renaming it must not turn
        this scenario red.
        """
        st = D.ipad_state(self.docs)
        if not st or not st.get("theme"):
            return None
        return st["theme"], (st.get("bg") or "(不铺插画)")

    def waiting_for_theme(self, key, timeout=6.0):
        """True once the probe says this theme is the one on screen."""
        deadline = time.time() + timeout
        while time.time() < deadline:
            st = D.ipad_state(self.docs)
            if st.get("theme") == key:
                return True
            time.sleep(0.5)
        return False

    def painted(self):
        """The theme the view layer finished painting, or None when the app does not write it.

        `theme` is what the model picked; this is what the screen was built with. They differ
        exactly when a repaint did not happen, which is the failure a model-only probe cannot see.
        """
        return (D.ipad_state(self.docs) or {}).get("renderedTheme") or None

    def wait_painted(self, key, timeout=8.0):
        """True once the view layer reports this theme; False when the app never writes the field.

        A build without the field must not look green: the caller can tell "not yet" from "not
        written at all" by reading `painted()` first.
        """
        deadline = time.time() + timeout
        while time.time() < deadline:
            if self.painted() == key:
                return True
            time.sleep(0.5)
        return False

    def card_grey(self):
        """True when at least one card is drawn in the offline style, as the view reports it."""
        st = D.ipad_state(self.docs) or {}
        if "cardGrey" in st:
            return bool(st["cardGrey"])
        return None

    # ---------- device cards ----------

    def cards(self):
        """The pad cards the iPad is showing, as the probe reports them."""
        return (D.ipad_state(self.docs) or {}).get("devices") or []

    def wait_cards(self, present, timeout=15.0):
        """Wait until cards exist (`present=True`) or all of them are gone."""
        deadline = time.time() + timeout
        while time.time() < deadline:
            if bool(self.cards()) == present:
                return True
            time.sleep(1)
        return False

    def wait_online(self, online, timeout=15.0):
        """Wait until every card reports this online flag.

        A card is never deleted for silence — it stays and turns grey — so "the phone stopped" and
        "the card is gone" are different claims; only the flag says the first one.
        """
        deadline = time.time() + timeout
        while time.time() < deadline:
            cards = self.cards()
            if cards and all(bool(c.get("online")) == online for c in cards):
                return True
            time.sleep(1)
        return False

    # ---------- log ----------

    def log(self):
        """The log since this scenario started. Empty when the device stopped answering: this is
        only read to explain a failure, and explaining must never be what hangs the run."""
        try:
            return D.log_since(self.docs, self._mark)
        except subprocess.TimeoutExpired:
            return ""

    # ---------- installed bundle ----------

    def shipped_art(self):
        return D.shipped_art()

    def installed_art(self):
        return D.device_art()


class Phone:
    """The Android side: one app, one logcat tag, one focus state."""

    # How long a hierarchy may be reused without asking again. Every read is `uiautomator dump`
    # (1.6s) + `cat` (0.1s) on this handset; a scenario asks for the screen a dozen times, so
    # reading it again inside one step was most of the wall clock. Input clears it immediately.
    CACHE_TTL = 0.35

    # Same idea for the app's own snapshot: one `cat` is cheap, but a step that asks three times
    # should not cost three round trips. Input clears it, so a tap is never followed by the text
    # from before it.
    SNAP_TTL = 0.3
    # How old the file may be and still describe this moment. The app rewrites it on a 300 ms tick,
    # so anything older means the tick stopped (a killed process, another window on top) and the
    # caller has to fall back to a dump.
    SNAP_MAX_AGE = 2.0

    # Every Phone built in this process, so a run can total where its seconds went without
    # threading a statistics object through the step fixtures.
    INSTANCES = []

    def __init__(self):
        Phone.INSTANCES.append(self)
        self._serial = None
        self._raw = ""
        self._raw_ts = 0.0
        self._raw_focus = ""
        self._snap = []
        self._snap_desc = []
        self._snap_why = ""
        self._snap_ts = 0.0
        self._touch_at = 0.0
        # The last state the probe described, kept so the settle loop can hand it back without
        # asking the device twice for the same beat.
        self._probe = {}
        self._probe_ts = 0.0
        self._state_hint = ""
        self._dirty = True
        self.acc_off = False
        # Where the wall clock went: a scenario is a dozen reads of a 1.7s dump, and a claim about
        # "it is faster now" needs those numbers, not the total (which also moves with the device).
        self.n_dump = 0
        self.t_dump = 0.0
        self.t_move = 0.0

    @property
    def serial(self):
        if self._serial is None:
            self._serial = D.phone_serial()
        return self._serial

    def ready(self):
        """Bring the app to the front and start a clean logcat; skip with a reason otherwise.

        The screen has to be awake first: with the display off this ROM freezes the app, so its
        UDP listener stops replying while the process still exists — the probe stays empty and the
        failure would look like "the phone never got the theme" instead of "the phone was asleep".
        """
        if not self.awake():
            D.adb(self.serial, "shell", "input keyevent 224")   # KEYCODE_WAKEUP
            self._wait(lambda: self.awake(), 2.0)
        # On an AVD the service binds as a separate app process. If the activity resumes first,
        # checkAcc runs before onServiceConnected, sees no connected service, and pops the
        # accessibility dialog that blocks the card screen. Enable the switch and wait for the
        # service process to come up before raising the activity.
        if D.is_avd(self.serial) and D.accessibility_on(self.serial) == 0:
            if D.enable_accessibility(self.serial):
                self._wait(lambda: D.phone_running(self.serial), 8.0)
                time.sleep(1.5)
        if not self.in_front():
            self._start()
        if not self.in_front():
            pytest.skip("手机上的 App 起不到前台（顶层页面 %r，焦点里也没有它），换肤同步无从观察"
                        % (self.page() or "读不到"))
        self.home()
        self._dismiss_leftover_sheet()
        # The accessibility switch is off after every install (a new build clears it) and on this
        # ROM nothing on adb can put it back: ColorOS refuses `settings put secure` with
        # WRITE_SECURE_SETTINGS. An AVD does allow it, so the switch is turned on there — that is
        # the whole reason key-mapping work runs on an AVD first. On the phone, record the state
        # and keep going; the phone's own home screen already says what is missing, and the
        # pad-input layer is covered by the instrumented cases, which inject events.
        if self.acc() == 0 and D.is_avd(self.serial):
            # No kill here: the app rewrites `acc.json` on its own 3 s tick, and a restart in the
            # middle of `ready()` leaves the window animating, which is exactly when `uiautomator`
            # answers "could not get idle state" and the next assertion guesses.
            if D.enable_accessibility(self.serial):
                self._wait(lambda: self.acc() == 1, 8.0)
        if self.acc() == 0:
            self.acc_off = True
            print("\n  [phone] 无障碍关着：首页挂着提示条，手柄按键收不到（这条不阻断界面场景）")
        self.clear_events()
        return self

    def awake(self):
        """Whether the display is on. The probe answers this for free while the app is drawing: the
        tick only runs with a window attached, so a fresh `ui.json` means the screen cannot be off.
        `dumpsys power` costs 0.8 s on an AVD and that is what the fallback is for."""
        if self._probe_raw().get("texts") and self._fresh():
            return True
        out = D.adb(self.serial, "shell", "dumpsys power | grep mWakefulness")
        return "Awake" in (out or "")

    def _wait(self, cond, timeout):
        deadline = time.time() + timeout
        while time.time() < deadline:
            if cond():
                return True
            time.sleep(0.1)
        return False

    def home(self):
        """The home page, or False when the app could not be put there.

        BACK is not a way home: a `MapActivity` an earlier scenario left in the task comes back to
        the front instead of going away, and the next step then reads the home page's labels off
        the mapping page. `MainActivity` is `singleTask`, so one `am start` drops everything above
        it in the task and puts the home page in front; when that still does not happen the app is
        broken, and this says so instead of restarting it to hide it.
        """
        if self.page() == "MainActivity":
            return True
        self._start()
        return self.page() == "MainActivity"

    # App sheets a finished or killed run can leave on top of the home card.
    # The probe file lags the rebuilt card and still reports MainActivity under
    # one of these, so `home()` never notices the overlay; a fresh dump is the
    # only read that sees it. BACK closes the sheet without touching any pad.
    _SHEET_TITLES = ("这对用哪只右手柄", "Which right half")

    def _dismiss_leftover_sheet(self):
        """Close a sheet the previous run left open, before the next case asserts."""
        texts = [t for t, _, _ in self._texts(self._dump())]
        if any(t.startswith(self._SHEET_TITLES) for t in texts):
            self.back()
            self._settle(floor=0.3)

    def label(self):
        return D.phone_label(self.serial)

    # ---------- lifecycle ----------

    def in_front(self):
        """Whether our window is the one in front.

        The probe answers this for free while the app is drawing and focused, which is the state
        every step but the "go to the home screen" ones is in; `dumpsys` is two calls (0.4 s each)
        and only worth it when the app says it lost focus or has nothing to say.
        """
        snap = self._probe_raw()
        if self._fresh() and snap.get("page") and snap.get("focus"):
            return True
        return D.phone_focused(self.serial)

    def _start(self):
        """Raise the app and clear whatever sits on top of it.

        `am start` on an already-resumed app only hands the intent over: the window above it stays
        and every wake-up waits out its full timeout for a screen that is the settings page or a
        leftover install page. That is the state a run starts in after a manual poke at the phone,
        so dismiss the cover instead of waiting for it to leave.
        """
        # --activity-clear-top：上一条场景可能把 App 留在映射页或设置页，那时 `am start`
        # 只会把首页塞到它下面，屏幕还停在子页，「起不到前台」的判定就误判成本条用例跑不了。
        D.adb(self.serial, "shell",
              "am start -n com.jamlee.ds4ipad/.MainActivity --activity-clear-top")
        self.touched()
        for _ in range(3):
            if self._wait_front(2.0):
                break
            D.adb(self.serial, "shell", "input keyevent 4")
            self.touched()
        self._settle(floor=0.3)

    def _wait_front(self, timeout):
        deadline = time.time() + timeout
        while time.time() < deadline:
            if self.in_front():
                return True
            time.sleep(0.2)
        return False

    def to_background(self):
        D.adb(self.serial, "shell", "input keyevent 3")
        self.touched()
        time.sleep(0.6)

    def to_front(self):
        self.clear_events()
        self._start()
        time.sleep(1)

    def _kill_process(self):
        """Kill the app for real, and prove it died.

        `am force-stop` is the one kill this ROM allows: `am kill` is refused (the shell uid has no
        KILL_BACKGROUND_PROCESSES, and the refusal arrives as ordinary output, not as an error). It
        leaves the package stopped and the system answers that by taking the app's service out of the
        enabled list — `_repair_acc` puts it back, and that repair is what makes a device run
        unattended.

        The step used to look done while the app kept sending, so every "the card goes grey" scenario
        failed 15 s later as though the offline rule were broken. The kill is followed by a read of
        `pidof`, and a process that is still there fails the step.
        """
        self.to_background()
        D.adb(self.serial, "shell", "am", "force-stop", D.PHONE_PKG)
        if not self._wait(lambda: not D.phone_running(self.serial), 5.0):
            pytest.fail("App 还在跑（force-stop 没生效）：后面那些「卡片变灰」的断言验不出东西")

    def _repair_acc(self):
        """Put the accessibility switch back after a kill; fail when this machine cannot.

        An AVD and a rooted phone both let adb write the setting, and writing it is also what makes
        the system bind the service and start the app again — so this runs before `_start`, never
        where the app is meant to stay dead. A phone with no root has no way in, and there a person
        has to flip the switch; that is the one step of a device run such a phone cannot do alone.
        """
        if D.enable_accessibility(self.serial):
            return
        pytest.fail("App 被停之后无障碍开关被系统清掉了，这台机器没有 root，adb 补不回来："
                    "人手动打开（设置 → 无障碍 → 已下载的服务 → DSiPad）再重跑这一组")

    def restart(self):
        """Cold start: kill the process, wipe the probe, start again.

        Wiping matters: a theme the app wrote before the restart would answer for the run and the
        scenario would pass without the HELLO reunion ever happening.
        """
        self._kill_process()
        self._repair_acc()
        self.clear_events()
        self._start()
        if not self.in_front():
            pytest.skip("手机上的 App 重启后没回到前台（锁屏或被 ROM 拦了）")

    def stop(self):
        """Kill the app and leave it dead — the iPad then has nothing sending it pad state.

        No repair here: writing the switch back is what starts the app again. The next `restart`
        repairs it.
        """
        self._kill_process()

    # ---------- 界面 ----------

    def _dump(self):
        """The accessibility hierarchy, read once and reused until something changes it.

        This ROM answers the first call after a window change with the previous hierarchy — same
        texts, older bounds. A stale y is indistinguishable from "the button did nothing": tapping
        the mapping label where it used to sit hits the pad picture, the page never opens, and the
        report says the feature is broken. Measured 2026-12-09: 1542 while the label was at 1703.

        So the second read happens exactly where that bug lives — right after an input
        (`_dirty`), when the window may have just changed. Between inputs one read is enough,
        and a read taken a moment ago is reused: `screen()`/`has()`/`point_of()` in the same step
        used to pay 3.9s each, which is where a 50s scenario went.
        """
        now = time.monotonic()
        if (not self._dirty and self._raw
                and now - self._raw_ts < self.CACHE_TTL):
            return self._raw
        focus = self._focus() if self._dirty else ""
        raw = self._dump_once()
        if self._dirty and raw and focus != self._raw_focus:
            # 窗口换过（开了页、弹了框），这一份可能是上一窗的层级：再读一份。窗口没换的
            # 点击（原地刷新文字）只读一份，省下的 1.7 秒乘上一条场景里的十几个动作。
            time.sleep(0.2)
            again = self._dump_once()
            if again:
                raw = again
        if raw:
            self._raw, self._raw_ts, self._dirty = raw, time.monotonic(), False
            self._raw_focus = self._focus()
        return raw

    def _dump_once(self, tries=3):
        """Dump and read back, or say so.

        `uiautomator` refuses to dump while a window is animating ("could not get idle state")
        and leaves the previous file on the card. Reading that file anyway is how a scenario came
        to assert against the launcher while the app was in front: the failure then points at the
        product. Delete first, require the tool's own "dumped" line, and retry while the window
        settles.
        """
        out = ""
        for _ in range(tries):
            t0 = time.monotonic()
            out = D.adb(self.serial, "shell",
                        "rm -f /sdcard/dsipad-ui.xml; uiautomator dump /sdcard/dsipad-ui.xml")
            if "dumped" in (out or ""):
                raw = D.adb(self.serial, "shell", "cat /sdcard/dsipad-ui.xml")
                if raw.strip().startswith("<"):
                    self.n_dump += 1
                    self.t_dump += time.monotonic() - t0
                    return raw
            self.t_dump += time.monotonic() - t0
            time.sleep(0.3)
        raise AssertionError("uiautomator dump 连续 %d 次没成功（%r）：这一屏读不到，"
                             "后面的断言都会在猜" % (tries, (out or "").strip()[-200:]))

    def touched(self):
        """Anything that may have moved the screen: the next hierarchy must be read twice.

        `_touch_at` is the wall clock of that move. `_fresh` refuses a probe written before it, so
        a step that taps and then asks what is on screen is answered by the frame the tap produced,
        not by the frame it landed on — a sheet that opens is the common case, and reading the page
        underneath it made a step tap the label that called the sheet instead of the one inside it.
        """
        self._dirty = True
        self._snap_ts = 0.0
        self._touch_at = time.time()

    def _probe_raw(self):
        """The probe file as it stands, deduplicated for a moment only.

        `_settle` and `screen()` ask within the same step and both want the same read; one
        `phone.read` of `files/ui.json` is 65 ms on an AVD and a step must not pay for it twice. The
        50 ms window is short enough that the settle loop (60 ms apart) still sees every beat.
        """
        now = time.monotonic()
        if now - self._probe_ts < 0.05:
            return self._probe
        self._probe = D.phone_ui(self.serial) or {}
        self._probe_ts = now
        # Kept current here so `_settle` can compare against "the window the tap happened on"
        # without a read of its own: every probe read refreshes it.
        if self._fresh():
            self._state_hint = "%s%s" % (self._probe.get("page") or "?",
                                        "" if self._probe.get("focus") else "-")
        else:
            self._state_hint = ""
        return self._probe

    def _probe_now(self):
        """The probe file, but never one written before the last tap this Phone sent.

        The app publishes a frame the moment a window lays out or takes the focus, so the frame a
        tap produced is normally there within a few dozen milliseconds. This waits for that frame
        and no longer: past the deadline the file is a picture of the moment before the tap, and
        the caller is told so (`_fresh` is False) rather than being handed it as the answer.
        """
        self._probe_raw()
        if self._fresh():
            return self._probe
        deadline = time.monotonic() + 0.5
        while time.monotonic() < deadline:
            time.sleep(0.05)
            self._probe_ts = 0.0
            self._probe_raw()
            if self._fresh():
                return self._probe
        return self._probe

    def _fresh(self):
        """Whether the probe describes this moment rather than the one before the last tap.

        Two bounds, both needed: the file must be recent (`SNAP_MAX_AGE`), and it must be newer than
        the last tap this Phone sent. The age alone let a sheet's caller read the page behind the
        sheet for a whole two seconds, which is how a step ended up tapping 「清空全部」 on the page
        instead of 「清空」 in the dialog that page had just opened.
        """
        try:
            ts = float(self._probe.get("ts") or 0) / 1000.0
        except (TypeError, ValueError):
            return False
        now = time.time()
        return ts >= self._touch_at and 0 <= now - ts <= self.SNAP_MAX_AGE

    def _snapshot(self):
        """The app's own answer to "what is on screen", or [] when it has nothing to say.

        One read of `files/ui.json` instead of a `uiautomator` JVM. The file is rewritten by the
        app on a 300 ms tick while one of its windows is attached, so an entry older than
        `SNAP_MAX_AGE` is not a picture of this moment and is treated as absent — the caller then
        pays for a dump. Every read also carries the page it was written on, because a label found
        on the wrong page is a wrong tap.
        """
        now = time.monotonic()
        if now - self._snap_ts < self.SNAP_TTL:
            return self._snap
        snap = self._probe_now()
        self._snap_ts = now
        self._snap = []
        self._snap_desc = []
        if not snap.get("texts"):
            self._snap_why = "文件里没有文字（page=%r）" % (snap.get("page"),)
            return self._snap
        if not self._fresh():
            self._snap_why = "文件太旧（page=%r）" % (snap.get("page"),)
            return self._snap
        self._snap = [(str(t), int(x), int(y)) for t, x, y in snap.get("texts") or []]
        self._snap_desc = [(str(d), int(x), int(y)) for d, x, y in snap.get("desc") or []]
        return self._snap

    def screen(self):
        """屏幕上每一段文字和它的中心点。

        先读 App 自己写的 files/ui.json（一次 `cat`，约 0.15 s），读不到或太旧才退回
        `uiautomator` 的 dump（一次 1.7 s 手机、4.6 s AVD）。两条路给的是同一件事：用户真看到的
        文字和它的中心点；坐标不写死，布局一改也不会失效。
        """
        got = self._snapshot()
        if got:
            return got
        if os.environ.get("BDD_TIME") == "1":
            print("\n  [dump] %s — 退回 uiautomator" % (self._snap_why or "unknown"))
        return self._texts(self._dump())

    def desc_point(self, desc):
        """中心点 of the node carrying this exact content description, or None.

        A port-dialog row and the card's own chip both read "P1", so no text lookup can tell them
        apart; the dialog rows carry `slot:P1` as a description for exactly that reason.
        """
        if self._snapshot():
            for d, x, y in self._snap_desc:
                if d == desc:
                    return x, y
        a, b = self._raw_bounds(self._dump(), desc)
        if not a:
            return None
        return a, b

    @staticmethod
    def _raw_bounds(raw, desc):
        a, b = raw.find("<"), raw.rfind(">")
        if a < 0 or b < a:
            return None, None
        try:
            root = ET.fromstring(raw[a:b + 1])
        except ET.ParseError:
            return None, None
        for n in root.iter("node"):
            if (n.get("content-desc") or "").strip() != desc:
                continue
            m = re.search(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds") or "")
            if not m:
                continue
            x1, y1, x2, y2 = (int(v) for v in m.groups())
            return (x1 + x2) // 2, (y1 + y2) // 2
        return None, None

    @staticmethod
    def _texts(raw):
        a, b = raw.find("<"), raw.rfind(">")
        if a < 0 or b < a:
            return []
        try:
            root = ET.fromstring(raw[a:b + 1])
        except ET.ParseError:
            return []
        out = []
        for n in root.iter("node"):
            t = (n.get("text") or "").strip()
            m = re.search(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds") or "")
            if not t or not m:
                continue
            x1, y1, x2, y2 = (int(v) for v in m.groups())
            out.append((t, (x1 + x2) // 2, (y1 + y2) // 2))
        return out

    def has(self, *labels, contains=False):
        """屏幕上有没有这些字。contains 用于标题那种带着设备名的句子
        （「「Wireless Controller」指到哪一位」），按开头匹配会漏。

        A miss is where the snapshot could be wrong — it knows TextViews and content descriptions,
        not something painted on a canvas — so a miss is checked once more against a real dump.
        A hit needs no second opinion: the app read its own views a few hundred milliseconds ago.
        """
        def found(texts):
            if contains:
                return any(any(l in t for l in labels) for t in texts)
            return any(any(t.startswith(l) for l in labels) for t in texts)

        texts = [t for t, _, _ in self.screen()]
        if found(texts):
            return True
        if not self._snap:
            return False
        # The app had this screen a moment before the tap; its tick needs up to 300 ms to catch up.
        # One more read costs 0.1 s where a dump costs 1.7 s on the phone and 4.6 s on an AVD.
        #
        # A miss stays a miss after that: the probe lists every `TextView` and content description
        # in the window, and a step that asks whether something is *gone* is as common as one that
        # asks whether it arrived — a dump per negative answer made the suite slower than before.
        # The dump still runs when the snapshot is missing, stale or empty, which is what a window
        # that paints its own text looks like.
        #
        # Polled inside the same 0.25 s window instead of sleeping all of it: a label that is there
        # answers on the first beat, and only a genuine absence pays the whole window.
        deadline = time.monotonic() + 0.25
        while time.monotonic() < deadline:
            time.sleep(0.06)
            self._snap_ts = 0.0
            if found([t for t, _, _ in self._snapshot()]):
                return True
        return False

    def point_of(self, label):
        """某段文字在屏幕上的中心点，找不到返回 None。熄屏之后要靠它记住按钮原来的位置。"""
        for t, x, y in self.screen():
            if t.startswith(label):
                return x, y
        return None

    def tap_at(self, xy):
        D.adb(self.serial, "shell", "input tap %d %d" % xy)
        self.touched()
        self._settle()

    def _focus(self):
        t0 = time.monotonic()
        out = D.adb(self.serial, "shell", "dumpsys window | grep mCurrentFocus") or ""
        self.t_move += time.monotonic() - t0
        return out

    def _snap_page(self):
        """Which page the app is showing, from its own probe file: 0.10 s against 0.40 s for a
        `dumpsys window` call.

        The file also names the dialog on top, so "the window changed and then stopped changing"
        works for a sheet exactly as it does for a page. Empty when the app wrote nothing — a
        killed process, or a build from before this file existed — and then the caller pays for
        dumpsys.
        """
        snap = self._probe_now()
        if not self._fresh():
            return ""
        if not snap.get("focus"):
            return ""            # attached but behind something else: not "in front"
        return str(snap.get("page") or "")

    def _state(self):
        """The window as a value that changes when the screen does, for the settle loop.

        Empty only when the probe is stale or absent, which is when a `dumpsys` is worth its 0.4 s.
        """
        self._probe_raw()
        return self._state_hint

    def _settle(self, floor=0.15, cap=1.2):
        """等窗口停下来，别用一个固定的 sleep 猜它停没停。

        `input tap` 在 App 反应之前就返回了，所以总得等一下；但一次固定 `sleep(1.0)`，乘上
        一条场景里十几个动作，就是十几秒纯等待。读窗口名只要 0.1s，连续两次读到的窗口名一样，
        在这台机器上就够当「动画完了」用了。The floor only has to outlast the start of the
        transition: the loop below keeps polling until the window name stops changing.

        A tap costs two reads 0.06 s apart: a window that has not started moving yet looks exactly
        like one that never will, and the second read is what tells them apart.
        """
        time.sleep(floor)
        last = self._state() or self._focus()
        while cap > 0:
            time.sleep(0.06)
            now = self._state() or self._focus()
            if now == last:
                return
            last = now
            cap -= 0.06

    PAGE = {"首页": "MainActivity", "映射页": "MapActivity", "设置页": "SettingsActivity",
            "主题页": "ThemeActivity", "运行日志页": "LogActivity"}

    def page(self):
        """当前这一页是谁（Activity 简名）。映射页的文字读不进无障碍树，只能看窗口名。
        窗口名长这样：com.jamlee.ds4ipad/com.jamlee.ds4ipad.MapActivity；不是本 App 就返回空。"""
        snap = self._snap_page()
        if snap:
            return snap
        out = D.adb(self.serial, "shell", "dumpsys window | grep mCurrentFocus")
        m = re.search(r"com\.jamlee\.ds4ipad/(?:com\.jamlee\.ds4ipad\.)?([A-Za-z]+)", out or "")
        if m:
            return m.group(1)
        # A window starting up or going away has no component in `mCurrentFocus` for a moment.
        # Asking again beats reporting "not on any page", which reads as a wrong tap.
        time.sleep(0.15)
        out = D.adb(self.serial, "shell", "dumpsys window | grep mCurrentFocus")
        m = re.search(r"com\.jamlee\.ds4ipad/(?:com\.jamlee\.ds4ipad\.)?([A-Za-z]+)", out or "")
        return m.group(1) if m else ""

    def front(self):
        """把 App 拉到前台（桌面、别的 App 都算不在）。"""
        D.adb(self.serial, "shell", "input keyevent 224")
        D.adb(self.serial, "shell",
              "monkey -p com.jamlee.ds4ipad -c android.intent.category.LAUNCHER 1")
        self.touched()
        self._wait_front(6.0)
        self._settle(floor=0.3)

    def back(self):
        """系统返回键。设置页、日志页都没有自己的返回按钮，只能按这个。"""
        D.adb(self.serial, "shell", "input keyevent 4")
        self.touched()
        self._settle(floor=0.2)

    def press_center(self, ms):
        """在屏幕中间按住 ms 毫秒。熄屏那一层只能靠长按退出，没有可点的控件。"""
        w, h = 540, 1140          # 1080x2280 的中段，避开顶部状态栏和底部提示条
        D.adb(self.serial, "shell", "input swipe %d %d %d %d %d" % (w, h, w, h, ms))
        self.touched()
        self._settle(floor=0.3)

    def wait(self, *labels, timeout=8.0, contains=False):
        """Poll the screen until the labels arrive. The cadence is this short because one probe read
        is 65 ms on an AVD: sleeping longer than the read throws away the speed the probe bought."""
        deadline = time.time() + timeout
        while time.time() < deadline:
            if self.has(*labels, contains=contains):
                return True
            time.sleep(0.2)
        return False

    def tap(self, *labels):
        """按文字点。同一个按钮中文/English 两套文案都传进来：App 跟系统语言走，用例不该假定哪一种。"""
        for t, x, y in self.screen():
            if any(t.startswith(l) for l in labels):
                D.adb(self.serial, "shell", "input tap %d %d" % (x, y))
                self.touched()
                self._settle()
                return True
        return False

    def tap_exact(self, *labels):
        """按整段文字点。对话框的标题常常以它自己的按钮开头（「清空全部连招」对「清空」），
        前缀匹配会点到标题上：那一下什么都不发生，弹层还开着，看着就像按钮没接上。"""
        for t, x, y in self.screen():
            if t.strip() in labels:
                D.adb(self.serial, "shell", "input tap %d %d" % (x, y))
                self.touched()
                self._settle()
                return True
        return False


    # ---------- 手填地址 ----------

    def unbind(self):
        """退回到「没绑 iPad」那一屏。绑着就点「重设」，本来就在扫描界面就什么都不做。
        返回 True 表示现在停在扫描界面。"""
        if self.has(*("扫描局域网里的 iPad", "Scan for iPad")):
            return True
        if not self.tap(*("重设", "Reset")):
            return False
        return self.wait(*("扫描局域网里的 iPad", "Scan for iPad"), timeout=8.0)

    def fill_address(self, text):
        """点开「手动填写地址」，往第一格（iPad 地址）里填字。

        走的是人手的路：点开入口、点进地址格、光标挪到末尾、退格清空、再敲字。敲字用
        `input text`——这台 ROM 上它和键码都一样，点号出来是全角「。」，那正是中文输入法
        用户手填时看到的东西；要紧的是 App 自己把它清回「.」。
        """
        if not self.has("← 返回扫描", "Back to scan"):
            # 入口按钮只在扫描列表那一层出现。上一次手工尝试可能已经把这层打开了，
            # 那时再去找入口只会扑空——真要点的是地址格。
            if not self.tap(*("手动填写地址", "Enter address manually")):
                return False
        fields = self.edit_fields()
        if not fields:
            return False
        x, y = fields[0]
        self.tap_xy(x, y)
        D.adb(self.serial, "shell", "input keyevent 123")       # 光标移到末尾
        D.adb(self.serial, "shell", "input keyevent " + " ".join(["67"] * 24))
        D.adb(self.serial, "shell", "input text %s" % text)
        time.sleep(1.2)
        # 收起键盘：不收起的话「连接」按钮可能被键盘盖住，点下去落在键盘上
        D.adb(self.serial, "shell", "input keyevent 4")
        time.sleep(0.8)
        return True

    def edit_fields(self):
        """屏幕上的输入框（按出现顺序）：返回 [(中心x, 中心y)]。地址格在前、端口格在后。"""
        D.adb(self.serial, "shell", "uiautomator dump /sdcard/dsipad-ui.xml >/dev/null 2>&1")
        raw = D.adb(self.serial, "shell", "cat /sdcard/dsipad-ui.xml")
        a, b = raw.find("<"), raw.rfind(">")
        if a < 0 or b < a:
            return []
        try:
            root = ET.fromstring(raw[a:b + 1])
        except ET.ParseError:
            return []
        out = []
        for n in root.iter("node"):
            if n.get("class") != "android.widget.EditText":
                continue
            m = re.search(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds") or "")
            if not m:
                continue
            x1, y1, x2, y2 = (int(v) for v in m.groups())
            out.append(((x1 + x2) // 2, (y1 + y2) // 2))
        return out

    def address_field(self):
        """地址格里现在写着什么。只用于「敲进去的字有没有落进这一格」，
        断言能不能连上要看 bound_addr（真正发包用的是 prefs 那一份）。"""
        D.adb(self.serial, "shell", "uiautomator dump /sdcard/dsipad-ui.xml >/dev/null 2>&1")
        raw = D.adb(self.serial, "shell", "cat /sdcard/dsipad-ui.xml")
        a, b = raw.find("<"), raw.rfind(">")
        if a < 0 or b < a:
            return ""
        try:
            root = ET.fromstring(raw[a:b + 1])
        except ET.ParseError:
            return ""
        for n in root.iter("node"):
            if n.get("class") == "android.widget.EditText":
                return (n.get("text") or "").strip()
        return ""

    def bound_addr(self):
        """App 自己记下的 iPad 地址（prefs 里那一份）。手填那条路走完，这里必须是清干净的点分地址。"""
        return self.prefs("ip")

    def prefs(self, key):
        """prefs 里某一项的值。设置页那几条断言要的是「真的落盘了」，
        看界面只能说明这一刻画出来了，看 prefs 才知道下次打开还在不在。"""
        out = D.phone.read(self.serial, "shared_prefs/ds4ipad.xml")
        m = re.search(r'name="%s">([^<]*)<' % key, out or "")
        return m.group(1) if m else ""

    # ---------- 设置页 ----------

    LY = {"follow": "auto", "跟随系统": "auto", "Follow system": "auto",
          "中文": "zh", "English": "en"}
    LY_NAME = {"auto": "跟随系统", "zh": "中文", "en": "English"}

    def settings_language(self):
        """设置页「界面语言」这一行现在写着哪一档（auto / zh / en）。认不出返回空。

        三个档位的文案是写死的（"跟随系统"/"中文"/"English"），不跟当前界面语言变，
        所以界面上是哪一档就读得出来；只看整行等值，不去匹配那句带三个档位的说明文字。
        """
        for t, _, _ in self.screen():
            v = self.LY.get(t)
            if v:
                return v
        return ""

    def set_language(self, want):
        """点「界面语言」那一行把它转到想要的那一档。按值点，不按标题点——
        卡片上那句说明文字里也带着「English」，按文字找会点到说明上，什么都不会发生。"""
        for _ in range(4):
            if self.settings_language() == want:
                return True
            for t, x, y in self.screen():
                if t in self.LY:
                    D.adb(self.serial, "shell", "input tap %d %d" % (x, y))
                    time.sleep(0.8)
                    break
            else:
                return False
        return self.settings_language() == want

    def open_settings(self):
        """从首页点齿轮进设置页。首页不在前台先拉回来。

        齿轮现在是画出来的图标按钮，没有「⚙」文字了：按它的 content description 找中心点，
        再退回到按文字「设置 / Settings」找。"""
        if self.page() != "MainActivity":
            self.front()
            self.home()
        tapped = False
        for desc in ("设置", "Settings"):
            pt = self.desc_point(desc)
            if pt:
                self.tap_xy(*pt)
                tapped = True
                break
        if not tapped and not self.tap("设置", "Settings"):
            return False
        return self.wait_page("SettingsActivity")

    def wait_page(self, name, timeout=8.0):
        deadline = time.time() + timeout
        while time.time() < deadline:
            if self.page() == name:
                return True
            time.sleep(0.4)
        return False

    # ---------- probe ----------

    def state(self):
        """The phone's own report: theme, source, ts. {} when the probe never wrote."""
        return D.phone_state(self.serial)

    def page_state(self):
        """映射页自己报的状态：tab / map / saved。这一页读不到无障碍树，只能看这个。"""
        return D.phone_page_state(self.serial)

    def cfg_ip(self):
        """The address the phone is set to send to. "127.0.0.1" means it is talking to itself:
        a killed instrumented run left it there, and every cross-machine scenario would fail as
        "the phone never got the theme" with a healthy card on screen."""
        return D.phone_cfg_ip(self.serial)

    def acc(self):
        """App 自己那份「无障碍开没开」：1 / 0，没写过返回 None。
        提示条按它亮灭，所以它必须和系统真值一致；不一致时提示就是假信号。"""
        o = D.phone_acc(self.serial)
        if not isinstance(o, dict) or "on" not in o:
            return None
        try:
            return int(o["on"])
        except (TypeError, ValueError):
            return None

    def tap_xy(self, x, y, settle=0.9):
        """按屏幕坐标点：映射页的按钮没有文字可点，只能用坐标。坐标是从这一页的布局算的，
        点错了会当场红（后面的断言读不到预期值），不会假绿。

        `settle` 是等多久的上限，不是固定等待：`input tap` 在 App 反应之前就返回了，但把
        1.2 秒写死乘上一条场景里十几次点击就是十几秒纯睡。窗口名不再变就走，剩下的交给
        `_dump`——`uiautomator dump` 自己会等窗口 idle，它才是真正的「画完了」判据。"""
        D.adb(self.serial, "shell", "input tap %d %d" % (x, y))
        self.touched()
        self._settle(floor=0.25, cap=settle)

    def clear_events(self):
        """Start of scenario: wipe logcat and the probe, so an old write cannot answer for this run.

        `ui.json` goes too: it is rewritten by a tick inside the app, and a file left by the
        previous process would otherwise describe the screen of a run that already ended.
        """
        D.adb(self.serial, "shell", "logcat", "-c")
        D.phone.remove(self.serial, "files/state.json", "files/ui.json")
        self._snap_ts = 0.0

    def events(self):
        return D.phone_theme_events(self.serial)

    def got(self, key, timeout=8.0):
        """True once the phone reports it received this theme, whether or not it repainted.

        Waits, because arrival is allowed to be late: after an iPad restart the phone is unknown
        until its next HELLO (5s), and the theme is re-sent then. A single read made that race look
        like "the phone never got it".
        """
        deadline = time.time() + timeout
        while time.time() < deadline:
            if self.state().get("theme") == key:
                return True
            time.sleep(1)
        return False

    def applied(self, key, timeout=8.0):
        """True once the phone says it switched, not merely that the packet arrived."""
        deadline = time.time() + timeout
        while time.time() < deadline:
            st = self.state()
            if st.get("theme") == key and st.get("source") != "ipad-recv":
                return True
            time.sleep(1)
        return False
