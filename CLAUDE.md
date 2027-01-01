@AGENTS.md

Everything about this repository lives in `AGENTS.md`. This file is only an entry point: a symlink
needs admin rights or developer mode on Windows, a single import line does not.
Machine-specific values (addresses, passwords, drive letters) belong in `.env`, which is never
committed; `.env.example` lists the keys.
