# 测试方案

这份文档写三件事：跑测试要什么环境、测试怎么排、结果在哪看。用例怎么写、门禁有哪些规矩、`layer`
字段怎么取值，见 `AGENTS.md`。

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
| Mac 虚拟机 | macOS · Xcode · x86_64 | 编 iPad 纯逻辑（`ios/test/LogicTest.m`）、跑 iPad 界面 XCUITest | `mac.host` / `mac.port` / `mac.user`，写在 `AGENTS.local.md` |
| AVD 实验室 | API 26–30 五台（`Android8` … `Android11`） | 手机侧行为、实体手柄热插拔（要可 root 的 `/dev/uinput`） | `emulator.url`，客户端 `test/emutray.py` |
| 手机 | OPPO R17 Pro `PBDM00` · Android 10 · ColorOS V7.1 | 手机界面、跨端两条腿之一 | 无线 `adb`，序列见 `phone.serial` |
| iPad | mini 2 · iOS 12.5.8 · 越狱 | 守护进程、`rdmfi`、界面自点 | `plink`，地址与口令见 `ipad.*` |

`ios/DsiPad.xcodeproj` 只在 Mac 上编 App 与界面用例；`rdmfi` 和守护进程仍在设备上 `clang`。模拟器和 iOS 12 真机不是同一个世界，模拟器只证明「控件找得到、点得中」，不当产品判据；Mac 连上后第一件事是 Xcode 许可是否已同意，没同意连 `clang` 都拒绝编译。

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
- 跑真机前先 `python test\preflight.py`：手机 `mWakefulness`、`stay_on_while_plugged_in`、无障碍开关、语言档，iPad 的 `WHOAMI` 应答与日志心跳。哪项不满足，`pre-release` 就在第一条用例之前拒绝运行并点名。
- 只能由人做的三件：手机常亮、iPad 解锁且自动锁设为永不、`lang` 不是 `en`（`en` 会让按中文文案找控件的用例假红）。

## 2 测试矩阵

### 2.1 分层测试

判据只有一条：这条用例要几台机器。同一个「切皮肤」，在 iPad 上点一下是 L3，连着手机验就是 L4。
L1–L4 是本文的规模分组，不是报告里的字段；报告按工具链分 `layer`，两者的对照在 3.1。

| 层 | 判据 | 怎么跑 | 能证明 |
|---|---|---|---|
| L1 单元与契约 | 不碰网络，不碰设备 | JVM、逐字节比对、引用扫描；iPad 纯 C 逻辑要 Mac 上的 clang，归 `pre-push` | 判断对不对、生成物一致 |
| L2 环回 | 本机两个进程，真 socket，包不出网卡 | `fakeipad` 编成 Windows 程序后真发 UDP，中间可夹代理 | 这串字节进来怎么处理、注入链路本身 |
| L3 单端界面 | 1 台机器 | 手机按文字与 `page.json` 断言；iPad 用 `tap.json` 自点 | 模型变了屏幕跟没跟 |
| L4 真机 | 2 台机器 + RetroArch | `test_device.py` 6 条 + 跨端 14 个场景，条件轮询 | 整条链路通、两端状态对得上 |

- L2 的代理固定种子，可丢包、延迟、乱序、重复，同一颗种子每次同样的序列；它验的是分类与端口校验，不是真实网络。
- L3 手机侧 13 个场景：位号弹窗、熄屏黑幕、皮肤页、虚拟手柄、映射页、卡片收起与置前。iPad 侧三组：皮肤切换与重绘（13 套）、设置页齿轮与语言档、relay 与清空与关闭。
- L4 只问「两台真机器连得上、按键到得了、两端状态对得上」，判定逻辑的语义在 L1 / L2 已经问过。
- 条数不写进本文，门禁每次现算。

### 2.2 质量门禁

低档是高档的子集，只加不换。

| 档 | 跑什么 | 耗时 |
|---|---|---|
| `--level pre-commit` | L1 的 JVM 与契约部分 + L2（iPad 纯 C 要 Mac 的 clang，不在这档） | 冷约 40–60 s，增量约 10 s |
| `--level pre-push` | 加 APK 构建、androidTest 编译、iPad 纯 C 逻辑（10 条，Mac 上编）、手机侧行为（映射与连招、热插拔，在 AVD 上）、iPad 界面 XCUITest（在 Mac 的模拟器上） | 热约 7 min，冷约 16 min |
| `--level pre-release` | 加模拟器、真机 6 条、手机界面 35 条（instrumented）、iPad 单机与跨端场景、产物校验、归档 | 约 25 min |

五条规矩：

- 门禁开跑前先查依赖（`require_env()`）：`pre-commit` 要 python + Gradle/JDK + SDK + clang（环回套件要把 `fakeipad` 编成 Windows 程序），`pre-push` 再加可 root 的 AVD 与 Mac 上的 Xcode，`pre-release` 再加真手机、真 iPad 与实验室地址。缺一样就 `exit 2`，一条用例都不跑，也不写结果。要少跑某一段用 `--skip-build` / `--skip-device` / `--skip-ipad-ui` / `--skip-emulator` / `--skip-archive` 明说，那几段不进清单。
- 同一时间只跑一个门禁：抢 `out/gate.lock`，抢不到就报占用者 pid 并 `exit 3`，不排队也不覆盖。
- 每个套件有等待上限（一般 180 s，BDD 600 s）。超时杀掉并记失败，写明「N 秒没有返回」，不挂住整轮。
- 每层有用例数下限（`test/gate.py` 的 `MIN_CASES`），每档还有一份「该出现的层」清单（`EXPECT_LAYERS`）：条数低于下限、或整层一条记录都没有，都红。`--skip-*` 拿掉的层从这份清单里一并去掉。
- 不纳入的三件事：界面截图比对、给 Activity 和绘制类补单测、只跑改动相关的用例。覆盖率也不接（`build.gradle` 里已去掉 JaCoCo）。

## 3 报告分析

### 3.1 当前报告

`out/test-results/merged.json`，判定只读它：

```json
{"level": "pre-push", "started_at": "...", "records": [ { ... } ]}
```

| 字段 | 用途 |
|---|---|
| `id` / `case_id` | `id` 一次执行唯一，`case_id` 跨运行稳定 |
| `status` | 门禁写出的只有 `passed` / `failed`；`skipped` / `pending` 留在格式里是因为 JUnit XML 有这两个标签，写结果时 `skipped` 一律翻成 `failed` |
| `layer` | `unit` / `contract` / `loopback` / `bdd-single` / `bdd-module` / `bdd-cross` / `device-emulator` / `device-real` / `build` / `ui` / `ui-ipad` |
| `duration_ms`、`mounts`、`scenarios` | 耗时、用例挂在哪些标记上、场景清单 |
| `description` | 前提、期望、失败会怎样；空的一条让门禁直接失败 |
| `error` / `source` | 红在哪、哪个 runner 写的 |

