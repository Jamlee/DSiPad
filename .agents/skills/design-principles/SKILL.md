---
name: design-principles
description: How to choose between two good options in DSiPad, the defaults that need no discussion, and what must never happen. Use when a design or implementation choice is ambiguous, two approaches both look reasonable, or before adding a rule, file, or abstraction.
---

# Design principles

## How to choose

Prefer, in order:

1. **The real path works.** Correct wire bytes, timing, and a controller the game actually sees beat
   anything that is only tidy on paper.
2. **The cheapest layer that can falsify it.** A pure decision in `core/` or `ios/*logic.h` with a
   JVM or C case beats a device-only check; a loopback case beats a phone; a phone beats a promise.
3. **Smaller and fewer.** Delete before adding. One class, one job. One source of truth. No new
   abstraction with a single caller. Between two equal options, take the one with fewer files, fewer
   states, or less text.
4. **Plain to read.** Docs and names read like prose. Rules state what is, never how a fact was
   discovered.

## Defaults

- Pure logic lives in `android/app/src/**/core/` (Java 8, no `android.*` imports) and
  `ios/*logic.h` (plain C). The UI calls it and never decides protocol details. The only seam is
  `core/Transport`.
- A value with two sides has one source: `protocol.json` for ports and wire tokens (then run
  `python test\gen_proto.py`), `test/contract.json` for the version, `test/floors.json` for recorded
  minimums (`--update-floors` on a green run, never edited by hand).
- Scripts are Python and live in `scripts/` or `test/`. Builds go through the standard tools
  (`gradlew`, `gate.py`); no hand-written build wrappers.
- Machine values (addresses, keys, host paths) live in `.env` and are read through
  `test/localenv.py`. `.env.example` lists every key with an empty value.
- Tests assert observable state through public entry points and are sized to their layer. Every case
  says its premise, expectation, and what a failure means.
- Shared project skills live in `.agents/skills/`. A skill that only makes sense on one machine is
  named `local-<purpose>` and stays gitignored.
- A missing environment is exit 2 with a reason. Never `pytest.skip`, never retry red into green.
- Scratch files stay out of the repo; use a temp directory on the machine.

## Talking to the owner

- Reply in the owner's language and lead with the result. Explain an unfamiliar term on first use.
  When the owner says "没看懂" or "太复杂", stop and restate in plain words with one concrete next
  step. Do not paste raw logs, long option matrices, or unrequested decision lists.
- Build only what was asked. Do not add user-visible features or redesign existing screens and
  interactions unless requested; when a redesign is requested, keep the current flow and say what
  changed.
- When asked to fix an open PR, edit that PR's branch/worktree and push there; do not leave the fix
  only in the main checkout.

## PRs and tests

- A PR that changes no code (docs, skills, Markdown, `.gitignore` only) runs no local tests. Commit
  and push with the hooks skipped (`git commit --no-verify`, `git push --no-verify`), and say in the
  PR body that local tests were skipped because nothing executable changed. CI still runs.
- A PR that changes code (`android/`, `ios/`, `test/`, `scripts/`, `tools/`, `site/`) runs
  `python test\gate.py --level pre-commit` before commit, and the matching gate before push.
- A skill's own tests live in `test/test_skills.py`; editing a skill needs no test run unless that
  test file or another code file changes.

## Never happens

- Commit, push, tag, release, deploy a site or upload without the owner's explicit go-ahead.
- Write to the iPad system outside the app directory, the two dylibs, the daemon directory and one
  temp directory; touch another tweak or restart SpringBoard without asking.
- Hand-edit a generated file (`core/Proto.java`, `ios/proto.h`, `ios/devices.h`, theme art). Edit the
  source, run the generator, and touch both sides of a protocol change in the same wave.
- Put secrets, real addresses, passwords, host keys or drive letters in the repo.
- Install the phone or read its state by hand from screenshots. `scripts/install.py` is the only way
  a release reaches a device; if it cannot do the job, fix the script.
- Relax a case, widen a timeout, or delete a failing case to get past a red run.
- Break the one artefact rule: `pre-release` stages and judges `out/DSiPad.apk`; nothing is copied
  into `dist/` by hand.
