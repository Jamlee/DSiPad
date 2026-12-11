"""Client for the emulator lab's HTTP API, so a test run can boot the device it needs.

One small JSON service (EmulatorTray) owns the AVDs on the lab machine: it lists them, starts and
stops them, and waits for a boot to finish. Every device has a fixed console and adb port, and its
adb endpoint answers over the LAN, so nothing here needs a phone plugged into the machine that runs
the tests.

Device ids are AVD names: Android7.1, Android8, Android8.1, Android9, Android10, Android11,
Android12 through Android17 (API 25 to 37). The base URL comes from `emulator.url` in
AGENTS.local.md, then `EMUTRAY_URL`. With neither, the lab counts as absent and callers skip -- an
unreachable lab is a missing environment, never a defect in the code under test.

  python test/emutray.py list
  python test/emutray.py start Android10 --wait
  python test/emutray.py stop Android10
  python test/emutray.py ensure Android10      # start if needed, then adb connect
"""

import json
import os
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

import localenv

CFG = localenv.load().get("emulator", {})
BOOT_TIMEOUT = int(CFG.get("timeout") or 300)
# A boot that has already been accepted still has to be waited for; the HTTP call itself is short.
HTTP_TIMEOUT = 30


class Absent(RuntimeError):
    """The lab cannot answer. Callers turn this into a skip, never into a pass."""


def base_url():
    """Lab address without a trailing slash, or "" when this machine has none."""
    url = (CFG.get("url") or os.environ.get("EMUTRAY_URL") or "").strip()
    return url.rstrip("/")


def default_device():
    """The AVD a suite should use when it does not name one: `emulator.device`, else Android10."""
    return (CFG.get("device") or "Android10").strip()


def pinned_serial():
    """The endpoint `emulator.serial` says the default AVD lives on, or "".

    Pinned on purpose: the AVD is the test environment, and an endpoint that moves decides which
    machine a green came from. `connect` fails when the lab reports a different port for the same
    device, so a moved device is a loud error instead of a silent swap.
    """
    return (CFG.get("serial") or "").strip()


def _call(path, timeout=HTTP_TIMEOUT, post=False):
    """One request against the lab. Raises Absent when it is not there, whatever the reason."""
    url = base_url()
    if not url:
        raise Absent("no emulator.url in AGENTS.local.md (and no EMUTRAY_URL)")
    req = urllib.request.Request(url + path, method="POST" if post else "GET")
    if post:
        req.data = b"{}"
        req.add_header("Content-Type", "application/json")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            body = r.read().decode("utf-8")
    except urllib.error.HTTPError as e:
        # A 504 from /wait means the boot outlived its own timeout. That is a slow device, not an
        # unreachable service, so it comes back as a body the caller can read.
        body = e.read().decode("utf-8", "replace")
        if e.code not in (409, 504):
            raise Absent("%s %s -> HTTP %d" % ("POST" if post else "GET", path, e.code))
    except (urllib.error.URLError, OSError) as e:
        raise Absent("emulator lab %s unreachable: %s" % (url, e))
    try:
        return json.loads(body) if body.strip() else {}
    except ValueError:
        return {"raw": body}


def health():
    return _call("/api/v1/health", timeout=5)


def devices():
    """Every device the lab knows, running or not."""
    return _call("/api/v1/devices").get("devices", [])


def find(dev_id):
    """One device record, or None when the lab has no such AVD."""
    for d in devices():
        if d.get("id") == dev_id:
            return d
    return None


def start(dev_id, wait=True, timeout=None, wipe=False):
    """Start one device. With wait=False this returns as soon as the lab accepts the request."""
    timeout = BOOT_TIMEOUT if timeout is None else int(timeout)
    q = "?wait=%s&timeout=%d&wipe=%s" % (
        "true" if wait else "false", timeout, "true" if wipe else "false")
    r = _call("/api/v1/devices/%s/start%s" % (urllib.parse.quote(dev_id), q),
              timeout=timeout + HTTP_TIMEOUT if wait else HTTP_TIMEOUT, post=True)
    return r.get("device") or r


def stop(dev_id):
    """Stop one device; the lab saves its snapshot on the way down."""
    return _call("/api/v1/devices/%s/stop" % urllib.parse.quote(dev_id), timeout=120, post=True)


def wait(dev_id, timeout=None):
    """Wait for a device that is already starting."""
    timeout = BOOT_TIMEOUT if timeout is None else int(timeout)
    return _call("/api/v1/devices/%s/wait?timeout=%d" % (urllib.parse.quote(dev_id), timeout),
                 timeout=timeout + HTTP_TIMEOUT, post=True)


def stop_all():
    return _call("/api/v1/session/stop", timeout=120, post=True)


def adb_exe():
    """adb from AGENTS.local.md, the SDK, or PATH -- in that order, same as the suites."""
    if CFG.get("adb"):
        return CFG["adb"]
    sdk = localenv.load().get("sdk") or os.environ.get("ANDROID_HOME")
    if sdk:
        cand = Path(sdk) / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb")
        if cand.exists():
            return str(cand)
    return shutil.which("adb") or "adb"


