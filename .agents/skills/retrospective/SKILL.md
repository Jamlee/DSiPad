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
- **Resolve every recorded mistake in the same pass.** A finding is not closed by writing it down, and
  a guard is not fixed by widening it to accept the bad state. Revert the offending change, fix the
  files, and keep the guard strict. When another commit or thread reintroduces an error the owner
  already rejected, restore the owner's decision and add or tighten the code guard instead of
  adapting the rule to the regression.
- Do not add a prose retrospective to project docs. Documents hold facts and rules, not how they were
  found; only the rule goes into the repo.
- Never relax a case, widen a timeout, or retry red into green to get past a finding. Fix the machine
  or fail fast with exit 2.
- No commit, push, tag or release without the owner's explicit go-ahead.
- Shared skills live in `.agents/skills/`. A skill that only makes sense on one machine is named
  `local-<purpose>`; `.gitignore` keeps it out of git.

## Guard selection: code first, skill second

A rule in code is not forgotten; skill text is the fallback. For each finding, pick the cheapest
code guard that catches this bug class before writing a skill line:

| Bug class | Guard to add first |
|---|---|
| Static contract, forbidden text, stale number | A contract test (`test/test_docs.py`, `test/test_contract.py`) or custom lint rule; JS/TS would use oxc. |
| Test passes while the bug is present | Mutation check: plant a deliberate bug, confirm the named case turns red, remove the plant (`stryker-js` for JS/TS; in this Java/C/Python tree, temporary patch + named case). |
| Network drop, reorder, crash replay | Deterministic fault injection/replay (`turmoil` for Rust/tokio; loopback and `fakeipad` cases here). |
| Timing/concurrency that must never break | Model check (TLA+) only for must-never-break invariants, not routine UI or docs. |
| Logic that must hold for all inputs | Proof (Lean) only for must-never-break invariants such as payments; not routine work. |

Start with the first two for ordinary work: static contract/lint checks and planted-bug/mutation
checks. The formal tools are reserved for critical invariants. If code can hold the rule, add the
guard and delete the prose rule; a skill keeps only judgement code cannot express.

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
