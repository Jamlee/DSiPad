#!/usr/bin/env python3
# 从 devices.json 生成设备标识符 → 市场名查表：唯一真相只此一份。
#
#   python test\gen_devices.py            # 生成并写盘
#   python test\gen_devices.py --check    # 只比对，过期就返回 1（门禁用这个）
#
# 产物：ios/devices.h（iPad App 与 dsipadd 共用）
# 产物进仓库：iPad 上没有 python，C 侧不该在运行时解析 JSON。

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
        "/* 自动生成，不要手改。",
        " * 源：devices.json    生成器：test/gen_devices.py",
        " * 认不出来的标识符原样返回：宁可丑，也别编一个错的名字。 */",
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
            print("   [FAIL] devices.h 与 devices.json 不一致（跑 python test\\gen_devices.py）")
            return 1
        print("   [ ok ] devices.h 与 devices.json 一致")
        return 0

    path.write_text(text, encoding="utf-8", newline="\n")
    print("生成 %s  (%d 个机型)" % (path, len(p["devices"])))
    return 0


if __name__ == "__main__":
    sys.exit(main())
