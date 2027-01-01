---
name: retrospective
description: Evidence-based reflection at the end of a task, session, or day in DSiPad, turning every finding into a code check or a skill edit. Use when the user asks to 反思 / 复盘 / retrospective / post-mortem, or before wrapping up a long work stretch.
---

# Retrospective

A retrospective that ends in prose alone is wasted. Facts come from commands and files, not from
recollection. Every finding lands as code, a skill edit, or an accepted risk.

## 1. Collect facts

Read, do not recall:

- `git status --short`, `git log --since=<start> --format="%h %ad %s" --date=short`, `git log --stat`.
- The last gate result, including the layers it says did not run. When claiming the tree is green,
  re-run `python test\gate.py --level pre-commit`; it takes about a minute warm.
- Earlier task records when available (`mem://task/...`) and this conversation's tool results.
- The files that state the rules: `AGENTS.md`, `TEST-PLAN.zh-CN.md`, `docs/`, `.agents/skills/`.

Never quote a number you did not read from a command or a file.

## 2. Answer these

1. **Shipped**: commits by scope, and the verified state of the tree.
2. **Kept**: what worked, and why it should stay.
3. **Time sinks**: wrong evidence, environment friction, unclear requirement, rework.
4. **Escaped defects**: each one and the blind spot that let it through. Known blind spots here:
   - The UI looks normal while no packet left: an exception swallowed, or a send on the wrong thread.
   - Asserting on the frame bitmap when L1/R1 never enters the bitmap.
   - A saved preference or a missing service changed the premise (combo master switch, accessibility
     switch).
   - A touch landed elsewhere on a window still turning; prove the landing first.
   - Doc drift: the code changed and the comment, page, or count did not.
5. **Not verified**: name the layers that did not run. Offline green says nothing about the phone,
   AVD, iPad UI, or the released artefact.
6. **Stale documents**: any rule or number the code contradicts.

## 3. Turn each finding into an action

One row per finding:

| Finding | Kind | Change | Proof |
|---|---|---|---|
| ... | `CODE` / `SKILL` / `ACCEPTED` | exact file or check | the failing-before, passing-after command |

- **`CODE` is the default.** A rule in prompt text is forgotten; a rule in a test is not. Write the
  check that enforces it, or open a named case. A new case must name the escaped defect or the
  unpinned contract it covers; do not add pure-class boundary assertions by default, that coverage is
  saturated.
- **`SKILL`** only when the rule needs judgement at the moment of work. Put the judgement in
  `design-principles`, `project-goals`, or `empirical-research` when it belongs there; otherwise edit
  the smallest skill, compare old and new on the same task when practical, revert if nothing changes.
- **`ACCEPTED`** only when neither can hold it. State the risk, the trigger that reopens it, and the
  owner.
- Do not add a prose retrospective to project docs. Documents hold facts and rules, not how they were
  found; only the rule goes into the repo.
- Never relax a case, widen a timeout, or retry red into green to get past a finding. Fix the machine
  or fail fast with exit 2.
- No commit, push, tag or release without the owner's explicit go-ahead.
- Shared skills live in `.agents/skills/`. A skill that only makes sense on one machine is named
  `local-<purpose>`; `.gitignore` keeps it out of git.

## 4. Skill upkeep

Skills rot: rules go stale when code or tests change, two skills grow the same rule, and a skill
nobody triggers just adds context. Every retrospective audits `.agents/skills/`:

- Before adding a skill, check whether an existing skill owns the rule; edit the owner instead.
  One rule lives in one skill.
- Delete or merge a skill when its rule is now enforced by a test or code, when it duplicates
  another skill, when it contradicts `AGENTS.md` or the code, or when it has no realistic trigger.
  Update references in other skills when deleting or renaming.
- Move machine-only facts out of shared skills into `local-<purpose>`; delete local skills that
  describe a machine or workflow no longer used.
- Record the audit result in one line: kept / merged / deleted, with the reason.

## 5. Reply format

Short, conclusion first:

- One-sentence verdict with the verified gate numbers and the layers not run.
- Shipped / Kept.
- Findings, each as `finding → CODE|SKILL|ACCEPTED → change`.
- Not verified.
- Next actions, at most five, in order.
