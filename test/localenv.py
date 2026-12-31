"""Machine-local values, read from AGENTS.local.md at the repo root.

That file is gitignored, so nothing from a real machine can reach the repository. It carries one
```ini block, and every line in it is `key = value`. A dotted key nests, so `ipad.password = x`
arrives as {"ipad": {"password": "x"}}.

There is no second config file. When a key is missing, callers fall back to environment
variables, and suites that need hardware skip.
"""

import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DOC = ROOT / "AGENTS.local.md"
BLOCK = re.compile(r"```ini\s*\n(.*?)```", re.S)


def load():
    """Return the keys from the ini block, or {} when the file or block is absent."""
    if not DOC.exists():
        return {}
    m = BLOCK.search(DOC.read_text(encoding="utf-8"))
    return _parse(m.group(1) if m else "")


def _parse(text):
    """Pure ini reader over one block: dotted keys nest, surrounding quotes are stripped, and
    comments, blank lines and lines without '=' are skipped. Split out from load() so the
    nesting rules can be checked offline without the machine-local file present."""
    out = {}
    for raw in (text or "").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        key, value = line.split("=", 1)
        key = key.strip()
        value = value.strip().strip('"').strip("'")
        if not key:
            continue
        node, parts = out, key.split(".")
        for part in parts[:-1]:
            nxt = node.get(part)
            if not isinstance(nxt, dict):
                nxt = node[part] = {}
            node = nxt
        node[parts[-1]] = value
    return out
