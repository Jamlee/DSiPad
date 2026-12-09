#!/usr/bin/env python3
# 引用扫描：找出「声明之后没人读」的成员。
#
#   python test\deadcode.py            # 打印清单，写成 out\deadcode.txt
#   python test\deadcode.py --check    # 有零读成员就退出码 1（pre-commit 用这一档）
#
# 覆盖率回答「哪些行没被执行」，这里回答「哪些名字没人调用」，两件事互不替代：
#
#   - 零覆盖但活着：异常分支、只有真机走到的路径；
#   - 死了但「覆盖」：用例直接调它，编译器和 JaCoCo 都当它是活的；
#   - 只写不读：字段被赋值、从不被读（`Cfg.ctx` 就是这样），引用计数不分读写就会漏。
#
# 所以读和写分开算，并且「reads == 0」才是死代码的判据。
#
# 范围：只扫 private / 包内可见的字段与方法。public 的可能是给外部或反射用的，静态判断不了，
# 不在这里下结论。Objective-C 侧同理——方法走动态派发，`clang -Wunused-function` 也报不出来。

import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SRC = ROOT / "android" / "app" / "src" / "com" / "jamlee" / "ds4ipad"
OUT = ROOT / "out"

# 声明行：`private` 或什么都不写（包内）。故意不匹配 public / protected。
DECL = re.compile(
    r"^(?P<indent>\s*)(?P<mod>private\s+|)(?:(?:static|final|volatile|transient|synchronized)\s+)*"
    r"(?P<type>[A-Za-z_$][\w$<>\[\],.\s?]*?)\s+(?P<name>[A-Za-z_$][\w$]*)\s*(?P<tail>[(=;])")

KEYWORDS = {"return", "new", "else", "if", "for", "while", "switch", "case", "throw", "catch",
            "try", "do", "class", "interface", "enum", "package", "import", "this", "super"}


def strip(src):
    """去掉注释与字符串字面量：注释里出现名字不算引用，字符串里出现名字更不算。"""
    src = re.sub(r"/\*[\s\S]*?\*/", lambda m: "\n" * m.group(0).count("\n"), src)
    src = re.sub(r"//[^\n]*", "", src)
    src = re.sub(r'"(?:[^"\\\n]|\\.)*"', '""', src)
    src = re.sub(r"'(?:[^'\\\n]|\\.)*'", "''", src)
    return src


def declarations(path):
    """[(name, kind, line, source)] —— kind 是 field 或 method。

    One line can declare several fields (`private float zoneL, zoneT, zoneR, zoneB;`). Taking only
    the last identifier after the type would report `zoneB` and silently ignore its three siblings,
    so the declarator list is split on commas. Generic arguments are cut first, otherwise the comma
    inside `Map<String, Long>` looks like a declarator separator.
    """
    raw = path.read_text(encoding="utf-8").splitlines()
    code = strip(path.read_text(encoding="utf-8")).splitlines()
    out = []
    MODS = r"(?:private|static|final|volatile|transient|synchronized)"
    for i, line in enumerate(code):
        if re.match(r"\s*(public|protected)\s", line):
            continue                      # 可能给外部或反射用，静态判断不了，不在这里下结论
        indent, body = re.match(r"^(\s*)(.*)$", line).groups()
        if not body or body.startswith(("//", "*", "@", "}")):
            continue
        # `private static class Entry {` / `interface X {` 不是字段：内嵌类型没有「赋值」这回事
        if re.search(r"\b(class|interface|enum)\s", body):
            continue
        # 缩进行里没有修饰符的，是方法体里的局部语句（`long wait = 16 - spent;`），不是成员
        if indent and not re.match(MODS + r"\b", body):
            continue
        text = re.sub(r"^\s*(?:%s\s+)*" % MODS, "", body)
        while re.search(r"<[^<>]*>", text):
            text = re.sub(r"<[^<>]*>", "", text)
        decl = re.split(r"[={]", text, maxsplit=1)[0].rstrip(" ;")
        if "(" in decl:                   # 方法：左括号前那个标识符就是名字
            m = re.search(r"([A-Za-z_$][\w$]*)\s*$", decl.split("(")[0])
            if m and m.group(1) not in KEYWORDS:
                out.append((m.group(1), "method", i + 1, raw[i].strip()))
            continue
        m = re.match(r"^([A-Za-z_$][\w$.]*(?:\s*\[\s*\])*)\s+"
                     r"([A-Za-z_$][\w$]*(?:\s*,\s*[A-Za-z_$][\w$]*)*)$", decl)
        if not m:
            continue
        for name in (n.strip() for n in m.group(2).split(",")):
            out.append((name, "field", i + 1, raw[i].strip()))
    return out


