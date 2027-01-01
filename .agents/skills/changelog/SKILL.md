---
name: changelog
description: How to write and fix CHANGELOG.md in DSiPad so entries are English-only, user-visible, and tied to the version bump rules. Use when adding a version section, editing CHANGELOG.md, or noticing Chinese text in it.
---

# Changelog

`CHANGELOG.md` is an English document. It follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/)
and [Semantic Versioning](https://semver.org/spec/v2.0.0.html), and it is the only changelog file.

## Rules

- **English only.** No CJK characters anywhere, including quoted UI labels, game titles, and
  button names. Translate them: `选右` → "pick right"; `锁` → "Lock"; `三国战纪` → "Knights of
  Valour". If a code identifier or preference key is the exact thing that changed, write it in
  backticks; otherwise use plain English.
- **A quoted label is the app's own English.** The phone app carries both languages in one call
  (`L.s("清空，回到没选过", "Clear the pick")`), so a backticked label reads that second string out of
  the source, never a translation of your own. The bench app (`android/simpad`) is Chinese only:
  there is no second string to quote, so name its buttons as plain words.
- **User-visible changes only.** One bullet per change the owner or player can notice. Do not list
  internal refactors, test additions that change no behaviour, or file moves unless they change the
  shipped artefact.
- **Say what changed and why it matters.** Past tense is not required; keep the file's existing
  style: start with the new behaviour, then the old failure in one short sentence.
- **Sections.** `Added`, `Changed`, `Fixed`, `Removed`, `Deprecated`, `Security`. Omit empty ones.
  A version heading is `## [<version>] - YYYY-MM-DD`, and `0.1.0` keeps its `· first public release`
  suffix.
- **Inline code** for commands, flags, paths, file names, config keys, and log tokens. Product names
  (RetroArch, PPSSPP, Android, iPad) stay plain.
- **Version bump touches all owners in one commit** (see `AGENTS.md` section 5):
  `test/contract.json`, `android/app/AndroidManifest.xml`, `android/app/build.gradle`,
  `CHANGELOG.md`, the `dpkg -i` version lines in `README.md` and `README.zh-CN.md`, both install
  docs, and the version label and download link on both site pages.

## Editing an existing entry

1. Find every non-English run in `CHANGELOG.md` (CJK range `\u4e00-\u9fff`).
2. Rewrite with the English meaning, not transliteration and not a raw Chinese quote. Keep the
   behavioural claim identical; do not add claims the change did not make.
3. Re-read the paragraph: the sentence must still read naturally when the UI label becomes plain
   English.

## Guard

`test/test_docs.py` holds a contract case that rejects CJK characters in `CHANGELOG.md`. When that
case fails, fix the changelog text; never weaken or delete the case.
