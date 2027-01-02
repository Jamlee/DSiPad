---
name: resource-lock
description: Serialize shared DSiPad hardware across worktrees and agents with lease locks in the OS temp directory: real phone, real iPad, lab AVD, Mac simulator host, each worktree or main checkout, and worktree/branch administration. Use before touching any shared device, editing a shared checkout, or changing git worktrees and branches.
---

# Shared resource leases

Locks live in the OS default temp directory, under `<temp>/dsipad-locks/`. Every worktree and
agent on this machine sees the same files; nothing is stored in the repo or under a fixed drive
path. The script is tracked with this skill, so every worktree gets the same implementation.

Resources:

- `phone` — the real phone over adb.
- `ipad` — the real iPad over ssh.
- `avd` — the lab Android AVD.
- `mac` — the Mac simulator / Xcode host.
- `workspace` — one worktree or the main checkout. The path defaults to the current directory;
  pass `--path <dir>` when acting on another tree. Only one writer per tree at a time.
- `git-admin` — cross-tree git changes: `git worktree add/remove`, `git branch -d/-D`,
  `git fetch --prune`, `git push --delete`.

## Commands

```sh
python .agents/skills/resource-lock/scripts/lease.py acquire --resource phone --owner <owner> --purpose "<what>"
python .agents/skills/resource-lock/scripts/lease.py acquire --resource phone --resource ipad --owner <owner> --purpose "<what>"
python .agents/skills/resource-lock/scripts/lease.py status --resource phone
python .agents/skills/resource-lock/scripts/lease.py release --resource phone --owner <owner>
```

Wrap a command so the lease is released when it exits:

```sh
python .agents/skills/resource-lock/scripts/lease.py run --resource phone --owner <owner> --purpose "<what>" -- <command>
python .agents/skills/resource-lock/scripts/lease.py run --resource workspace --path <dir> --owner <owner> --purpose "<what>" -- <command>
```

- Exit `0`: acquired / released / free. Exit `3`: busy; do not touch the resource. Exit `4`:
  release refused because the owner does not match.
- Holding several resources acquires them in a fixed order; if one is busy the locks already taken
  are released, so a failed run leaves nothing behind.
- Never edit or delete a lock you do not own. A lease expires after `--ttl` seconds (default 3600)
  so a dead agent cannot block forever. Always release after a failure.
- If a device is busy, do offline work first; never start a second run on the same device.

## Code already takes the locks

Gate sections and device scripts acquire their own leases; do not wrap them in a second manual
lease, because the child sees the parent's `DSIPAD_LEASES` and does not lock again.

- `test/gate.py --level device` holds `phone` and `ipad` for the whole real-device level.
- `test/gate.py` AVD sections hold `avd`; the iPad UI section holds `mac`; checking the environment
  holds the same resources only while the probe runs. Offline compile and unit steps hold none.
- `test/device_ui.py`, `scripts/install.py phone`, `preflight.py`, `release_smoke.py` acquire
  `phone`; `scripts/install.py ipad` and `scripts/ipad.py` acquire `ipad`; `test/uipad.py` and the
  AVD side of `release_smoke.py` acquire `avd`; `test/ipad_ui.py` acquires `mac`.
- A busy resource makes the script exit `3` before touching it. `test/leases.py` is the shared
  helper: it loads `lease.py`, skips resources already held by an ancestor, and releases its own.

## When to hold what

- Editing files or resolving conflicts in a worktree or the main checkout: `workspace` for that
  tree. Hold it for the edit/commit window, not for a long device run.
- `git worktree add/remove`, branch delete, prune, remote branch delete: `git-admin` in addition to
  the tree's `workspace` lease where relevant.
- Real-device run or any direct adb or ssh command on the phone or iPad: the matching `phone` or
  `ipad` lease. An AVD run takes `avd`; a Mac simulator run takes `mac`. Pure file edits,
  `pre-commit`, and JVM/loopback tests need no device lease.
- **Performance measurement and analysis:** hold only the one target being measured (`phone`,
  `ipad`, `avd`, or `mac`). Do not take `workspace`, `git-admin`, or unrelated devices, and do not
  run with no lock. Keep the lease from before the first sample until the last sample is captured
  (wrap the capture command with `lease.py run --resource phone ...`), then release it and analyze
  the logs offline without a lock.
- Worktrees stay isolated: one task, one worktree, one branch. Do not edit another agent's dirty
  worktree; report it instead.

## One device window, every device question

A phone or iPad is lent for a short while, not for the length of a task: once the lease is held,
ask everything only a device can answer in the same run. `python test\gate.py --level device` is
that run: one install, then `device-real`, `bdd-single`, `bdd-cross` and all 36 UI cases, under one
`device` lease. Do not add or use a narrower device shortcut (a class preset, a smoke subset,
`--filter`) to check something sooner: it spends the window for a fraction of the answers, and the
device is usually gone before the next question. Anything an offline layer can answer goes first,
without the lease.

## Leave no trash in the debug environment

- Do not invent files on the phone, iPad, AVD, or Mac home. Use the app's own probe paths and the
  one temp directory (`/tmp/dsipad/` on the iPad; app files dirs on the phone; the script-owned
  `~/dsipad-ui/` on the Mac).
- Debug dumps belong in the task scratch directory, not on a device. Remove what you pushed.
- After a run, remove your `/data/local/tmp/<scratch>` copy on the phone, remove only the Mac dirs
  you created, and stop helpers you started. Do not uninstall or replace shared app data without
  the owner or the documented `--replace`.
- If you find stray files that are not yours, report them; do not silently delete another agent's
  work.
