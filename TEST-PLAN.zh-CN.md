# 测试方案

这份文档写三件事：跑测试要什么环境、测试怎么排、结果在哪看。术语见 `TEST-GLOSSARY.zh-CN.md`。

## 1 软件环境

### 1.1 监听端口

| 端口 | 谁听 | 用途 |
|---|---|---|
| 9000 | `dsipadd`（`0.0.0.0`）、手机 `PadBus` | 手机 → iPad 唯一的一条线；探针 `PING` / `PONG` 与 `FORGET` 同口 |
| 9003 | `rdmfi`（回环） | 收帧注入；`dsipadd` 往这里推 RTT |
| 9009 | `DsiPad.app`（回环） | 守护进程镜像帧给界面；手机直接发 `THEME?` / `HELLO` 到这里，绕过守护进程 |

只有这三个监听口。9001 / 9002 只活在常量里、两端都没 bind，已从 `protocol.json` 删掉；relay 是设置页的开关，端口由 `DSIPAD|RELAY_UP` 上报。端口与 token 只写在 `protocol.json`，改完跑 `python test\gen_proto.py`。

### 1.2 机器

| 机器 | 系统 | 干什么 | 怎么连 |
|---|---|---|---|
| 本机 | Windows | 跑门禁、编 Android、跑环回与契约 | — |
| Mac 虚拟机 | macOS 11.7.11 · Xcode 12.5.1 · x86_64 | 编并跑 iPad 纯逻辑（`ios/test/LogicTest.m`） | `ssh -p 2223 jamlee@192.168.1.11`，地址在 `AGENTS.local.md` 的 `mac.*` |
| AVD 实验室 | API 26–30 五台（`Android8` … `Android11`） | 手机侧行为、实体手柄热插拔（要可 root 的 `/dev/uinput`） | `http://192.168.1.10:18080`，客户端 `test/emutray.py` |
| 手机 | OPPO R17 Pro `PBDM00` · Android 10 · ColorOS V7.1 | 手机界面、跨端两条腿之一 | 无线 `adb` |
| iPad | mini 2 · iOS 12.5.8 · 越狱 | 守护进程、`rdmfi`、界面自点 | `plink`，口令 `alpine` |

仓库没有 Xcode 工程，Mac 目前只用来编那份纯 C 头文件。模拟器和 iOS 12 真机不是同一个世界，模拟器上的结论不当判据；Mac 连上后第一件事是 Xcode 许可是否已同意，没同意连 `clang` 都拒绝编译。

### 1.3 状态探针

探针是程序自己写出来给测试读的状态，测试不截图、不抓日志。

| 文件 | 谁写 | 字段 |
|---|---|---|
| `Documents/state.json`（iPad） | `DsiPad.app`，每秒一次 | `theme`、`themeIdx`、`renderedTheme`、`cardGrey`、`bg`、`hideBg`、`langMode`、`relay`、`logCount`、`zh`、`devices`（每张卡 `key` / `name` / `padNo` / `ip` / `online`）、`phoneIps`、`ts` |
| `files/state.json`（手机） | 手机 App | 只有皮肤这一小块：`theme`、`themeIdx`、`source`、`ts` |
| `files/vpad.json` | 手机 App | 屏幕手柄投递计数：`tx`、`fail`、`err`、`ts` |
| `files/acc.json` | 手机 App | `on`、`ts`；顶栏按它画，场景拿它跟 `settings get secure` 对照 |
| `files/page.json` | 手机 App | 映射页与连招页：`page`、`tab`、`map`、`saved`、`rowY`、`saveXy`、`keyXy`、`tabXy`、`macroRow`、`macroPick`、`macroNow`、`wipeXy`、`ts` |
| `Documents/tap.json` → `tap.out.json` | 测试写、App 回 | iPad 自点：`found`、`landed`、`sent`、`point`、`modal`、`theme` |

字段名是契约：改字段要同改 `test/bdd/domain.py`，`test/test_contract.py` 两边不一致时先红。`rdmfi` 探针未做（开关走 `/tmp/doubao/rdmfi_probe`）。

### 1.4 本地配置与前置检查

- 唯一配置文件是 `AGENTS.local.md`（gitignore），`test/localenv.py` 按 `key = value` 读。地址、序列、密钥都写死在这里，不靠发现；仓库里不放模板。
- 跑真机前先 `python test\preflight.py`：手机 `mWakefulness`、`stay_on_while_plugged_in`、无障碍开关、语言档，iPad 的 `WHOAMI` 应答与日志心跳。哪项不满足就记 SKIP 并点名。
- 只能由人做的三件：手机常亮、iPad 解锁且自动锁设为永不、`lang` 不是 `en`（`en` 会让 18 条中文文案断言假红）。

## 2 测试矩阵

### 2.1 分层测试

判据只有一条：这条用例要几台机器。同一个「切皮肤」，在 iPad 上点一下是 L3，连着手机验就是 L4。

