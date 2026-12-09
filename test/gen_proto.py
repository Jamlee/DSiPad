#!/usr/bin/env python3
# Generate the constants both ends use from protocol.json: one source of truth, nothing else.
#
#   python test\gen_proto.py            # generate and write
#   python test\gen_proto.py --check    # compare only, exit 1 when stale (the gate runs this)
#
# Output: android/app/src/com/jamlee/ds4ipad/core/Proto.java, ios/proto.h
# The output is committed: the iPad has no python, and neither the C daemon nor the tweak should
# parse JSON at run time.

import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "protocol.json"


def need_quote(s):
    """Java string literal: non-ASCII always becomes \\uXXXX, so file encoding cannot shift the
    value between javac versions."""
    out = []
    for ch in s:
        o = ord(ch)
        if ch == "\\":
            out.append("\\\\")
        elif ch == '"':
            out.append('\\"')
        elif 0x20 <= o < 0x7F:
            out.append(ch)
        else:
            out.append("\\u%04x" % o)
    return '"' + "".join(out) + '"'


def java_text(p):
    lines = [
        "package com.jamlee.ds4ipad.core;",
        "",
        "/**",
        " * Generated, do not edit by hand.",
        " * Source: protocol.json    Generator: test/gen_proto.py",
        " * The gate regenerates and compares, so an edit here is rejected.",
        " */",
        "public final class Proto {",
        "",
    ]
    for k, v in p["ports"].items():
        lines.append("    /** %s */" % v["who"])
        lines.append("    public static final int PORT_%s = %s;" % (k, v["value"]))
    lines.append("")
    for k, v in p["tokens"].items():
        lines.append("    /** %s */" % v["who"])
        lines.append("    public static final String TOK_%s = %s;" % (k, need_quote(v["value"])))
    lines += ["", "    private Proto() { }", "}", ""]
    return "\n".join(lines)


def header_text(p):
    lines = [
        "/* Generated, do not edit by hand.",
        " * Source: protocol.json    Generator: test/gen_proto.py */",
        "#ifndef DSIPAD_PROTO_H",
        "#define DSIPAD_PROTO_H",
        "",
    ]
    for k, v in p["ports"].items():
        lines.append("/* %s */" % v["who"])
        lines.append("#define PORT_%s %s" % (k, v["value"]))
    lines.append("")
    for k, v in p["tokens"].items():
        lines.append("/* %s */" % v["who"])
        # C literal: only quotes and backslashes need escaping
        val = v["value"].replace("\\", "\\\\").replace('"', '\\"')
        lines.append('#define TOK_%s "%s"' % (k, val))
    lines += ["", "#endif", ""]
    return "\n".join(lines)


def main():
    p = json.loads(SRC.read_text(encoding="utf-8"))
    targets = [
        (ROOT / "android" / "app" / "src" / "com" / "jamlee" / "ds4ipad" / "core" / "Proto.java",
         java_text(p)),
        (ROOT / "ios" / "proto.h", header_text(p)),
    ]

    if "--check" in sys.argv:
        dirty = []
        for path, text in targets:
            cur = path.read_text(encoding="utf-8") if path.exists() else ""
            if cur.replace("\r\n", "\n").rstrip() != text.rstrip():
                dirty.append(path.name)
        if dirty:
            print("   [FAIL] generated files disagree with protocol.json: %s "
                  "(run python test\\gen_proto.py)" % ", ".join(dirty))
            return 1
        print("   [ ok ] Proto.java / proto.h match protocol.json")
        return 0

    for path, text in targets:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8", newline="\n")
        print("generated %s  (%d lines)" % (path, text.count("\n")))
    return 0


if __name__ == "__main__":
    sys.exit(main())