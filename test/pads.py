"""The interface a case uses to hold a simulated pad.

Nothing above this module types an adb string or parses a log line: a case asks for a slot, presses
a control, and asks the system what it sees. That is the whole contract, and it is deliberately
smaller than what the tool can do.

Three layers, in the order a failure travels:

    a case            pad.press("cross", hold=260)
    this module       one broadcast line + one JSON readback + dumpsys input
    the app           a kernel input device at /dev/uinput

Two rules make the results mean something:

* ask the *system* what it sees (`classify`, `key_state`, `abs_state`), not the tool's own readback:
  the readback only proves we wrote bytes;
* hold a control longer than one frame tick. The product samples every 200 ms, so a 20 ms tap can
  legitimately reach nothing, and that failure reads as a dead pad.

An absent laboratory is a skip with a reason, never a pass:

    lab = pads.lab()                 # raises pads.Absent
    with lab.slot("ds4") as pad:     # attached on enter, detached on exit, always
        pad.tap("cross")

Exit codes for the CLI in `uipad.py` follow the same idea: 2 is "the environment is not here", 3 is
"the pads cannot exist on this machine".
"""
import json
import os
import re
import shutil
import subprocess
import time

PKG = "com.jamlee.simpad"
RECEIVER = PKG + "/.SimReceiver"
ACTION = PKG + ".CMD"

# Vendor and product are how the system identifies a pad, so a case matches on these and never on an
# input device number -- those are recycled between runs.
IDS = {
    "ds4": ("0x054c", "0x09cc"),
    "xbox": ("0x045e", "0x0b12"),
    "joycon_l": ("0x057e", "0x2006"),
    "joycon_r": ("0x057e", "0x2007"),
    "joycon2_l": ("0x057e", "0x2067"),
    "joycon2_r": ("0x057e", "0x2066"),
}

LAYOUT = {
    "ds4": "Vendor_054c_Product_09cc.kl",
    "xbox": "Vendor_045e_Product_0b12.kl",
}


class Absent(Exception):
    """The laboratory is not here. The message is the skip reason, so keep it specific."""


def adb():
    """The adb binary: ADB wins, then PATH. One place, so `uipad.py` and the cases cannot disagree."""
    return os.environ.get("ADB") or shutil.which("adb") or "adb"


def _device_serials():
    """Adb serials that answer as devices, in the order adb lists them."""
    out = _run([adb(), "devices"])
    return [l.split("\t")[0].strip() for l in out.splitlines()
            if l.strip().endswith("device") and "\t" in l]


def _pinned_serial():
    """The serial `ANDROID_SERIAL` names, when adb actually sees it; "" otherwise."""
    want = (os.environ.get("ANDROID_SERIAL") or "").strip()
    return want if want in _device_serials() else ""


def _is_emulator(serial):
    """Whether this serial is an emulator, asked of the device rather than of its name."""
    qemu = _run([adb(), "-s", serial, "shell", "getprop", "ro.kernel.qemu"]).strip()
    chars = _run([adb(), "-s", serial, "shell", "getprop", "ro.build.characteristics"]).strip().lower()
    return qemu == "1" or chars == "emulator"


def _is_local_avd(serial):
    """An emulator started on this machine: `emulator-5556`. A lab AVD arrives as `host:port`."""
    return serial.startswith("emulator-")


def _may_drive(serial):
    """Whether the bench may be driven on this serial.

    A local AVD is out, with no override: it shares a userdata image with the lab's Android10 and its
    status bar is a different thickness, so a green there would be read as a verdict about a machine
    nobody chose. The rule lives in `AGENTS.local.md`.
    """
    return not _is_local_avd(serial)


def absent_reason():
    """Why a case cannot run, or None when it can."""
    if not (os.environ.get("ADB") or shutil.which("adb")):
        return "adb 不在 PATH"
    emu = [s for s in _device_serials() if _is_emulator(s)]
    usable = [s for s in emu if _may_drive(s)]
    pinned = _pinned_serial()
    if pinned in usable:
        serial = pinned
    elif usable:
        serial = usable[0]
    elif emu:
        return "%s 是本机 AVD，不进测试（AGENTS.local.md）：AVD 用实验室的 Android10" % emu[0]
    else:
        return "adb 上没有运行中的模拟器（本工具要 root 与 /dev/uinput，零售机不适用）"
    caps = _run([adb(), "-s", serial, "shell", "ls -l /dev/uinput"])
    if "uinput" not in caps:
        return "%s 上没有 /dev/uinput" % serial
    if "rw-rw-rw" not in caps:
        return "/dev/uinput 权限不足：先跑 python test\\uipad.py prep"
    packages = _run([adb(), "-s", serial, "shell", "pm list packages " + PKG])
    if PKG not in packages:
        return "%s 上没装 %s：gradlew :simpad:assembleDebug 后 python test\\uipad.py install <apk>" % (
            serial, PKG)
    return None