def count(corpus, name, decl_file, decl_line):
    """(reads, writes) across the whole project.

    Project-wide, not per file: a field declared in one class is read as `s.bits` in another, and
    counting inside one file turned every such field into a false positive. `obj.name` counts as a
    read too — that is the usual way a member is used from outside. Only the declaration line itself
    is skipped.
    """
    reads = writes = 0
    for path, lines in corpus:
        for i, line in enumerate(lines):
            if path == decl_file and i + 1 == decl_line:
                continue
            for m in re.finditer(r"(?<![\w$])%s(?![\w$])" % re.escape(name), line):
                rest = line[m.end():].lstrip()
                before = line[:m.start()].rstrip()
                if re.match(r"(=|\+\+|--|\+=|-=|\*=|/=)", rest) and not rest.startswith("=="):
                    writes += 1
                elif before.endswith(("++", "--")):     # 前置自增 `++refreshSeq` 也是赋值
                    writes += 1
                else:
                    reads += 1
    return reads, writes


def initialized(text):
    """声明行自带 `=` 初始化的，不算「从没赋值」。"""
    head = text.split(";")[0]
    return "=" in head.replace("==", "")


def main():
    files = sorted(SRC.rglob("*.java"))
    corpus = [(str(f), strip(f.read_text(encoding="utf-8")).splitlines()) for f in files]
    rows = []
    half = []
    for f, (path, _lines) in zip(files, corpus):
        for name, kind, line, text in declarations(f):
            reads, writes = count(corpus, name, path, line)
            if reads == 0:
                rows.append((f.relative_to(ROOT).as_posix(), line, name, kind, reads, writes, text))
            elif kind == "field" and writes == 0 and not initialized(text):
                # 只读不写：声明了、被读了、从没被赋值。`MainActivity.accBar` 就是这样——字段在、
                # 五处 `if (accBar == null) return;` 在、提示条从来没被创建过，功能是死的而编译器
                # 一声不吭。它和「只写不读」是同一个洞的两面，只看 reads 永远看不见。
                half.append((f.relative_to(ROOT).as_posix(), line, name, kind, reads, writes, text))

    OUT.mkdir(parents=True, exist_ok=True)
    # 一种行格式，不留空行和注释：`--check` 与读它的人数行都按「路径:行号 起头」认，
    # 加一行说明文字就会被当成一个成员算进去。
    body = ["file:line name kind reads writes flag", ""]
    for path, line, name, kind, reads, writes, text in rows:
        body.append("%s:%d %s %s %d %d none" % (path, line, name, kind, reads, writes))
    for path, line, name, kind, reads, writes, text in half:
        body.append("%s:%d %s %s %d %d unwritten" % (path, line, name, kind, reads, writes))
    (OUT / "deadcode.txt").write_text("\n".join(body) + "\n", encoding="utf-8")

    for path, line, name, kind, reads, writes, text in rows:
        print("%s:%d  %s (%s)  reads=%d writes=%d" % (path, line, name, kind, reads, writes))
        print("    " + text)
    for path, line, name, kind, reads, writes, text in half:
        print("%s:%d  %s (%s)  reads=%d writes=%d  ← 只读不写" % (path, line, name, kind, reads, writes))
        print("    " + text)
    print("\n%d 个成员没人读，%d 个字段从没被赋值（清单写进 %s）"
          % (len(rows), len(half), OUT / "deadcode.txt"))

    if "--check" in sys.argv and rows:
        print("失败：上面这些名字声明之后没人用，删掉或补上调用方")
        return 1
    # 「只读不写」先只报不判：它抓到的第一个真命中就躺在一个没人接完的功能里
    # （VirtualPadActivity 的 macro* 那四个字段，读得到、从没赋值过，所以那个叠加层永远是空的）。
    # 删还是接，得人决定；定了之后加 --strict-writes，让它和上面那一类一样卡门禁。
    if "--strict-writes" in sys.argv and half:
        print("失败：上面这些字段被读了却从没赋值，功能是死的")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