def connect(dev):
    """`adb connect` the device's LAN endpoint and return its serial, ready for `-s`.

    Wireless adb keeps its own table, so a device that is already booted after a reboot of the
    test machine still has to be told about. A failed connect is Absent: nothing is listening.

    The endpoint is pinned by `emulator.serial` for the default device. A lab that answers with a
    different port is a moved test environment, which is a stated failure rather than a quiet
    switch: the same green would then describe a machine nobody chose.
    """
    target = dev.get("adbTarget")
    pinned = pinned_serial()
    if pinned and dev.get("id") == default_device():
        if target and target != pinned:
            raise Absent("%s lives on %s per AGENTS.local.md, but the lab reports %s; fix the port "
                         "in the lab, not in the test" % (default_device(), pinned, target))
        target = pinned
    if not target:
        raise Absent("device %s has no adbTarget" % dev.get("id"))
    r = subprocess.run([adb_exe(), "connect", target], capture_output=True, text=True, timeout=60)
    out = (r.stdout or "") + (r.stderr or "")
    if "connected to" not in out.lower():
        raise Absent("adb connect %s failed: %s" % (target, out.strip() or "no output"))
    # `adb connect` returns before the transport is usable; poll `adb devices` briefly.
    for _ in range(20):
        if target in adb_devices():
            return target
        time.sleep(0.5)
    raise Absent("adb sees %s in its table but not as a device" % target)


def adb_devices():
    """Serials adb currently reports as usable."""
    r = subprocess.run([adb_exe(), "devices"], capture_output=True, text=True, timeout=60)
    return [ln.split("\t")[0] for ln in (r.stdout or "").splitlines()[1:]
            if "\t" in ln and ln.strip().endswith("device")]


def android_of(serial):
    """Android release and API level of a connected device, e.g. "10 (API 29)", or "".

    The lab has one AVD per API level, and "tested on Android 8-11" is only worth writing down if
    each result can be traced to the version it came from.
    """
    def prop(name):
        r = subprocess.run([adb_exe(), "-s", serial, "shell", "getprop", name],
                           capture_output=True, text=True, timeout=60)
        return (r.stdout or "").strip()
    rel, api = prop("ro.build.version.release"), prop("ro.build.version.sdk")
    if not rel and not api:
        return ""
    return "%s (API %s)" % (rel or "?", api or "?")


A11Y_SERVICE = "com.jamlee.ds4ipad/com.jamlee.ds4ipad.PadAccessibilityService"


def enable_accessibility(serial):
    """Turn the app's own accessibility service on, and say whether it stuck.

    Half of the UI suite assumes the service is up: without it the virtual pad draws blank and
    the pull gesture never arms, and both read as app bugs. A fresh AVD has nothing enabled
    (``enabled_accessibility_services`` is ``null``), and one case in the suite switches the
    service off on purpose and puts back whatever it found — so this is a lab precondition, set
    before the run like the locale, not something a case may leave to chance.
    """
    for args in (("settings", "put", "secure", "enabled_accessibility_services", A11Y_SERVICE),
                 ("settings", "put", "secure", "accessibility_enabled", "1")):
        subprocess.run([adb_exe(), "-s", serial, "shell"] + list(args),
                       capture_output=True, text=True, timeout=60)
    r = subprocess.run([adb_exe(), "-s", serial, "shell", "settings", "get", "secure",
                        "enabled_accessibility_services"],
                       capture_output=True, text=True, timeout=60)
    return A11Y_SERVICE in (r.stdout or "")


def ensure(dev_id=None):
    """Boot the device if it is down, wait for it, and return (device record, adb serial).

    This is what a suite calls when it needs a device and would rather create one than skip.
    """
    dev_id = dev_id or default_device()
    dev = find(dev_id)
    if dev is None:
        raise Absent("the lab has no device %r (it lists: %s)"
                     % (dev_id, ", ".join(d.get("id", "?") for d in devices())))
    if not dev.get("booted"):
        dev = start(dev_id, wait=True)
    return dev, connect(dev)


def _fmt(dev):
    return "%-10s %-8s api=%-3s %s" % (dev.get("id"), dev.get("state"), dev.get("androidapi"),
                                       dev.get("adbConnect") or dev.get("adbTarget") or "")


def main(argv):
    """Exit 0 on success and 2 when the lab is absent -- the same code the device suites use."""
    cmd = argv[0] if argv else "list"
    rest = argv[1:]
    try:
        if cmd == "list":
            for d in devices():
                print(_fmt(d))
            return 0
        if cmd == "status":
            dev = find(rest[0]) if rest else None
            print(json.dumps(dev or {"error": "no such device"}, ensure_ascii=False, indent=2))
            return 0 if dev else 2
        if cmd == "start":
            dev = start(rest[0], wait="--no-wait" not in rest,
                        timeout=_num(rest, "--timeout") or BOOT_TIMEOUT)
            print(_fmt(dev))
            return 0
        if cmd == "stop":
            stop(rest[0])
            print("stopped %s" % rest[0])
            return 0
        if cmd == "stop-all":
            stop_all()
            print("stopped all")
            return 0
        if cmd == "ensure":
            dev, serial = ensure(rest[0] if rest else None)
            print("%s  serial=%s" % (_fmt(dev), serial))
            return 0
        print(__doc__.strip())
        return 1
    except Absent as e:
        print("absent: %s" % e)
        return 2


def _num(argv, flag):
    if flag in argv:
        i = argv.index(flag)
        if i + 1 < len(argv) and argv[i + 1].isdigit():
            return int(argv[i + 1])
    return None


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))