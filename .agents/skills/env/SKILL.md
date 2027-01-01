---
name: env
description: How machine-local configuration works in DSiPad: the .env file, its keys, .env.example, test/localenv.py, and what to do when a gate reports a missing dependency. Use when running a gate or device script, adding a machine value, or debugging a missing environment.
---

# Machine-local values (.env)

- Real values live in `.env` at the repo root (gitignored). `.env.example` lists every key with an
  empty value; a new machine copies it and fills in the blanks.
- Format: one `KEY=value` per line, `#` takes a whole line, quotes around a value are stripped,
  `export KEY=value` is accepted. A value already exported in the shell wins over the file.
- Reader: `test/localenv.py`. It parses the file, exports it into `os.environ` for child processes,
  and exposes `get(key)`. To add a key: add it to `KEYS` in `test/localenv.py` and add the blank
  line with a comment to `.env.example`; `test_localenv.py` checks the two against each other.
- Keys by group: toolchain (`ANDROID_HOME`, `ADB`, `JAVA_HOME_GRADLE`, `PLINK`); iPad (`IPAD_IP`,
  `IPAD_HOSTKEY`, `IPAD_PASSWORD`); Mac (`MAC_HOST`, `MAC_PORT`, `MAC_USER`, `MAC_HOSTKEY`,
  `MAC_PASSWORD`, `MAC_KEY`, `MAC_SIMULATOR`); devices (`PHONE_SERIAL`, `EMULATOR_SERIAL`); signing
  (`DSIPAD_KEYSTORE`, `DSIPAD_STORE_PASSWORD`, `DSIPAD_KEY_ALIAS`, `DSIPAD_KEY_PASSWORD`).
- Precedence: environment variable, then `.env`, then code defaults. Gradle needs `JAVA_HOME_GRADLE`
  (JDK 17+); an older `JAVA_HOME` for plain `javac` does not help it. The AVD is named by
  `ANDROID_SERIAL`, else `EMULATOR_SERIAL`. Without the four `DSIPAD_*` signing values the build uses
  the debug key, which installs but cannot ship.
- Never commit `.env`, real addresses, passwords, host keys or drive letters. Do not add a second
  machine config file; `.env` is the only one.
- A fresh worktree has no `.env` and no `.venv`. Load the keys from the main checkout's `.env` into
  the command's environment, or point `DSIPAD_PYTHON` at an interpreter that has the test
  requirements. Never copy real values into a tracked file.
- When a dependency is missing the gate prints `拒绝运行：<level> 缺 N 项依赖` and exits 2 without
  writing results. Fix the machine or export the named key. Do not retry, skip, or relax a case;
  `--skip-build`, `--skip-ipad-ui` and `--skip-archive` drop whole sections explicitly and say so.
