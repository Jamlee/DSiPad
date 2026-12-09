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

四句话：JVM 有数字（16.0% / 31.9%，`core/` 29 个类满）；Android 界面与纯 C 都是"能接、没接"；iPad 与 `rdmfi` 只能由真机用例验；RetroArch 最后一跳没有自动化断言。

## 9 难点

1. **地址会漂。** 配置里 `phone.serial` 是 USB 序列，实际常是无线 `adb`；Mac 与 iPad 的 IP 同理。
2. **只有一台手机。** 34 个场景的坐标按 1080×2340 手算，换机就碎；手机界面现在全靠 `By.text` 找控件，控件没有 id。
3. **等待靠 `sleep`。** `test/bdd` 里 60 处 `time.sleep(0.3–3 s)`，机器慢就随机红。
4. **状态文件不等于屏幕。** 跨端场景几乎都断在 `state.json`，它只证明 App 自己认为的状态。
5. **relay 与 `rdmfi` 没有出口。** 只能证明"发了"，证不了"收到并当成按键"；探针补一半，最后一跳仍未覆盖。
6. **真弱网造不出来。** 代理能造丢包与乱序，造不出 NAT 老化、MTU 分片、Wi-Fi 重传。

| 难点 | 影响 | 怎么根治 | 成本 |
|---|---|---|---|
| 状态文件不等于屏幕 | 文件绿、屏幕错 | 每个跨端场景补一条看界面的检查 | 低 |
| 坐标写死 | 换机即碎 | 按文字找控件，逐步补 id | 中 |
| `sleep` 等待 | 随机红 | `wait_until(条件, 超时)` | 低 |
| 设备层没数字 | 不知道哪段没跑 | 手机界面与纯 C 接覆盖率 | 中 |
| 环境不在就变红 | 提交被卡 | `--allow-skip --skip-reason` | 低 |
| relay 转发 | 未覆盖 | `rdmfi` 探针 + 最后一跳未覆盖 | 高 |

## 10 不做

- **界面截图比对**：只有一台机器、HUD 数字一直在跳、iPad 没有 XCTest，做出来只会天天红。
- **给 Activity 和绘制类补单测**：脱离渲染环境只能造出「看起来通过、其实没验到」，统一交给 instrumented（装进手机里跑的那种测试）。
- **覆盖率阈值**：《Software Engineering at Google》第 11 章说覆盖率不是目标，本项目不设阈值。
- **只跑改动相关的用例**：Gradle 没有这个能力，仓库又禁第三方依赖，自己写映射表比全量 26 s 更贵。

## 11 报告怎么读

门禁最后打印 `== 自动化测试 ==`，只有这一段，不落文件。没有 HTML 页面，也没有报告框架：曲线、图形、交互都属于要多花时间维护的东西，读结果的人只有一个。

套件 `id` 的写法是 `前缀-两位序号`。前缀对应一组测试套件，序号只是组内顺序，不是优先级，也不是测试层。优先级读 `level`，执行阶段读 `stage`；前缀的家族与定义只写在 `test/behaviors.json` 的 `prefixes` 里。

**结果只有一个格式。** 各 runner 写同一份 `test-results/v1`：`out/test-results/*.jsonl`，一行一个 JSON 对象。JUnit 5 写 `junit5.jsonl`，pytest 写 `pytest.jsonl`，设备脚本写自己的文件。`gate.py` 合并成 `merged.json`，逐条校验；坏行、重复 `id` 或清单里没有的套件都直接让门禁失败，不静默过滤。`status` 只认 `passed / failed / skipped / pending`，`skipped` 必须带 `skip_reason`。判定只读 `merged.json`，不读原始 `*.jsonl`。

套件标了 `stage` 时，低阶段把这一行记成「本阶段未执行」，不算未覆盖；到对应阶段再按真实结果判定。报告只认自动化执行结果，人工检查不是一行，也不能算通过。

其余入口：

- 复跑：`python test\gate.py --level pre-commit --skip-device`，约 90 s，要 `JAVA_HOME`、`ANDROID_HOME`、带 `pytest` 的 Python。
- 控制台三张表：`== 按层 ==`（条数 / 通过 / 跳过 / 失败 / 耗时，现算）、`== 自动化测试 ==`（每个套件的用例数、P0 覆盖、未覆盖）、`== 覆盖口径 ==`（五层有没有数字）。
- 数字落点：`out/jacoco.xml`、`coverage.txt`、`deadcode.txt`；JUnit XML 在 `android/app/build/test-results/testDebugUnitTest/`。
- 单套件：`python -m pytest test\test_contract.py`、`test\test_fakeipad.py`、`test\bdd -m small`。BDD 只有 `small` 与 `medium` 两个 marker，没有 `golden`。
- 本项目自造的说法：`Tier 1–4`、gate 打印的「口径就绪 n/5」、`pre-release` 这一档、`behaviors.json` 里 `decision` 的第三个值 `blocked`（想测但外部卡住，门禁不红，缺口照旧列出来）。
- 断言的软处：BDD 看 `state.json`，instrumented 看 `By.text`，都不看像素。
- 首跑最可能失败的三处：路由器把两台设备隔开（AP isolation）或 iPad 休眠，UDP 直接不通；`rdmfi` 探针与注入链没对齐；Winsock 分支第一次编译（`WSAStartup` 漏了会报 10093，`SOCKET` 不能当 `int` 用，`recvfrom` 超时返回 `SOCKET_ERROR` 加 `WSAETIMEDOUT`，别当成 0 长度包）。
- Winsock 已接：`ios/test/fakeipad.c` 的 `_WIN32` 分支里有 `WSAStartup`，`bind` 失败返回 3 并打 `address already in use`，`WSAETIMEDOUT` 按超时处理、不当空包。
- 版本事实：AGP 9.2.0 的 `BuildType` 同时有 `testCoverageEnabled`、`enableUnitTestCoverage`、`enableAndroidTestCoverage`（`javap` 查过），`testCoverageEnabled` 没有被移除。

控制台另外打三段给人看的字，判定不读它们：`== 按层 ==`（条数与耗时）、`== 自动化测试 ==`（按 P0/P1/P2 列每个套件的用例数与「有通过 / 未覆盖 / 本阶段未执行」）、`== 因果链 ==`（五段链路乘四种失败形态，每格填守着它的套件，空格是没人守）。