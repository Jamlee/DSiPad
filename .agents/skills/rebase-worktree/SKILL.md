---
name: rebase-worktree
description: Update or rebuild a worktree from main while keeping every commit on one straight line, with no merge commits. Use when main moved, a PR was merged, the branch diverged, or the user asks to update or rebuild the worktree from main.
---

# Update the worktree from main

History is one line: rebase or reset, never `git merge main` into a task branch.

1. **Clean check.** `git status --short` must be empty. If it is not, stop; stash or commit with the
   owner's go-ahead. Never discard uncommitted work.
2. **Fetch and compare.** `git fetch origin`, then
   `git rev-list --left-right --count origin/main...HEAD` (left = main-only, right = branch-only).
3. **Pick the path.**
   - **Unmerged work** (right > 0 and the commits are not already in main): `git rebase origin/main`.
     Resolve conflicts, `git rebase --continue`, then verify.
   - **Work already merged** (PR merged, or `git log origin/main..HEAD` is empty): the branch is
     obsolete. Rebuild it at main: `git reset --hard main` after the fetch made `main` equal
     `origin/main`. This is the normal case right after a PR merges.
4. **Verify linear history.**
   - `git rev-list --left-right --count main...HEAD` is `0 0` (reset) or `0 N` (rebased).
   - `git log --merges --oneline main..HEAD` is empty.
   - `git log --oneline --graph --decorate -6` shows a single line.
5. **Sync the branch.** `git push --force-with-lease origin <branch>` for a rewritten or rebuilt
   branch; never plain `--force`, never push `main`. Skip local hooks with `--no-verify` only when
   the branch changes no code (see `design-principles`).
6. **Report.** State the resulting commit, the refs (`HEAD`, `main`, `origin/<branch>`) and that the
   tree is clean. Code changes need the gate run on the final commit; docs and skills do not.
