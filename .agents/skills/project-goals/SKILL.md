---
name: project-goals
description: DSiPad's priorities, each with its measure, baseline, target and guardrail. Use to rank competing work, judge whether a task is done, or decide what wins when goals conflict.
---

# Project goals

Higher goal wins when two conflict.

| # | Goal | Measure | Baseline | Target | Guardrail (must not get worse) |
|---|---|---|---|---|---|
| 1 | Correct input path on real devices | `--level device` layers; probe files (`files/state.json`, `vpad.json`, `acc.json`, `page.json`; iPad `Documents/state.json`); HUD latency | Read the last green device run in `out/test-results/run.json`; do not copy a stale number | Press and release both arrive; controller appears when a port is assigned | Press/release mismatch = 0; reorder = 0; HUD under 10 ms green, up to 16 ms yellow, above red |
| 2 | Honest verification | `out/test-results/run.json` `layers_not_run`; gate floors | Current `test/floors.json` | Owed layers run on real hardware; skipped cases = 0 | Floors never lower; missing hardware is named or exit 2, never skipped or faked |
| 3 | Repeatable release | `test/contract.json` version; staged artefact per level; `dist/v<version>/` | Last released version | SemVer alpha → beta → rc → release; rc is promoted, not rebuilt | One artefact per level; no hand copy into `dist/`; changelog and every version mention move in one commit |
| 4 | Small and true repo | `test/test_docs.py`, `test/test_contract.py` | Current green gate | Docs match code; one source per fact | No machine values or secrets in repo; stale components deleted |
| 5 | Reach (more controllers, themes, UI polish) | Supported models and themes in `devices.json` / `assets/themes/` | Current list | New capability covered by its layer | Cannot lower goals 1–4 |

## Done means

- The change is in the working tree, or committed with the owner's go-ahead, with no unrelated edits.
- The lowest gate that covers it ran and passed, or the reply says why not.
- The reply names the verified numbers and the layers that did not run.

## Conflict defaults

- Input correctness beats latency tuning; every packet is an absolute snapshot, so measure the cost
  that matters before changing cadence.
- Offline green does not prove the real device path; say what was not exercised, and bring every
  device question to the single `--level device` run when the owner asks.
- A new feature loses to the version that deletes or reuses first.
