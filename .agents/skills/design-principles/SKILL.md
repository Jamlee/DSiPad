---
name: design-principles
description: Decide between two workable choices in DSiPad and talk to the owner. Use when both options look reasonable, a request is ambiguous, or before adding a rule, file, or abstraction.
---

# Design principles

When X and Y conflict, pick the earlier one because it keeps the product real:

1. **The real device path works.** Correct wire bytes, timing, and a controller the game sees beat
   a tidy design on paper.
2. **The cheapest layer that can falsify it.** A pure decision in `core/` or `ios/*logic.h` with a
   JVM/C case beats a loopback case; loopback beats a phone; a phone beats a promise.
3. **Smaller and fewer.** Delete before adding. One source of truth. No new abstraction with one
   caller. Fewer files, states, or words wins between equal options.
4. **Plain to read.** Docs and names read like prose. State what is; never how it was discovered.

When the owner did not specify:

- Reversible work: take the cheapest option that passes the real path and show it. Do not stop to
  ask. Irreversible work (force-push, deleting user data, release, external messages) needs an
  explicit go-ahead.
- A missing environment exits 2 with a reason; never skip a case or retry red into green.
- If a rule can be enforced by a type, lint, or test, add that check instead of a skill line. A
  skill keeps only judgement code cannot express.
- Use `AGENTS.md` for repository layout, gates, protocols and never-happens rules; do not repeat
  them here.

Talking to the owner:

- Reply in the owner's language and lead with the result. Explain an unfamiliar term on first use.
- When the owner says "没看懂" or "太复杂", stop and restate in plain words with one concrete next
  step. Name the real file and what runs or is missing; do not use abstract dependency phrases.
- Build only what was asked. Editing an open PR means editing that PR's branch/worktree, not the
  main checkout.
