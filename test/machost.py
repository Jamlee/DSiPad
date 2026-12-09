"""Reach the Mac over ssh/scp, with the credentials from `AGENTS.local.md`.

Two credential styles exist on purpose. `mac.key` means an OpenSSH key file and the system
`ssh`/`scp` that can read it; `mac.password` keeps the old PuTTY path, because `plink` 0.85 cannot
read a modern OpenSSH key at all. Whichever is configured, a missing Mac raises `Absent` with the
reason a reader can act on — never a hang, never a pass.
"""

import re
import shutil
import subprocess
from pathlib import Path

import localenv

CFG = localenv.load()
MAC = CFG.get("mac") or {}
PLINK = Path(CFG.get("plink") or r"C:\Program Files\PuTTY\plink.exe")
PSCP = PLINK.with_name("pscp.exe")
SSH = shutil.which("ssh") or r"C:\Windows\System32\OpenSSH\ssh.exe"
SCP = shutil.which("scp") or r"C:\Windows\System32\OpenSSH\scp.exe"


class Absent(RuntimeError):
    """The Mac cannot be used right now. Callers record a skip that names this reason."""


def key():
    """`mac.key` wins over `mac.password`; empty means the PuTTY path."""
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
    if not MAC.get("host"):
        raise Absent("AGENTS.local.md has no mac.host")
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


def push(local, remote, timeout=180):
    port = MAC.get("port", 22)
    user = MAC.get("user", "jamlee")
    if key():
        return _run([SCP, "-i", key(), "-P", port, "-o", "BatchMode=yes",
                     "-o", "StrictHostKeyChecking=accept-new",
                     str(local), "%s@%s:%s" % (user, MAC["host"], remote)], timeout)
    return _run([PSCP, "-ssh", "-batch", "-P", port, "-hostkey", MAC.get("hostkey", ""),
                 "-l", user, "-pw", MAC.get("password", ""),
                 str(local), "%s@%s:%s" % (user, MAC["host"], remote)], timeout)


def require():
    """Prove the Mac answers before a suite spends a minute discovering it does not."""
    rc, out = ssh("uname -s", timeout=25)
    if rc != 0 or "Darwin" not in out:
        raise Absent("Mac %s:%s does not answer (ssh tunnel down?): %s"
                     % (MAC.get("host", "?"), MAC.get("port", 22), clean(out).strip()[-160:]))