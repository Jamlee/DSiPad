#!/usr/bin/env python3
# 从 protocol.json 生成两端的常量：唯一真相只此一份。
#
#   python test\gen_proto.py            # 生成并写盘
#   python test\gen_proto.py --check    # 只比对，过期就返回 1（门禁用这个）
#
# 产物：android/app/src/com/jamlee/ds4ipad/core/Proto.java、ios/proto.h
# 产物进仓库：iPad 上没有 python，C 守护和注入插件也不该在运行时解析 JSON。

import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "protocol.json"


def need_quote(s):
    """Java 字符串字面量：非 ASCII 一律用 \\uXXXX，避免文件编码在不同 javac 下跑偏。"""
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
        " * 自动生成，不要手改。",
        " * 源：protocol.json    生成器：test/gen_proto.py",
        " * 门禁会重新生成一遍并比对，手改会被打回。",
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
        "/* 自动生成，不要手改。",
        " * 源：protocol.json    生成器：test/gen_proto.py */",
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
        # C 字面量：转义引号与反斜杠即可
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
            print("   [FAIL] 生成物与 protocol.json 不一致：%s（跑 python test\\gen_proto.py）"
                  % ", ".join(dirty))
            return 1
        print("   [ ok ] Proto.java / proto.h 与 protocol.json 一致")
        return 0

    for path, text in targets:
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8", newline="\n")
        print("生成 %s  (%d 行)" % (path, text.count("\n")))
    return 0


if __name__ == "__main__":
    sys.exit(main())
