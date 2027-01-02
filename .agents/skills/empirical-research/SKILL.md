---
name: empirical-research
description: How to check an idea before building it in DSiPad: the cheapest layer that can prove or kill it, how to measure, and what counts as evidence. Use before writing code for a bug, a performance claim, or a new feature.
---

# Empirical research

Do not ask what a command can answer; do not build what a small experiment can kill.

## Cheapest layer that can falsify the idea

1. Read the code and tests; find the pure owner in `core/` or `ios/*logic.h`.
2. Pure case: JVM or C logic suite (`test/test_ipad_small.py` for `dslogic.h` / `rdlogic.h`).
3. Loopback: `test/test_fakeipad.py` against `fakeipad`.
4. Contract and golden: `test/test_contract.py`, `test/test_docs.py`,
   `test/golden/pad_frame.txt`.
5. AVD and artefacts: `--level pre-push`, `--level pre-release`, `release-smoke`.
6. Real devices: `--level device` only when the owner asks; one run answers every device layer
   (`device-real`, `bdd-single`, `bdd-cross`, all 36 UI cases), so bring every device question to
   that pass; do not ask for a second window or run a subset to check one thing sooner.

If the idea only changes a pure decision, stop at step 2 and do not touch a device.

## Measure

- Name the metric and where it is read before changing anything: trace output, probe files,
  `ok N/M`, gate timing, `merged.json`.
- Verify the metric measures the claimed cost; a proxy that cannot move is not evidence.
- State the measurement scope before quoting a number; never widen it to the whole machine or run.
- Compare before and after under the same conditions and report the range.

## Evidence

- Reproduce a bug before fixing it; a failing case that passes by name, with expected and actual,
  is proof. A bug nobody can reproduce cannot block.
- To test a check itself, plant the bug on purpose, confirm the check turns red, remove the plant.
- Device evidence is the log or probe read from the device, not a screenshot looking right.
- A case whose premise is a saved preference or system switch sets that state first and records it.

## Missing environment

- Exit 2 fast with a reason; never wait it out, retry, reload, or skip.
- AVD comes from `ANDROID_SERIAL` or `.env`, never guessed; a locally started emulator is refused.
- A busy device lease exits 3; do offline work, never start a second run on the same device.
