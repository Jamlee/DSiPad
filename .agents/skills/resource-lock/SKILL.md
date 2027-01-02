---
name: resource-lock
description: Serialize shared DSiPad resources across worktrees and agents with lease locks in the OS temp directory: each worktree or main checkout, worktree/branch administration, and the single debug environment. Use before editing a shared checkout, changing git worktrees or branches, or touching the phone, iPad, AVD, Mac simulator, or a device-level gate.
---

# Shared resource leases

Locks live in the OS default temp directory, under `<temp>/dsipad-locks/`. Every worktree and
agent on this machine sees the same files; nothing is stored in the repo or under a fixed drive
path. The script is tracked with this skill, so every worktree gets the same implementation.

Three resources:

- `device` — the single shared debug environment: phone, iPad, lab AVD, Mac simulator, and any
  device-level gate or script (`device`, `pre-push`, `pre-release`, `device_ui.py`, `install.py`,
  `preflight.py`, adb or ssh to a device, AVD start/stop).
- `workspace` — one worktree or the main checkout. The path defaults to the current directory;
  pass `--path <dir>` when acting on another tree. Only one writer per tree at a time.
- `git-admin` — cross-tree git changes: `git worktree add/remove`, `git branch -d/-D`,
  `git fetch --prune`, `git push --delete`.

## Commands

```sh
python .agents/skills/resource-lock/scripts/lease.py acquire --resource workspace --owner <owner> --purpose "<what>"
python .agents/skills/resource-lock/scripts/lease.py status --resource workspace
python .agents/skills/resource-lock/scripts/lease.py release --resource workspace --owner <owner>
```

Wrap a command so the lease is released when it exits:

```sh
python .agents/skills/resource-lock/scripts/lease.py run --resource device --owner <owner> --purpose "<what>" -- python test\gate.py --level device
python .agents/skills/resource-lock/scripts/lease.py run --resource workspace --path <dir> --owner <owner> --purpose "<what>" -- <command>
```

- Exit `0`: acquired / released / free. Exit `3`: busy; do not touch the resource. Exit `4`:
  release refused because the owner does not match.
- Never edit or delete a lock you do not own. A lease expires after `--ttl` seconds (default 3600)
  so a dead agent cannot block forever. Always release after a failure.
- If `device` is busy, do offline work first; never start a second device run or a second AVD.

## When to hold what

- Editing files or resolving conflicts in a worktree or the main checkout: `workspace` for that
  tree. Hold it for the edit/commit window, not for a long device run.
- `git worktree add/remove`, branch delete, prune, remote branch delete: `git-admin` in addition to
  the tree's `workspace` lease where relevant.
- Device, AVD, Mac, or device-level gate: `device` for the whole run. Pure file edits,
  `pre-commit`, and JVM/loopback tests need no `device` lease.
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
