# Semantic layer for the BDD suite: Pad and Phone speak in theme actions, not in ssh and adb.
#
# A step asks "pick jianqi" or "which theme do you remember"; how that is spelled on the wire (a
# flag file, a log line, a logcat tag) is decided here and nowhere else. Rename a line in the app
# and only this file has to follow; add a scenario and nothing repeats a command string.
#
# paddev stays pure plumbing: sockets, plink, adb, files. This file is the vocabulary on top.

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

    def tap(self, ident, segment=None):
        """Press one control by accessibilityIdentifier and keep the app's report."""
        self._tap = D.tap(self.docs, ident, segment=segment)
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
            r = self.tap("langPick", segment=segments[label])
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

    def __init__(self):
        self._serial = None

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
        D.adb(self.serial, "shell", "input keyevent 224")   # KEYCODE_WAKEUP
        time.sleep(1.5)
        if not self.in_front():
            self._start()
        if not self.in_front():
            pytest.skip("手机上的 App 起不到前台（锁屏或被 ROM 拦了），换肤同步无从观察")
        self.home()
        # Installing a new build clears the accessibility switch, and the app opens on a dialog
        # saying so. Without this check every later assertion fails as "no theme", "no card" — a
        # device-setup problem dressed up as a product bug.
        if self.has("需要打开无障碍", "Accessibility needed"):
            pytest.skip("手机刚装过新版本，无障碍开关被系统清掉了：在手机上点「去打开」→ 设置 → "
                        "无障碍 → 已下载的服务 → DSiPad，再重跑")
        self.clear_events()
        return self

    def home(self):
        """退到首页。上一轮可能把手机留在映射页/设置页，前置依赖「首页上有什么」的用例
        会因此假红——那是在怪上一个用例，不是在怪产品。退不回去就明确失败。"""
        for _ in range(4):
            if self.page() == "MainActivity":
                return True
            if not self.page():
                self.front()
                continue
            self.back()
        return self.page() == "MainActivity"

    def label(self):
        return D.phone_label(self.serial)

    # ---------- lifecycle ----------

    def in_front(self):
        return D.phone_focused(self.serial)

    def _start(self):
        D.adb(self.serial, "shell", "am start -n com.jamlee.ds4ipad/.MainActivity")
        time.sleep(3)

    def to_background(self):
        D.adb(self.serial, "shell", "input keyevent 3")
        time.sleep(2)

    def to_front(self):
        self.clear_events()
        self._start()
        time.sleep(1)

    def restart(self):
        """Cold start: kill the process, wipe the probe, start again.

        Wiping matters: a theme the app wrote before the restart would answer for the run and the
        scenario would pass without the HELLO reunion ever happening.
        """
        D.adb(self.serial, "shell", "am force-stop %s" % D.PHONE_PKG)
        time.sleep(1)
        self.clear_events()
        self._start()
        if not self.in_front():
            pytest.skip("手机上的 App 重启后没回到前台（锁屏或被 ROM 拦了）")

    def stop(self):
        """Kill the app and leave it dead — the iPad then has nothing sending it pad state."""
        D.adb(self.serial, "shell", "am force-stop %s" % D.PHONE_PKG)
        time.sleep(1)

    # ---------- 界面 ----------

    def screen(self):
        """屏幕上每一段文字和它的中心点。读 uiautomator 的 dump，不猜坐标：布局一改坐标全废，
        文字是用户真看到的东西，用例按它点才和人的操作对得上。"""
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
            t = (n.get("text") or "").strip()
            m = re.search(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds") or "")
            if not t or not m:
                continue
            x1, y1, x2, y2 = (int(v) for v in m.groups())
            out.append((t, (x1 + x2) // 2, (y1 + y2) // 2))
        return out

    def has(self, *labels, contains=False):
        """屏幕上有没有这些字。contains 用于标题那种带着设备名的句子
        （「「Wireless Controller」指到哪一位」），按开头匹配会漏。"""
        texts = [t for t, _, _ in self.screen()]
        if contains:
            return any(any(l in t for l in labels) for t in texts)
        return any(any(t.startswith(l) for l in labels) for t in texts)

    def point_of(self, label):
        """某段文字在屏幕上的中心点，找不到返回 None。熄屏之后要靠它记住按钮原来的位置。"""
        for t, x, y in self.screen():
            if t.startswith(label):
                return x, y
        return None

    def tap_at(self, xy):
        D.adb(self.serial, "shell", "input tap %d %d" % xy)
        time.sleep(1.0)

    PAGE = {"首页": "MainActivity", "映射页": "MapActivity", "设置页": "SettingsActivity",
            "主题页": "ThemeActivity", "运行日志页": "LogActivity"}

    def page(self):
        """当前这一页是谁（Activity 简名）。映射页的文字读不进无障碍树，只能看窗口名。
        窗口名长这样：com.jamlee.ds4ipad/com.jamlee.ds4ipad.MapActivity；不是本 App 就返回空。"""
        out = D.adb(self.serial, "shell", "dumpsys window | grep mCurrentFocus")
        m = re.search(r"com\.jamlee\.ds4ipad/(?:com\.jamlee\.ds4ipad\.)?([A-Za-z]+)", out or "")
        return m.group(1) if m else ""

    def front(self):
        """把 App 拉到前台（桌面、别的 App 都算不在）。"""
        D.adb(self.serial, "shell", "input keyevent 224")
        D.adb(self.serial, "shell",
              "monkey -p com.jamlee.ds4ipad -c android.intent.category.LAUNCHER 1")
        time.sleep(3.0)

    def back(self):
        """系统返回键。设置页、日志页都没有自己的返回按钮，只能按这个。"""
        D.adb(self.serial, "shell", "input keyevent 4")
        time.sleep(1.2)

    def press_center(self, ms):
        """在屏幕中间按住 ms 毫秒。熄屏那一层只能靠长按退出，没有可点的控件。"""
        w, h = 540, 1140          # 1080x2280 的中段，避开顶部状态栏和底部提示条
        D.adb(self.serial, "shell", "input swipe %d %d %d %d %d" % (w, h, w, h, ms))
        time.sleep(1.5)

    def wait(self, *labels, timeout=8.0, contains=False):
        deadline = time.time() + timeout
        while time.time() < deadline:
            if self.has(*labels, contains=contains):
                return True
            time.sleep(0.5)
        return False

    def tap(self, *labels):
        """按文字点。同一个按钮中文/English 两套文案都传进来：App 跟系统语言走，用例不该假定哪一种。"""
        for t, x, y in self.screen():
            if any(t.startswith(l) for l in labels):
                D.adb(self.serial, "shell", "input tap %d %d" % (x, y))
                time.sleep(1.0)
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
        out = D.adb(self.serial, "shell",
                    "run-as %s cat shared_prefs/ds4ipad.xml" % D.PHONE_PKG)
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
        """从首页点齿轮进设置页。首页不在前台先拉回来。"""
        if self.page() != "MainActivity":
            self.front()
            self.home()
        if not self.tap("⚙"):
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

    def tap_xy(self, x, y, settle=0.9):
        """按屏幕坐标点：映射页的按钮没有文字可点，只能用坐标。坐标是从这一页的布局算的，
        点错了会当场红（后面的断言读不到预期值），不会假绿。"""
        D.adb(self.serial, "shell", "input tap %d %d" % (x, y))
        time.sleep(settle)

    def clear_events(self):
        """Start of scenario: wipe logcat and the probe, so an old write cannot answer for this run."""
        D.adb(self.serial, "shell", "logcat", "-c")
        D.adb(self.serial, "shell",
              "run-as %s rm -f files/state.json 2>/dev/null" % D.PHONE_PKG)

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