def _run(cmd, timeout=60, want=None):
    p = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout)
    if p.returncode != 0:
        if want:
            raise Absent(want)
        raise RuntimeError((p.stderr or p.stdout).strip() or " ".join(cmd))
    return p.stdout


def lab(serial=None):
    """The laboratory, or Absent with a reason. Call it once per module."""
    reason = absent_reason()
    if reason:
        raise Absent(reason)
    return Lab(serial)


class Lab:
    """The emulator and the app on it."""

    def __init__(self, serial=None):
        self.serial = serial or self._pick()
        self._prep()

    @staticmethod
    def _pick():
        emu = [s for s in _device_serials() if _is_emulator(s)]
        usable = [s for s in emu if _may_drive(s)]
        pinned = _pinned_serial()
        if pinned in usable:
            return pinned
        if usable:
            return usable[0]
        if emu:
            raise Absent("%s 是本机 AVD，不进测试（AGENTS.local.md）：AVD 用实验室的 Android10"
                         % emu[0])
        raise Absent("adb 上没有运行中的模拟器")

    def _prep(self):
        """Root, a writable /dev/uinput, and a process that stays up.

        A pad lives exactly as long as the process that created it: the device is a file descriptor,
        and Android reaps an idle process within seconds of a broadcast finishing. The screen is what
        holds the process, so it is opened here rather than asked of the caller.
        """
        self.sh("chmod 666 /dev/uinput", want="/dev/uinput 不存在，这个镜像没有编 uinput")
        self.sh("setenforce 0", want="SELinux 关不掉")
        self.sh("am start -n %s/.MainActivity" % PKG, want="%s 启动不了" % PKG)
        for _ in range(40):
            if self.pid():
                return
            time.sleep(0.1)
        raise Absent("%s 的进程起不来（屏幕被别的应用占了？）" % PKG)

    def pid(self):
        """`""` when it is not running. `pidof` exits 1 for "no such process", which is an answer,
        not a failure: the retry loop above asks before the app has had time to come up."""
        try:
            return self.sh("pidof " + PKG).strip()
        except RuntimeError:
            return ""

    def sh(self, cmd, want=None):
        return _run([adb(), "-s", self.serial, "shell", cmd], want=want)

    def send(self, line):
        """One line of verbs; returns the app's readback as a dict."""
        # The device shell would read a bare ';' as a separator, so the line goes across quoted once.
        quoted = "'" + line.replace("'", "'\\''") + "'"
        self.sh("am broadcast -n %s -a %s --es cmd %s" % (RECEIVER, ACTION, quoted),
                want="广播发不出去：%s 装了吗" % PKG)
        return self.state()

    def state(self):
        raw = self.sh("cat /data/data/%s/files/simpad.json 2>/dev/null" % PKG)
        text = raw.strip().splitlines()[-1] if raw.strip() else ""
        if not text:
            raise Absent("还没有回读：先发一条命令")
        doc = json.loads(text)
        # The file outlives the process that wrote it, so a readback claiming an attached pad may be
        # describing a device the kernel has already taken away. The pid is what tells them apart.
        if doc.get("pid") and str(doc["pid"]) != self.pid():
            raise Absent("%s 的进程换了（%s -> %s），手柄随进程消失，重新 attach"
                         % (PKG, doc["pid"], self.pid()))
        if not doc.get("ok", False):
            raise AssertionError("工具拒绝了这条命令：%s" % doc.get("err", ""))
        return doc

    def slot(self, model="ds4", n=1):
        """A slot attached for the length of a `with`, detached whatever happens inside."""
        return Slot(self, model, n)

    def devices(self):
        """The kernel's view: {name: {'path': ..., 'keys': [...], 'axes': [...]}}."""
        text = self.sh("getevent -pl 2>/dev/null")
        return parse_getevent(text)

    def pads(self, model):
        """Every device the system holds for this model, as a list.

        One slot is one device: two pads of the same model differ only by `Location`, and a tool
        that forgets to set it ends up with four slots the framework counts as two devices.
        """
        vendor, product = IDS[model]
        out = []
        for dev in parse_dumpsys_input(self.sh("dumpsys input")):
            ident = dev.get("Identifier", "")
            if "vendor=%s" % vendor in ident and "product=%s" % product in ident:
                out.append(dev)
        return out

    def classify(self, model, wait=3.0):
        """How the system classified our pad, or None when it is not attached.

        The interesting failures live here: a device with no keys is a keyboard, and a pad whose
        layout is not the model's own maps every button one position off.

        Waits, because the kernel takes a device instantly and InputReader notices it a moment later;
        asking once right after `attach` answers "no pad" about a pad that exists.
        """
        vendor, product = IDS[model]
        deadline = time.time() + wait
        while True:
            for dev in parse_dumpsys_input(self.sh("dumpsys input")):
                ident = dev.get("Identifier", "")
                if "vendor=%s" % vendor in ident and "product=%s" % product in ident:
                    return dev
            if time.time() >= deadline:
                return None
            time.sleep(0.1)

    def close(self):
        self.send("detach 1; detach 2; detach 3; detach 4")


