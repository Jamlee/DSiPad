---
name: submit-pr
description: How to commit and open a DSiPad pull request with the right test level, including the fast path that skips local tests for docs/skills-only changes or when the owner waives them. Use when asked to commit and open, create or submit a PR, or push a branch for review.
---

# Submit a PR

Pick the lightest honest path from the diff. Never claim a test ran when it did not.

## Pick the test path

Read the final diff first: `git diff --name-only origin/main...HEAD`.

- **Docs / skills only** — the whole PR touches only `*.md`, `CHANGELOG.md`, `.agents/skills/**/*.md`,
  `.gitignore`, or other non-executable files: no `android/`, `ios/`, `test/`, `scripts/`, `tools/`,
  `site/`, and no executable file anywhere — a `.py`, `.java`, `.m`, `.sh` or `.bat` under
  `.agents/skills/` is code, whatever folder it sits in. **Run the two contract suites that read
  documents and skills**, then skip the rest of the gate:

  ```sh
  python -m pytest test/test_docs.py test/test_skills.py -q
  ```

  They assert the numbers the prose states, the `CHANGELOG.md` language and every skill's
  frontmatter, so a document is exactly what they catch, and they take seconds where the gate takes a
  minute. A hand-run pytest writes `pytest-manual.jsonl`, which `merge()` skips. Commit and push with
  `--no-verify`, and say in the PR body: `Gate skipped: docs/skills only; the doc and skill contract
  cases pass.`
- **Owner waives tests** — the owner says “不用测试 / 直接提交 / 直接提 PR” or equivalent. Skip local
  tests for this PR, commit and push with `--no-verify`, and write the waiver and which layers were
  skipped in the PR body. Do not carry the waiver to a later PR.
- **Code changed** — run `python test\gate.py --level pre-commit` before commit and make it green.
  For push, run the matching higher level only when its environment is present and the owner asks;
  device layers (`pre-push`, `device`, `pre-release`) are not casual local checks. If an environment
  is missing, say so with exit 2 or in the PR body, push with `--no-verify` only when the owner still
  wants the PR opened, and list the layers not run. CI still runs on every PR.

## Steps

1. **Check the tree.** `git status --short` must show only intended files. Never stage scratch
   files from the temp directory, `local-*` skills, `out/`, or unknown files. Before committing or
   pushing, `git fetch origin`; if `origin/main` moved, update the branch with the `rebase-worktree`
   skill first and re-run the chosen test path on the rebased tree. History must stay one straight
   line (`git log --merges --oneline origin/main..HEAD` is empty). CI evaluates the PR merged with
   the latest `main`, so a green run on an old base does not prove the PR is green.
2. **Name the branch.** A worktree branch keeps the worktree folder's name exactly (for example
   worktree `t3-349ed8e1-49ca3ec21e6210b5` uses branch `t3-349ed8e1-49ca3ec21e6210b5`). Do not invent a
   `<scope>/<topic>` name or rename it to a topic slug; renaming detaches the naming from the worktree
   and a GitHub rename closes the open PR. If a branch is misnamed, rename it to match the worktree
   and open a fresh PR on the corrected name.
3. **Commit.** Stage explicit paths. Message on one line: `scope: summary`, imperative,
   capitalized, no trailing period; body says why. Use `--no-verify` only on a skip/waiver path;
   otherwise let the pre-commit hook run.
4. **Push.** `git push --no-verify -u origin <branch>` on a skip/waiver path; otherwise a normal
   push. Never push to `main`.
5. **Open the PR.**
   `gh pr create --repo Jamlee/DSiPad --base main --head <branch> --title "<commit summary>" --body "<body>"`
   The body has two short parts: **Summary** (what changed and why) and **Tests** (what ran with
   its count, or the doc-and-skill contract line / owner waiver, plus the layers not run).
6. **Report** the PR URL, the commit, and the test statement. Do not merge unless the owner asks.
   After merge, clean the branch and worktree per `local-repo-hygiene` and `rebase-worktree`.

## Never

- Run tests "just in case" on a PR the owner explicitly waived.
- Commit on `main`; `.githooks/pre-commit` refuses it. A commit goes on a branch that is opened as
  a PR.
- Push or open a PR without the owner's go-ahead.
- Push after `main` moved without rebasing and re-running the chosen test path.
- Turn a skipped test into "all tests pass" in the PR body or the reply.
