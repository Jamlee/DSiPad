"""Machine-local values, read from `.env` at the repo root.

`.env` is gitignored, so nothing from a real machine reaches the repository. `.env.example` carries
the same keys with empty values: a new machine copies it and fills in the blanks. The format is one
`KEY=value` per line, `#` takes a whole line, surrounding quotes are stripped, and a value already
exported in the shell keeps that value — the environment wins over the file.

`load()` also seeds `os.environ` with what the file holds, because the tools this tree drives read
the environment rather than this module: Gradle wants `JAVA_HOME` and `ANDROID_HOME`, and the release
build wants the four `DSIPAD_*` signing values.
"""

import os
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FILE = ROOT / ".env"

# Every key this tree reads, and the exact contents of `.env.example` (a case checks the two against
# each other). A key outside this list still parses, but nothing in the tree depends on it.
KEYS = (
    "ADB",
    "ANDROID_HOME",
    "DSIPAD_KEYSTORE",
    "DSIPAD_KEY_ALIAS",
    "DSIPAD_KEY_PASSWORD",
    "DSIPAD_STORE_PASSWORD",
    "EMULATOR_SERIAL",
    "IPAD_HOSTKEY",
    "IPAD_IP",
    "IPAD_PASSWORD",
    "JAVA_HOME_GRADLE",
    "MAC_HOST",
    "MAC_HOSTKEY",
    "MAC_KEY",
    "MAC_PASSWORD",
    "MAC_PORT",
    "MAC_SIMULATOR",
    "MAC_USER",
    "PHONE_SERIAL",
    "PLINK",
)

_CACHE = None


def load():
    """Read `.env` once, seed `os.environ` from it, and return it as a flat dict.

    Returns {} when the file is absent, which is the CI case: every caller then falls through to the
    environment, and the gate refuses the level with a reason instead of guessing.
    """
    global _CACHE
    if _CACHE is None:
        _CACHE = _parse(FILE.read_text(encoding="utf-8") if FILE.exists() else "")
        for key, value in _CACHE.items():
            if value and not os.environ.get(key):
                os.environ[key] = value
    return dict(_CACHE)


def get(key, default=""):
    """One value: the environment first (where `load()` already put the file's values), then the file."""
    return os.environ.get(key) or load().get(key) or default


def _parse(text):
    """Pure `KEY=value` reader, split out from load() so the rules can be checked without the file.

    Skips blank lines, `#` comments and lines without `=`; tolerates an `export ` prefix; strips
    surrounding single or double quotes so a value may hold spaces.
    """
    out = {}
    for raw in (text or "").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        if line.startswith("export "):
            line = line[len("export "):].strip()
        key, value = line.split("=", 1)
        key = key.strip()
        if not key:
            continue
        out[key] = value.strip().strip('"').strip("'")
    return out
