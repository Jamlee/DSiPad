# UI proposals

Interface proposals are single-file HTML pages, published under doubao.link and kept here so each version stays readable in git.

| Version | Date | Blocks | Link | File |
| --- | --- | --- | --- | --- |
| v1 | 2026-12-05 | — | https://4mkmsav49b2k5.doubao.link/app/app_17kcn58mmcu | (not in repo, only the published page) |
| v2 | 2026-12-05 | A1–A8 | https://4mkmsav49b2k5.doubao.link/app/app_17kcqk5ejvr | `dsipad-ui-proposal-v2.html` |
| v3 | 2026-12-05 | A1–A8 | https://4mkmsav49b2k5.doubao.link/app/app_17kcnekday4 | `dsipad-ui-proposal-v3.html` |

The fixed entry point is the latest version: v3.

## Version switching

Every version keeps its own published link, but the page itself carries a version dropdown (`#vSel`) in the header that switches v3 / v2 / v1 in place — no jump to another app, no URL change.

- v3 is the working version; v1 and v2 are read-only archives (mock-ups inert, review bars hidden via `body.archived`).
- Switching versions resets the mock-up to the main screen so an archive always opens on its first screen.

## Three pages, one file

The page is split by the header tabs into three large pages:

| Page | Contains | Mock-ups |
| --- | --- | --- |
| 设计规范 (`#pageSpec`) | A1 status/proposal, A2 device card, A3 card rules, A4 mapping layout, A5 themes, A6 screen list, A7 contrast, A8 rollout | static |
| 交互原型 (`#pagePlay`) | one large phone with 主界面 / 映射页 / 主题页 tabs, a "what you can do" list and live readouts | interactive |
| 交付状态 (`#pageReview`) | A1–A8, each marked 已解决 / 部分 / 未做 with the reason | none |

Only the interaction page is live: `isLive()` returns true only when `VER === "v3" && PAGE === "play"`. The spec page keeps the same markup with every control inert, so the pages cannot drift apart.

## Design and interaction in one artifact

A proposal page is not a static picture. The mock-up runs the same state the app would run: the stick knob is a real value with a dead zone, the trigger bars are 0–100, the theme grid re-skins every screen at once. A reviewer can drag first and decide after.

## Status rules

Each page carries numbered blocks (A1, A2, …). Status is written by whoever implements, never by the reader:

- 已解决 — the block is fully delivered, and the text says where.
- 部分 — half done; the text names the missing half.
- 未做 — not started or blocked; the text says why.

There is no review widget, no local storage, nothing for the reader to fill in. To change a block, say its id.

## Publishing a new version

1. Copy the current HTML to `dsipad-ui-proposal-v{n}.html`, bump the hero kicker and add an `<option value="v{n}">` to `#vSel`.
2. Publish as a new app (never overwrite the previous link):
   `lark-cli apps +deploy --file-path ./dsipad-ui-proposal-v{n}.html`
3. Add a row to the table above and move the "fixed entry point" line to the new version.
