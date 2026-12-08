# 测试方案（v2）

先看这一段，后面的图都是它的展开。

这个项目把一台安卓手机变成 iPad 上的虚拟手柄：手机每 200 ms 发一个 UDP 包，iPad 上的守护进程 `dsipadd` 转给 RetroArch 里的 `rdmfi`，`rdmfi` 假装成一个 MFi 手柄。这份文档回答三件事——测试分几层、每层能证明什么、现在还证明不了什么。

数字只有两种：**实测**（今天跑出来的）与**待测**（还没跑）。76–87 s 是实测，40–50 s 是目标，中间没有保证。

看不懂的词见 `TEST-GLOSSARY.zh-CN.md`。

## 1 系统长什么样

**1.1 谁跟谁说话（图 1）**

```mermaid
flowchart LR
  subgraph P["Android · OPPO R17 Pro"]
    UI["UI<br/>MainActivity · MapActivity · PadView"]
    CORE["core/*<br/>Stick · Proto · FrameCadence · Route"]
    BUS["PadBus<br/>UDP"]
    UI --> CORE --> BUS
  end
  subgraph I["iPad 4 · iOS 12.5.8 · 越狱"]
    D["dsipadd<br/>0.0.0.0:9000"]
    APP["DsiPad.app<br/>127.0.0.1:9009"]
    R["rdmfi.dylib<br/>RetroArch 进程内"]
    RA["RetroArch<br/>mfi_joypad"]
    R --> RA
  end
  BUS -->|"帧 200 ms · NAME / HELLO 5 s<br/>THEME · GONE · OPEN"| D
  D -->|"127.0.0.1:9003"| R
  D -->|"127.0.0.1:9009"| APP
  D -->|"PING 0.5 s"| BUS
  APP -.->|"THEME 回推"| BUS
```

读图一句话：手机到 iPad 只有一条 UDP 线（9000），iPad 内部两条环回线（9003 给手柄、9009 给界面），外加一条 0.5 s 的探针反过来问手机在不在。

**1.2 一帧包和一次探针（图 2）**

```mermaid
sequenceDiagram
  participant P as 手机 PadBus
  participant D as dsipadd · 9000
  participant R as rdmfi · 9003
  participant A as RetroArch
  loop 每 200 ms
    P->>D: 帧（8 向 + 按键）
    D->>R: 原样转发
    R->>A: 假 MFi 按键
  end
  loop 每 0.5 s
    D->>P: PING
    P-->>D: PONG，端口号要对上
    D->>R: RTT（端口, 毫秒）
    R->>A: HUD 上色：低于 10 绿，到 16 黄，超过 16 红
  end
  Note over D,P: 3 秒没有帧，卡片转灰
```

三个数字要记住：200 ms 一帧、5 s 一次报到、3 s 没帧就判离线。改一处要同改两端和 `FrameCadenceTest` / `HelloBeaconTest`。

HUD 是 `rdmfi` 在 RetroArch 里画的一条悬浮条，颜色由 `rdlogic.h` 的 `RDHudPick` 决定。它不在 Android，也不在 `DsiPad.app`。`RDHudPick` 是纯函数，`test/LogicTest.m` 已经编同一份头文件，所以阈值映射可以单测；屏幕上真实的颜色只能从 `rdmfi` 的探针取。

## 2 每个程序能看见什么

先定义两个词。「环回」是自己发给自己，包不出网卡；「假 iPad」是 `ios/test/fakeipad.c` 编出来的一个 Windows 程序，只收包、只做判定，没有界面。

这张表只为一句话服务：**一条用例只能检查它看得见的东西。** 假 iPad 里没有界面，所以它证明不了卡片变灰；手机上的用例看不见 iPad 的屏幕，只能读 iPad 写的状态文件。

| 程序 | 负责什么 | 测试能看到什么 | 今天 |
|---|---|---|---|
| JVM（本机 Java） | `core/*`、`Cfg`、`MacroStore` | 返回值、异常、JaCoCo | 有数字 |
| 手机 App | Activity、PadView、`PadBus` | UiAutomator 找控件；覆盖率未开 | 界面能测，覆盖没数字 |
| 报文发送（手机侧） | 报文字节与发送节奏 | JVM 里换个假 `Transport`（假的发送通道）；环回里由 Python 直接发字节 | 有 |
| `dsipadd` | 收包分类、RTT | 编成 Windows 程序后真发 UDP；覆盖率未接 | 用例有，覆盖没数字 |
| `DsiPad.app` | 卡片、皮肤、设置 | `state.json` 里的状态、`tap.json` 自点 | 有，但只读模型 |
| `rdmfi` | 按键映射、HUD 上色 | UDP 探针（待做）、`rdlogic.h` 纯函数 | 未覆盖：无自动化出口 |
| RetroArch | 真正读手柄 | 没有出口 | 未覆盖：无自动化出口 |

## 3 四层

