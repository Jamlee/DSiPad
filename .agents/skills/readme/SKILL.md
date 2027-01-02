---
name: readme
description: What belongs in README.md, README.zh-CN.md and the user install docs, and what must stay out. Use before editing README or install docs, or when a lab/test-only workaround appears in user-facing documentation.
---

# README and user docs

README and install docs are for someone installing and using DSiPad on their own devices. They
describe the standard path only. Test-lab facts stay out.

## Belongs in README

- What the project is, how it works, requirements, standard install commands, first-run pairing,
  supported controllers, development entry points, and links.
- `README.md` and `README.zh-CN.md` are translations of each other; change both in the same edit.
- `docs/INSTALL.md` and `docs/INSTALL.zh-CN.md` are the step-by-step user install path.

## Belongs in test/lab docs, never in README

Test-only facts go in `AGENTS.md` (section Devices), `TEST-PLAN.zh-CN.md`, `docs/build.md`, or a
`local-*` skill:

- how *we* install onto the lab phone — the root binary, `pm install -r -t` against a copy in
  `/data/local/tmp`, the accessibility switch written back through `test/phone.py`;
- lab AVD names and addresses, Mac build hosts, SSH ports, signing keys;
- test automation commands, probe files, gate internals, and historical workarounds that no longer
  match the supported path;
- the lab phone's ROM install refusal (`Failure [-99]`, `PC install attack detected`) and its
  copy-APK/open-from-file-manager workaround. The standard user path is `adb install -r DSiPad.apk`;
  do not add a ROM bypass paragraph to README or `docs/INSTALL*`, keep it in gitignored local lab
  notes (a `local-*` skill).

If an install method is only how we install onto the lab phone, do not add it to README or
`docs/INSTALL*`. Fix the test docs instead.

## Accuracy rules

- Standard user install commands are the ones in README: `dpkg -i ...` for the iPad and
  `adb install -r DSiPad.apk` for the phone. Do not replace them with lab-only shortcuts.
- Version, ports, command names, paths, and case counts must match the code and `test/contract.json`.
  A number or claim repeated in another doc changes in all of them together; `test/test_docs.py`
  checks the pinned ones.
- Inline code for commands, flags, paths and file names; product names plain. Keep prose short and
  simple.
- Diagrams are ASCII — `-`, `|`, `+`, `>` — padded to fixed columns, and both READMEs carry the same
  drawing; only the prose around it is translated. Box drawing (`─│┌┬└`) and `▶` are
  East-Asian-ambiguous: a CJK font draws them two columns wide, so one drawing shifts by a column
  per glyph. `test/test_docs.py` refuses those glyphs inside a fence and refuses two drawings.
- After removing a stale note, search all four files (`README.md`, `README.zh-CN.md`,
  `docs/INSTALL.md`, `docs/INSTALL.zh-CN.md`) for the same paragraph so it does not survive in one
  translation. Run `test/test_docs.py` for a docs edit.
