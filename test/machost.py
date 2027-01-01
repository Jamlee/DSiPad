"""Reach the Mac over ssh/scp, with the credentials from `.env`.

Two credential styles exist on purpose. `MAC_KEY` means an OpenSSH key file and the system
`ssh`/`scp` that can read it; `MAC_PASSWORD` keeps the old PuTTY path, because `plink` 0.85 cannot
read a modern OpenSSH key at all. Whichever is configured, a missing Mac raises `Absent` with the
reason a reader can act on — never a hang, never a pass.

`MAC` is this module's view of the `.env` keys, kept as one dict because `ipad_ui.py` reads
`MAC["simulator"]` and every caller asks for a host, a port and a user by name.
"""

import re
import shutil
import subprocess
import sys
from pathlib import Path

import localenv

MAC = {
    "host": localenv.get("MAC_HOST"),
    "port": localenv.get("MAC_PORT", "22"),
    "user": localenv.get("MAC_USER", "jamlee"),
    "hostkey": localenv.get("MAC_HOSTKEY"),
    "key": localenv.get("MAC_KEY"),
    "password": localenv.get("MAC_PASSWORD"),
    "simulator": localenv.get("MAC_SIMULATOR"),
}
PLINK = Path(localenv.get("PLINK", r"C:\Program Files\PuTTY\plink.exe"))
PSCP = PLINK.with_name("pscp.exe")
SSH = shutil.which("ssh") or r"C:\Windows\System32\OpenSSH\ssh.exe"
SCP = shutil.which("scp") or r"C:\Windows\System32\OpenSSH\scp.exe"


class Absent(RuntimeError):
    """The Mac cannot be used right now. Callers record a skip that names this reason."""


def local():
    """True when the suite already runs on the Mac — a macOS runner has no `MAC_HOST`.

    The credentials exist to reach a Mac from Windows. On Darwin there is nothing to reach, and the
    same commands run in a shell here.
    """
    return sys.platform == "darwin" and not MAC.get("host")


def key():
    """`MAC_KEY` wins over `MAC_PASSWORD`; empty means the PuTTY path."""
    k = MAC.get("key")
    return str(k) if k else ""


def _run(argv, timeout):
    r = subprocess.run([str(a) for a in argv], capture_output=True, text=True,
                       encoding="utf-8", errors="replace", timeout=timeout)
    return r.returncode, (r.stdout or "") + (r.stderr or "")


def clean(text):
    """Drop the interactive-auth chatter ssh mixes into stderr on a failed login."""
    return "\n".join(l for l in (text or "").splitlines()
                     if not re.search("authentication|prompts", l, re.I))


def ssh(cmd, timeout=120):
    if local():
        return _run(["/bin/bash", "-lc", cmd], timeout)
    if not MAC.get("host"):
        raise Absent("`.env` has no MAC_HOST")
    port = MAC.get("port", 22)
    user = MAC.get("user", "jamlee")
    if key():
        return _run([SSH, "-i", key(), "-p", port, "-o", "BatchMode=yes",
                     "-o", "StrictHostKeyChecking=accept-new", "-o", "ConnectTimeout=10",
                     "%s@%s" % (user, MAC["host"]), cmd], timeout)
    if not PLINK.exists():
        raise Absent("no ssh client: %s" % PLINK)
    return _run([PLINK, "-ssh", "-batch", "-P", port, "-hostkey", MAC.get("hostkey", ""),
                 "-l", user, "-pw", MAC.get("password", ""), MAC["host"], cmd], timeout)


def push(local_path, remote, timeout=180):
    if local():
        try:
            shutil.copyfile(str(local_path), remote)
        except OSError as e:
            return 1, str(e)
        return 0, ""
    port = MAC.get("port", 22)
    user = MAC.get("user", "jamlee")
    if key():
        return _run([SCP, "-i", key(), "-P", port, "-o", "BatchMode=yes",
                     "-o", "StrictHostKeyChecking=accept-new",
                     str(local_path), "%s@%s:%s" % (user, MAC["host"], remote)], timeout)
    return _run([PSCP, "-ssh", "-batch", "-P", port, "-hostkey", MAC.get("hostkey", ""),
                 "-l", user, "-pw", MAC.get("password", ""),
                 str(local_path), "%s@%s:%s" % (user, MAC["host"], remote)], timeout)


def pull(remote, local_path, timeout=180):
    if local():
        try:
            shutil.copyfile(remote, str(local_path))
        except OSError as e:
            return 1, str(e)
        return 0, ""
    port = MAC.get("port", 22)
    user = MAC.get("user", "jamlee")
    if key():
        return _run([SCP, "-i", key(), "-P", port, "-o", "BatchMode=yes",
                     "-o", "StrictHostKeyChecking=accept-new",
                     "%s@%s:%s" % (user, MAC["host"], remote), str(local_path)], timeout)
    return _run([PSCP, "-ssh", "-batch", "-P", port, "-hostkey", MAC.get("hostkey", ""),
                 "-l", user, "-pw", MAC.get("password", ""),
                 "%s@%s:%s" % (user, MAC["host"], remote), str(local_path)], timeout)


def require():
    """Prove the Mac answers before a suite spends a minute discovering it does not."""
    rc, out = ssh("uname -s", timeout=25)
    if rc != 0 or "Darwin" not in out:
        where = "this machine" if local() else "%s:%s" % (MAC.get("host", "?"), MAC.get("port", 22))
        raise Absent("Mac %s does not answer: %s" % (where, clean(out).strip()[-160:]))