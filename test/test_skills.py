# Guards for the project skills under `.agents/skills/`.
#
# A skill is discovered by its folder name and the `SKILL.md` frontmatter; a missing file or a
# mismatched name makes it invisible. Shared skills must carry no machine paths, and `local-*`
# skills must never reach git.

import re
import subprocess
from pathlib import Path

import pytest

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
SKILLS = ROOT / ".agents" / "skills"

pytestmark = [
    pytest.mark.small,
    pytest.mark.parent_suite("测试工具 · 技能（small）"),
    pytest.mark.epic("项目技能"),
    pytest.mark.feature("项目技能"),
    pytest.mark.suite("项目技能"),
]


def _dirs():
    return sorted(p for p in SKILLS.iterdir() if p.is_dir()) if SKILLS.is_dir() else []


def _frontmatter(text):
    if not text.startswith("---"):
        return {}, text
    parts = text.split("---", 2)
    if len(parts) < 3:
        return {}, ""
    meta = {}
    for line in parts[1].splitlines():
        if ":" in line:
            key, value = line.split(":", 1)
            meta[key.strip()] = value.strip()
    return meta, parts[2].strip()


def _missing_skill_files():
    return [d.name for d in _dirs() if not (d / "SKILL.md").is_file()]


def _frontmatter_mismatches():
    bad = []
    for d in _dirs():
        path = d / "SKILL.md"
        meta, body = _frontmatter(path.read_text(encoding="utf-8")) if path.is_file() else ({}, "")
        if meta.get("name") != d.name:
            bad.append("%s: name=%r" % (d.name, meta.get("name")))
        elif not meta.get("description"):
            bad.append("%s: empty description" % d.name)
        elif not body:
            bad.append("%s: empty body" % d.name)
    return bad


def _shared_skill_files():
    """Every tracked file of a skill that ships with the repo, not just its `SKILL.md`.

    A skill may carry a script, and a script is where a machine path would actually appear — a
    lock directory, a serial, a drive letter. Scanning the entry document alone would leave the one
    file that runs unchecked, so the rule covers the whole folder.
    """
    return [p for d in _dirs() if not d.name.startswith("local-")
            for p in sorted(d.rglob("*"))
            if p.is_file() and "__pycache__" not in p.parts and not p.name.startswith(".")]


def _machine_value_hits(text):
    patterns = (r"\b[A-Za-z]:\\", r"\b192\.168\.\d+\.\d+\b", r"\b10\.\d+\.\d+\.\d+\b")
    hits = []
    for pattern in patterns:
        hits.extend(re.findall(pattern, text))
    return hits


def _tracked_local_skills():
    r = subprocess.run(["git", "ls-files", ".agents/skills"], cwd=str(ROOT),
                       capture_output=True, text=True)
    return [line for line in r.stdout.splitlines() if "/local-" in line]


@pytest.mark.title("每个技能目录都有 SKILL.md")
@pytest.mark.description(
    "前提：`.agents/skills/` 下每个子目录是一个项目技能。期望：每个目录里都有 `SKILL.md`。"
    "失败会怎样：没有入口文件的技能不会被加载，规则写了也没人读到。")
def test_every_skill_folder_has_a_skill_file():
    assert _dirs(), "`%s` 下没有任何技能目录" % SKILLS
    assert not _missing_skill_files(), "缺 SKILL.md：%s" % _missing_skill_files()


@pytest.mark.title("技能名与目录一致，说明与正文非空")
@pytest.mark.description(
    "前提：每个 `SKILL.md` 有 YAML 头 `name` 和 `description`。期望：`name` 等于目录名，`description` 非空，"
    "正文非空。失败会怎样：名字对不上或说明为空，技能不会被发现，或加载后没有可执行内容。")
def test_skill_frontmatter_matches_its_folder():
    assert _dirs(), "`%s` 下没有任何技能目录" % SKILLS
    assert not _frontmatter_mismatches(), "；".join(_frontmatter_mismatches())


@pytest.mark.title("共享技能里没有本机路径和私有地址")
@pytest.mark.description(
    "前提：目录名不以 `local-` 开头的技能会进仓库。期望：这些技能目录下的每个文件（含 `scripts/` 里的脚本，"
    "不只是 `SKILL.md`）都不含盘符路径或局域网地址。"
    "失败会怎样：机器路径或内网地址被推上公开仓库，机器信息泄露。")
def test_shared_skills_carry_no_machine_values():
    files = _shared_skill_files()
    assert files, "没有找到任何共享技能"
    found = {}
    for path in files:
        hits = _machine_value_hits(path.read_text(encoding="utf-8"))
        if hits:
            found[str(path.relative_to(ROOT))] = hits
    assert not found, "共享技能含本机值：%s" % found


@pytest.mark.title("local-* 技能被忽略且不在 git 索引里")
@pytest.mark.description(
    "前提：本机专用技能命名为 `local-*`，放在 `.agents/skills/` 下。期望：`.gitignore` 忽略"
    "`.agents/skills/local-*/`，git 也确认这类路径被忽略，且索引里没有已跟踪的 local 技能文件。"
    "失败会怎样：本机专用技能被推送，私有的机器配置和口令进入远程仓库。")
def test_local_skills_are_ignored_and_untracked():
    lines = (ROOT / ".gitignore").read_text(encoding="utf-8").splitlines()
    assert ".agents/skills/local-*/" in lines, ".gitignore 缺 `.agents/skills/local-*/`"
    probe = subprocess.run(
        ["git", "check-ignore", "-q", "--no-index", ".agents/skills/local-probe/SKILL.md"],
        cwd=str(ROOT))
    assert probe.returncode == 0, "git 没有忽略 `.agents/skills/local-*` 路径"
    assert not _tracked_local_skills(), "git 索引里有 local 技能：%s" % _tracked_local_skills()