分层只看一件事：这条用例跑起来要几台机器。不看它测的是什么——同样是「切皮肤」，在 iPad 上点一下算 L3，连着手机一起验就是 L4。

| 层 | 测什么 | 怎么跑 | 现在 |
|---|---|---|---|
| L1 单元与契约 | 29 个纯逻辑类、报文基准、生成物一致、没人调用的成员 | JVM、逐字节比对、引用扫描 | 26 + 9 + 2 s |
| L2 环回与弱网 | 守护进程的判定逻辑、收包分类、PONG 位号、RTT 平滑 | 编成 Windows 程序，真发 UDP；弱网用 `Proxy`（固定种子） | 24 条，9 s |
| L3 单端界面 | 手机界面 25 条；iPad 界面 4 组 | UiAutomator 按文字找控件；`state.json` 加 `tap.json` | 34 个场景 |
| L4 真机黄金路径 | 两台真机器加 `rdmfi` 的全链路 | 5 条路径，条件轮询 | 没测过 |

**3.1 L1 单元与契约。定义：不碰网络、不启动别的程序的用例。** 输入进去、返回值出来，或者只读文件——契约和引用扫描连编译都不做。它回答「这段判断对不对」。跑得最快也最实：29 个纯逻辑类行与分支都满了，报文有 6 行基准。

**3.2 L2 环回与弱网。定义：两个程序隔着真实 socket 说话，两头都在本机。** 端口是真的，字节是真的，只是包不出网卡；中间还能插一个代理，故意丢包、拖慢、乱序。它回答「这串字节进来，会被怎么处理」。

这一层只跑 C。`daddlogic.h` 是守护进程的判定逻辑，`dslogic.h` 是 iPad 界面的判定逻辑，两份都是纯 C，编成 Windows 程序后真发 UDP。`ios/test/fakeipad.c` 里 `_WIN32` 分支用 Winsock，Linux/WSL 用 POSIX，同一份源码两处都能编。手机那一侧跑不进来：`PadBus` 引了 `android.content.Context` 和 `android.view.KeyEvent`，桌面 JVM 起不来，所以手机侧逻辑继续在 JVM 里用一个假 `Transport` 测。

环回里的「手机」是 Python 冒充的：用例自己开一个 UDP socket，把 `DS4P 1 k01 …`、`NAME 1 无线控制器 …` 这样的一行字节 `sendto` 到 `127.0.0.1`，再读假 iPad 写下的每包一行日志。它证明的是「这些字节进来之后被怎么处理」，不是「手机会不会按时发」——200 ms 的发送节奏在 JVM 的 `FrameCadenceTest` 里测，真机上才验整条链路。

**3.3 L3 单端界面。定义：只有一台机器的界面被驱动，另一端不参与。** 断言落在屏幕上的字，或者 App 自己写的状态文件。它回答「模型变了，屏幕跟没跟」。这一层分两半：Android 25 条用 UiAutomator，按文字找控件（现在还没有 id）；iPad 4 组靠 `tap.json` 让 App 自己点自己，再读 `state.json`。iPad 这 4 组是设置页齿轮、语言档、13 套皮肤重绘、黑屏层长按退出。

**3.4 L4 真机黄金路径。定义：手机、iPad、RetroArch 三方同时在，缺一个这条就红。** 它回答「整条链路通不通」，不回答「某个判定对不对」——那些在 L1、L2 已经问过了。所以只留 5 条，2–3 分钟：首次发现配对、摇杆与按键连发、后台切回主题追平、断网 3 s 灰卡恢复、槽位切换。真机慢且脆，语义已经在 L2 跑透，这里只验"两台真机器连得上、按键到得了"。

## 4 门禁

```mermaid
flowchart TD
  A["pre-commit · 55 s<br/>契约 2 s · deadcode 10 s · JVM 24 s<br/>iPad 11 s · 环回 9 s"] --> B["pre-push · 约 90 s<br/>+ 打包 18 s + 覆盖率 15 s"]
  B --> C["pre-release · 未实测<br/>5 条真机 · 手机界面<br/>APK 校验 · 归档 · rdmfi 探针"]
  A -.->|"任何一项跳过就算红"| E["环境不在"]
```

`pre-commit` 今天 55 s，账是：契约 2 s、引用扫描 10 s、JVM 24 s、iPad 11 s、环回 9 s（环回已换 Windows 原生，原来在 WSL 里 30 s）。`pre-push` 约 90 s，多了打包 18 s 和覆盖率 15 s。`pre-release` 没实测。

40 s 以内只能靠并行：契约与引用扫描同时起，能省掉 10 s。

## 5 弱网怎么造

不用 Linux 的 `tc netem`，用一个小代理夹在"测试手机"和"假 iPad"之间：能丢包、加延迟、乱序、重复，随机种子固定，同一颗种子每次跑出同样的序列。代码是 `test/test_fakeipad.py` 里的 `Proxy`，四条用例分别验丢三成、乱序与 40 ms 延迟、重复、全丢。