| 层 | 判据 | 怎么跑 | 能证明 |
|---|---|---|---|
| L1 单元与契约 | 不碰网络，0–1 台机器 | JVM、逐字节比对、引用扫描、Mac 上编纯 C | 判断对不对、生成物一致 |
| L2 环回 | 本机两个进程，真 socket，包不出网卡 | `fakeipad` 编成 Windows 程序后真发 UDP，中间可夹代理 | 这串字节进来怎么处理、注入链路本身 |
| L3 单端界面 | 1 台机器 | 手机按文字与 `page.json` 断言；iPad 用 `tap.json` 自点 | 模型变了屏幕跟没跟 |
| L4 真机 | 2 台机器 + RetroArch | `test_device.py` 6 条 + 跨端 14 个场景，条件轮询 | 整条链路通、两端状态对得上 |

- L2 的代理固定种子，可丢包、延迟、乱序、重复，同一颗种子每次同样的序列；它验的是分类与端口校验，不是真实网络。
- L3 手机侧 12 个场景：位号弹窗、熄屏黑幕、皮肤页、虚拟手柄、映射页、卡片收起与置前。iPad 侧三组：皮肤切换与重绘（13 套）、设置页齿轮与语言档、relay 与清空与关闭。
- L4 只问「两台真机器连得上、按键到得了、两端状态对得上」，判定逻辑的语义在 L1 / L2 已经问过。
- 条数不写进本文，门禁每次现算。

### 2.2 质量门禁

低档是高档的子集，只加不换。

| 档 | 跑什么 | 耗时 |
|---|---|---|
| `--level pre-commit` | L1 全部 + L2 | 约 1–2 min |
| `--level pre-push` | 加 APK 构建、androidTest 编译、变异检查、手机屏幕 12 个场景与热插拔 2 个场景 | 约 4 min |
| `--level pre-release` | 加模拟器、真机 6 条、iPad 单机与跨端场景、产物校验、归档 | 约 25 min |

四条规矩：

- SKIP 不算通过，任一条跳过就不打印「通过」；`--allow-skip` 是显式豁免，放行了哪几条会打印出来，原因写进 commit message。
- 变异检查：把已知缺陷一条条放回去（现 8 条），指定用例必须变红，还原后必须变绿。
- 同一时间只跑一个门禁：抢 `out/gate.lock`，抢不到就报占用者 pid 并 `exit 3`，不排队也不覆盖。
- 不纳入的四件事：界面截图比对、给 Activity 和绘制类补单测、覆盖率、只跑改动相关的用例。

## 3 报告分析

### 3.1 报告历史

`history.dir` 下的 `dsipad.db`（本机 `A:\test\DSiPad`），每次运行追加一遍：

| 表 | 列 |
|---|---|
| `runs` | `id`、`at`、`level`、`records`、`problems`、`commit_sha`、`spec_hash` |
| `cases` | `run_id`、`case_id`、`name`、`layer`、`status`、`duration_ms`、`skip_reason`、`mounts` |

`case_id` 与 `run_id` 上各有索引，原始整运行 JSON 在 `runs/<run_id>.json`，与 `merged.json` 同构。跨运行的问题都查这里，现成读法是 `python test\history.py --report`：

```sql
-- 最近若干次运行里状态翻过面的用例
SELECT case_id, group_concat(status) FROM (
  SELECT c.case_id, c.status FROM cases c JOIN runs r ON r.id = c.run_id
  ORDER BY r.at DESC LIMIT 3000
) GROUP BY case_id HAVING count(DISTINCT status) > 1;
```

### 3.2 当前报告

`out/test-results/merged.json`，判定只读它：

```json
{"spec_hash": "...", "level": "pre-push", "started_at": "...", "records": [ { ... } ]}
```

| 字段 | 用途 |
|---|---|
| `id` / `case_id` | `id` 一次执行唯一，`case_id` 跨运行稳定 |
| `status` | `passed` / `failed` / `skipped` / `pending`，`skipped` 必带 `skip_reason` |
| `layer` | `unit` / `contract` / `loopback` / `bdd-single` / `bdd-module` / `bdd-cross` / `device-emulator` / `device-real` / `build` / `ui` |
| `duration_ms`、`mounts`、`behaviors`、`scenarios` | 耗时、挂在哪个套件、行为与场景清单 |
| `description` | 前提、期望、失败会怎样；空的一条让门禁直接失败 |
| `error` / `skip_reason` / `source` | 红在哪、为什么没跑、哪个 runner 写的 |

控制台另外打三段给人看的字，判定不读它们：`== 按层 ==`（条数与耗时）、`== 自动化测试 ==`（按 P0/P1/P2 列每个套件的用例数与「有通过 / 未覆盖 / 本阶段未执行」）、`== 因果链 ==`（五段链路乘四种失败形态，每格填守着它的套件，空格是没人守）。