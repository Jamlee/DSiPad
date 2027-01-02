---
name: project-goals
description: DSiPad's priorities and how each one is measured. Use to rank competing work, judge whether a task is done, or decide what wins when two goals conflict.
---

# Project goals

DSiPad turns a gamepad read by an Android phone into small UDP frames that a jailbroken iPad
presents to RetroArch or PPSSPP as a fake MFi controller. The goal is play that feels native: every
press, release and stick movement reaches the game, in order, with no freeze and no stuck button.

## Priorities, highest first

1. **The input path is correct on real devices.** Press and release both arrive; no packet stalls
   behind control work; the controller appears when a port is assigned. A change is done when it is
   verified at the layer that can fail, not at a proxy.
2. **Verification is honest.** A green run states what it covered and what it did not. Missing
   hardware is named, never skipped or faked. Floors only go up.
3. **Releases are repeatable.** SemVer stages alpha → beta → rc → release; one artefact per level;
   rc is promoted, not rebuilt.
4. **The repo stays small and true.** One source per fact, docs match code, stale components are
   deleted.
5. **Reach** (more controller models, themes, UI polish) comes after the four above.

## How each is measured

| Goal | Measure |
|---|---|
| Input path | `python test\gate.py --level pre-commit` green, floors from `test/floors.json`; phone probes `files/state.json`, `vpad.json`, `acc.json`, `page.json`; iPad `Documents/state.json`; HUD latency under 10 ms green, up to 16 ms yellow, above red; reorder count stays 0 |
| Honest verification | `out/test-results/run.json` lists `layers_not_run`; floor only rises on a green run; iPad suite prints `ok N/M` per area against `EXPECTED` |
| Build and artefact | `--level pre-push`: APK, androidTest, AVD, iPad UI. `--level pre-release`: artefact checks, archive to `dist/v<version>/`, `test_deb.py`. `--level device` only when the owner asks |
| Release | one version in `test/contract.json`; package named `dsipad_<version>_iphoneos-arm.deb`; changelog and every version mention move in the same commit |
| Docs | `test/test_docs.py` and `test/test_contract.py` pass; docs state facts and rules only |

## What "done" means

- The change is in the working tree, or committed with the owner's go-ahead, with no unrelated edits.
- The lowest gate that covers it has run and passed, or the reason it could not is stated.
- The reply names the verified numbers and the layers that did not run.

## When goals conflict

- Offline green conflicts with "the device was never exercised": say so before a release, and run
  `--level device` when the owner is present and asks. That one run covers every device layer, so
  it is the only request for the device; do not spend a window on a subset.
- Speed conflicts with wire correctness: every packet is an absolute snapshot, so a late packet
  overwrites newer state. Measure the cost that matters before changing a cadence.
- A new feature conflicts with simplicity: ship the version that deletes or reuses first.