它能证明：包分类对不对、该转的有没有转、RTT 算得对不对、PONG 的端口校验严不严。

它证明不了：卡片变灰（那在 iPad 界面里），也造不出真实 NAT 的端口老化、MTU 分片丢失、Wi-Fi 重传造成的成串抖动。

## 6 真机只留 5 条，iPad 单机不砍

5 条就是 3.4 里列的那些。砍的理由是真机慢、脆、要两台机器同时在场。

iPad 单机那 4 组留下，作为 3.3 的 iPad 分支。iPad 没有 XCTest，这 4 组是唯一能证明界面真的变了的自动化；砍掉它们，`state.json` 写得再准，也只能说明模型对了。

## 7 三个探针

「探针」就是程序自己写出来给测试读的状态，测试不用截图，也不用抓日志。

**7.1 `state.json`**：现有字段不动，新增 `renderedTheme`（界面按哪套皮肤画完）与 `cardGrey`（有没有卡片按灰态画）。写在布局与 `render` 之后，不读模型——`theme` 说“该画哪套”，`renderedTheme` 说“实际画的是哪套”，换肤时两者短暂不同，正是重建没走到。代码已进 `DsiPad.m`，要等下一次 iOS 构建才生效；`domain.py` 里有 `painted()` / `wait_painted()` / `card_grey()`，字段没写时返回 `None`，不会假装通过。`test/test_contract.py` 把写的一方、读的一方和用例读的名字钉在一起，任何一边改名都先红。

**7.2 `rdmfi` 探针**：开关用文件 `/tmp/doubao/rdmfi_probe`，不用环境变量——RetroArch 由 SpringBoard 拉起，拿不到 shell 的环境变量。回传 `seq`、`buttons_mask`、`dpad`、`frames`、`hud`。写入要原子（临时文件再改名）并按帧限流，别把 `/tmp` 写爆。**未做。**

**7.3 `tap.json`**：已有，iPad 自己点自己的钩子。

## 8 覆盖率：哪里有数字，哪里没有

```mermaid
flowchart LR
  J["JVM · core / Cfg / MacroStore"] -->|"JaCoCo"| N["有数字"]
  U["Android 界面 · Activity / PadView"] -->|"覆盖率未接"| N
  C["纯 C · daddlogic / dslogic"] -->|"llvm-cov 未接"| N
  I["DsiPad.app"] -->|"状态字段 + 自点钩子"| O["套件能验"]
  R["rdmfi"] -->|"UDP 探针"| O
  A["RetroArch mfi_joypad"] -->|"无自动化出口"| H["未覆盖"]
```

四句话：JVM 有数字（16.0% / 31.9%，`core/` 29 个类满）；Android 界面与纯 C 都是"能接、没接"；iPad 与 `rdmfi` 只能由真机用例验；RetroArch 最后一跳没有自动化断言。

## 9 难点

1. **只有一台 Mac，还会睡。** 它现在只干一件事：编 `dslogic.h`。可那是纯 C，Windows 的 clang 也能编，所以这不是必须，是选择。
2. **地址会漂。** 配置里 `phone.serial` 是 USB 序列，实际常是无线 `adb`；Mac 与 iPad 的 IP 同理。
3. **只有一台手机。** 34 个场景的坐标按 1080×2340 手算，换机就碎；手机界面现在全靠 `By.text` 找控件，控件没有 id。
4. **没有 Xcode。** Mac 上只有 Command Line Tools，没有 iOS SDK 和 `simctl`，iPad 的 UIKit 覆盖率与模拟器界面真做不了——这是唯一真需要 Mac 的地方。
5. **等待靠 `sleep`。** `test/bdd` 里 60 处 `time.sleep(0.3–3 s)`，机器慢就随机红。
6. **状态文件不等于屏幕。** 跨端场景几乎都断在 `state.json`，它只证明 App 自己认为的状态。
7. **relay 与 `rdmfi` 没有出口。** 只能证明"发了"，证不了"收到并当成按键"；探针补一半，最后一跳仍未覆盖。
8. **真弱网造不出来。** 代理能造丢包与乱序，造不出 NAT 老化、MTU 分片、Wi-Fi 重传。

| 难点 | 影响 | 怎么根治 | 成本 |
|---|---|---|---|
| 状态文件不等于屏幕 | 文件绿、屏幕错 | 每个跨端场景补一条看界面的检查 | 低 |
| 坐标写死 | 换机即碎 | 按文字找控件，逐步补 id | 中 |
| `sleep` 等待 | 随机红 | `wait_until(条件, 超时)` | 低 |
| 设备层没数字 | 不知道哪段没跑 | 手机界面与纯 C 接覆盖率 | 中 |
| 绑在 Mac 与 WSL 上 | 提交看机器醒没醒 | 两套纯 C 编到 Windows 原生 | 中 |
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