class Slot:
    """One attached pad. `with` attaches and detaches; the methods are the verbs."""

    def __init__(self, lab, model, n):
        self.lab = lab
        self.model = model if model in IDS else "ds4"
        self.n = n

    def __enter__(self):
        self.lab.send("attach %d %s" % (self.n, self.model))
        return self

    def __exit__(self, *exc):
        try:
            self.lab.send("detach %d" % self.n)
        except Exception:
            # A detach that fails must not hide the failure that brought us here.
            if exc[0] is None:
                raise
        return False

    def press(self, ctl):
        self.lab.send("down %d %s" % (self.n, ctl))

    def release(self, ctl):
        self.lab.send("up %d %s" % (self.n, ctl))

    def tap(self, ctl, hold=260):
        """Press, wait, release. The default outlasts one 200 ms frame tick of the product."""
        self.lab.send("tap %d %s %d" % (self.n, ctl, hold))

    def stick(self, lx=0.0, ly=0.0, rx=0.0, ry=0.0):
        self.lab.send("stick %d %s %s %s %s" % (self.n, lx, ly, rx, ry))

    def trigger(self, left=0.0, right=0.0):
        self.lab.send("trigger %d %s %s" % (self.n, left, right))

    def hat(self, x, y):
        self.lab.send("hat %d %d %d" % (self.n, x, y))

    def reset(self):
        self.lab.send("reset %d" % self.n)

    def state(self):
        """What the tool thinks it holds. Never proof: use classify/key_state/abs_state for that."""
        for row in self.lab.state()["slots"]:
            if row["n"] == self.n:
                return row
        raise AssertionError("readback has no slot %d" % self.n)

    def wait_settled(self, ms=250):
        """Give the product one frame tick to observe what we just did."""
        time.sleep(ms / 1000.0)


def parse_getevent(text):
    out = {}
    cur = None
    group = None
    for raw in text.splitlines():
        t = raw.strip()
        if t.startswith("add device"):
            cur = None
            group = None
            continue
        if t.startswith("name:"):
            cur = t.split('"')[1]
            out[cur] = {"path": None, "keys": [], "axes": []}
            group = None
            continue
        if cur is None:
            continue
        if t.startswith("/dev/input/"):
            out[cur]["path"] = t.split()[0]
            continue
        if "):" in t:
            names = t.split("):", 1)[1].split(":")[0].split()
            group = "keys" if "(0001)" in t else ("axes" if "(0003)" in t else None)
            if group:
                out[cur][group].extend(names)
        elif group:
            if t.startswith("input props"):
                group = None
                continue
            out[cur][group].extend(x for x in t.split(":")[0].split()
                                   if x.startswith(("ABS_", "KEY_", "BTN_", "SW_")))
    return out


def parse_dumpsys_input(text):
    """The `Devices:` section of `dumpsys input`, one dict per device.

    Only the first section is read: later sections repeat the same devices with event state, and
    mixing the two would compare a device with itself and call it agreement.
    """
    devs = []
    cur = None
    in_devices = False
    for raw in text.splitlines():
        if raw.strip() == "Devices:":
            in_devices = True
            continue
        if not in_devices:
            continue
        # "-1: Virtual" is a synthetic entry and still a device line: a digits-only pattern stops the
        # list there and reports four devices on a machine that has eighteen.
        head = re.match(r"^\s{2,4}(-?\d+): (.+)$", raw)
        if head:
            cur = {"id": int(head.group(1)), "name": head.group(2).strip()}
            devs.append(cur)
            continue
        if cur is None:
            continue
        kv = re.match(r"^\s+([A-Za-z][A-Za-z ()]*): (.*)$", raw)
        if kv:
            cur[kv.group(1).strip()] = kv.group(2).strip()
        elif raw.startswith("    ") and raw.strip() == "":
            continue
        elif raw.strip() and not raw.startswith("      "):
            # A new top-level section ends the device list.
            break
    return devs
