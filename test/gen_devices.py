#!/usr/bin/env python3
# Generate the device identifier -> market name lookup from devices.json: one source of truth.
#
#   python test\gen_devices.py            # generate and write
#   python test\gen_devices.py --check    # compare only, exit 1 when stale (the gate runs this)
#
# Output: ios/devices.h (shared by the iPad app and dsipadd)
# The output is committed: the iPad has no python, and the C side should not parse JSON at run
# time.

import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "devices.json"


def c_literal(s):
    return '"' + s.replace("\\", "\\\\").replace('"', '\\"') + '"'


def header_text(p):
    dev = p["devices"]
    lines = [
        "/* Generated, do not edit by hand.",
        " * Source: devices.json    Generator: test/gen_devices.py",
        " * An unknown identifier is returned as it is: ugly beats inventing a wrong name. */",
        "#ifndef DSIPAD_DEVICES_H",
        "#define DSIPAD_DEVICES_H",
        "",
        "#include <string.h>",
        "",
        "static const struct { const char *id; const char *nm; } RD_DEV_TAB[] = {",
    ]
    for ident, name in dev.items():
        lines.append("    {%s, %s}," % (c_literal(ident), c_literal(name)))
    lines += [
        "    {0, 0}",
        "};",
        "",
        "static inline const char *rd_device_name(const char *ident)",
        "{",
        "    if (!ident || !ident[0]) return \"iOS\";",
        "    for (int i = 0; RD_DEV_TAB[i].id; i++)",
        "        if (strcmp(RD_DEV_TAB[i].id, ident) == 0) return RD_DEV_TAB[i].nm;",
        "    return ident;",
        "}",
        "",
        "#endif",
        "",
    ]
    return "\n".join(lines)


def main():
    p = json.loads(SRC.read_text(encoding="utf-8"))
    path = ROOT / "ios" / "devices.h"
    text = header_text(p)

    if "--check" in sys.argv:
        cur = path.read_text(encoding="utf-8") if path.exists() else ""
        if cur.replace("\r\n", "\n").rstrip() != text.rstrip():
            print("   [FAIL] devices.h disagrees with devices.json "
                  "(run python test\\gen_devices.py)")
            return 1
        print("   [ ok ] devices.h matches devices.json")
        return 0

    path.write_text(text, encoding="utf-8", newline="\n")
    print("generated %s  (%d models)" % (path, len(p["devices"])))
    return 0


if __name__ == "__main__":
    sys.exit(main())