---
name: empirical-research
description: How to check an idea before building it in DSiPad: the cheapest layer that can prove or kill it, how to measure, and what counts as evidence. Use before writing code for a bug, a performance claim, or a new feature.
---

# Empirical research

Do not ask what a command can answer, and do not build what a small experiment can kill.

## Pick the cheapest layer that can falsify the idea

1. **Read the code and tests.** Find the class that already decides this; most decisions have a pure
   owner in `core/` or `ios/*logic.h`.
2. **Pure case**: JVM under `android/test/`, or the C logic suite over `test/test_ipad_small.py` for
   `ios/DsiPad/dslogic.h` and `ios/rdlogic.h`. Milliseconds to seconds.
3. **Loopback**: `test/test_fakeipad.py` against `fakeipad`, which compiles `ios/daddlogic.h` and
   follows the real wire format.
4. **Contract and golden**: `test/test_contract.py`, `test/test_docs.py`,
   `test/golden/pad_frame.txt`.
5. **AVD and artefacts**: `--level pre-push`, `--level pre-release`, `release-smoke` on a disposable
   AVD.
6. **Real devices**: `--level device` only when the owner is present and asks for it. One run
   answers every device layer (`device-real`, `bdd-single`, `bdd-cross`, all 36 UI cases), so bring
   every device question to that pass; do not ask for a second window or run a subset to check one
   thing sooner.

If the idea only changes a pure decision, prove it at step 2 and do not touch a device.

## How to measure

- Write down the number and where it is read before changing anything: `logcat` under
  `PadBus.TRACE`, HUD, probe files, `ok N/M`, gate timing, `merged.json`.
- Check that the number measures the cost you think it does: the HUD times the link, not the send
  bus; the frame bitmap does not carry L1/R1. A proxy that cannot move is not evidence.
- Name the scope before quoting a number: `df /` on macOS is the sealed system volume, not
  `/System/Volumes/Data`; a preallocated file length is not copied bytes. Say what was measured and
  do not widen it to the whole machine or run.
- Compare before and after under the same conditions: same machine, warm Gradle daemon, repeated
  runs. Report the range, not one lucky run.
- A latency or throughput claim needs a measured baseline first; "looks faster" is not a result.

## What counts as evidence

- A failing case that becomes passing, run by name, with the failure message showing expected and
  actual. Reproduce a bug before fixing it; a bug nobody can reproduce cannot block.
- To test a check itself, plant the bug on purpose, confirm the check turns red, then remove the
  plant.
- Real-device evidence is the log or probe file read from the device, not a screenshot of the UI
  looking right.
- A case whose premise is a saved preference or a system switch sets that state first and records
  what it was; the master combo switch and the accessibility switch are known premise traps.

## When the environment is not there

- Fail fast: a missing device, Mac, AVD or binary is a red step or exit 2 within seconds with a
  reason. Never wait it out, retry it, reload it, or skip it.
- The AVD is named by `ANDROID_SERIAL` or `.env`, never guessed. An emulator started on this machine
  is refused.
- One gate at a time; a busy `out/gate.lock` is not waited out blindly.
- Scratch files and experiments stay out of the repo in a temp directory; never move or delete files
  the user owns.
