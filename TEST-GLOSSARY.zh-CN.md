# 测试术语

给 `TEST-PLAN.zh-CN.md` 配的词典。英文原样，中文只作解释；能指名的写产品，指不出的明说「本项目自定义」。

## 规模与门禁

**`small` / `medium` / `large`**
一次跑要几台机器：一台、一个局域网、一片机群。Google《Software Engineering at Google》第 11–14 章按这个分。Bazel 的 `size` 属性是同名的另一件事——它管超时与内存，不管机器数。本项目 `pre-commit` 以 small 为主，环回那 18 条是例外。

**`pre-commit` / `pre-push` / `pre-release`**
越往后越贵的三道闸。Git 自带 `pre-commit` 与 `pre-push` 两个钩子名，`pre-release` 是本项目加的第三档，不是行业术语。

**`test pyramid` / 70-20-10**
Mike Cohn 2009 年画的三角：底层单测多，顶层端到端少。Google 2015 年在 Testing Blog《Just Say No to More End-to-End Tests》给过自己的比例，70 / 20 / 10。

**`Test Impact Analysis` / selective testing**
只跑受本次改动影响的用例，不每次全量跑。Bazel 的增量测试、Google TAP 基于构建依赖图做筛选都属此类，用来把 `pre-commit` 压在秒级。本项目尚未接入。

**`quarantine`**
隔离区。用例偶发抖动但一时修不完时，不删也不让它卡死主干，而是移出阻塞门禁、单独统计通过率并限期修复。Google 2016 年《Flaky Tests at Google》里的核心治理手段。

## 测试形态

**`unit` / `instrumented` / `E2E`**
`unit` 跑在 JVM 上，不碰设备；`instrumented` 是 Android 的说法，APK 装进设备或模拟器里跑，工具链是 AndroidX Test、Espresso、UiAutomator；`E2E` 从一头走到另一头。本项目三层分别是 `android/test`、`android/app/appTest`、`test/bdd`。

**`BDD`**
用客户能读的句子写场景，每句绑一个 step 函数。Dan North 提出，Cucumber 定下 Gherkin 语法（`Feature` / `Scenario` / `Given`），Python 侧是 `pytest-bdd` 与 `behave`。本项目 34 个场景直接驱动真机。

**`smoke` / `manual`**
`smoke` 只验装得上、打得开；`manual` 是人眼看的项，归 release checklist，例如 HUD 颜色、iPad 上卡片的排布。

**`property-based testing`**
不写死单组输入输出，只声明不变量（例如「编码再解码等于原值」），框架自动生成大量边界输入；失败后自动 `shrinking`，把反例缩成最小可复现输入。鼻祖是 Haskell 的 QuickCheck，Python 是 `Hypothesis`，Java 是 `jqwik`。

**`fuzzing` + Sanitizer**
往解析器灌畸形、截断、随机字节流，专找 crash 与越界。C/C++ 常用 Clang 的 `libFuzzer` 或 `AFL++`，配 ASan / UBSan / TSan 抓内存踩踏与数据竞争。本项目 `ios/daddlogic.h` 尚未接入。

**`differential testing`**
差分测试。同一批随机输入同时喂给两个独立实现，比对两边输出是否一致，不必手写预期值。适合校验双端协议解析是否对齐。

**`contract testing`**
消费端与提供端各自在本地验证是否满足同一份接口契约，不必每次拉起双端联调。代表产品是 `Pact`；本项目用 `protocol.json` 生成双端代码，属于 schema 驱动的静态契约。

## 基准与契约

**`golden file`**
把一段输出钉成文件，下次逐字节比。Chromium 的 `web_tests` 用 `-expected.txt` / `-expected.png`，Go 生态用 `testdata/` 加 `-update` 开关重写。重写必须由人显式触发，否则基准会跟着 bug 一起漂。本项目是 `test/golden/pad_frame.txt`，`-Dgolden.update=1` 才重冻。

**`snapshot testing`**
同一件事在前端的实现：Jest 把渲染结果存成 `.snap`，`jest -u` 重写，`--ci` 下不许写新快照。Meta 的 Jest 让它成了 React 项目的默认做法。本项目不做。

**`conformance`**
不看某一次输出，看产出是否符合一份共同约定。Protocol Buffers 有 conformance suite 验线格式，Kubernetes 有 conformance 验集群行为，W3C 有 `web-platform-tests`。本项目指两端生成物必须一致：`protocol.json` 生成的 `Proto.java` 与 `proto.h` 对不上就红。

## 数字类

**`coverage`（line / branch）**
哪些行、哪些分支被执行过。Java 是 JaCoCo，Android 用 `testCoverageEnabled true` 打开；Objective-C 与 C 是 `llvm-profdata` + `llvm-cov`。它只说跑过，不说对不对。

**`diff coverage`**
增量覆盖率。不卡历史代码的总体数字，门禁只查本次改动新增或修改的行有没有被测到。代表做法是 JaCoCo 配 `diff-cover`，适合存量项目渐进落地。

**`mutation testing`**
往业务代码里注入小故障（`>` 改 `>=`、删一行调用），再跑测试看能不能变红（kill mutant），用来戳穿「覆盖率高但断言走过场」。Java 是 `PIT`，Python 是 `mutmut`。

**`dead code`**
声明之后没人读的成员。Java 编译器不报，Google 的 Error Prone 有 `UnusedMethod` 这一条。本项目 `test/deadcode.py` 读写分开计数（自定义），当前 0 命中。

**`flaky`**
同一份代码、同一台机器，有时绿有时红。Google 2016 年写过《Flaky Tests at Google and How We Mitigate Them》，做法是隔离、重跑、统计。本项目的高发点是 `time.sleep` 等待。

**`skip`**
环境不在场时记跳过。pytest 的 `skip` 不等于通过；本项目 `gate.py` 在 `pre-commit` 遇到 skipped 直接抛错，这是项目规则。

## 稳定性

**`hermetic`**
用例不依赖外网、固定端口、系统时间或宿主残留文件，每次从隔离的临时目录与随机端口起跑，换台机器或并发跑结果一致。Google 测试体系的核心原则。

**`condition-based waiting`**
条件轮询。轮询直到条件满足或超时，替代固定 `time.sleep`：机器快时毫秒级过，卡顿时也不误红。Java 常用 `Awaitility`，Python 侧一般自写 helper。

**`fake clock`**
虚拟时钟。把取时间、定时器、随机种子抽成可注入接口，测试里手动推进，把秒级等待压到微秒。Android 协程用 `TestCoroutineScheduler`；本项目只在 JVM 层用，BDD 仍靠 `sleep`。

## 跨端

**`probe` / `test hook`**
产品里专门留给测试读的出口，测试不必截图也不必抓日志。Michael Feathers 把这类能不改代码就改变行为的地方叫 seam。危险在于 probe 只能证明 App 自己认为的状态。本项目是 iPad 的 `Documents/state.json` 与手机的 `files/state.json`。

**`loopback`**
`127.0.0.1`，不出网卡。本项目把 `dsipadd` 的收包判定抽进 `ios/daddlogic.h`，由 `ios/test/fakeipad.c` 编成 Windows 程序（Winsock；Linux 用 POSIX 分支），24 条用例真发 UDP。

**`record & replay`**
把联调时抓到的真实报文序列录成 fixture 存进仓库，之后在 `loopback` 层离线回放，复现异常包序，不必每次摆两台真机。本项目尚未接入。

**`netem`**
Linux 内核的排队规则，`tc qdisc add dev … netem delay 100ms loss 5%` 能在本机造出丢包与乱序。WSL2 里能跑，本项目不接：弱网改用 `test/test_fakeipad.py` 里的 `Proxy`（固定种子，丢包 / 延迟 / 乱序 / 重复），因为 `pre-commit` 要能在 Windows 上跑。

**`Tier 1–4`**
本项目自定义的跨端分层：真机同 LAN / loopback / netem / 模拟器矩阵。行业里没有这套编号，别当通用术语引用。

## 不做

**`visual regression` / screenshot diff**
逐像素比 UI 截图，Chromium 的 pixel tests、Percy、Applitools 都属此类。本项目不做：只有一台 ColorOS，屏幕含动态数字，iPad 没有 XCTest target。

## 容易混的四对

- `golden file` 与 `snapshot`：机制一样。前者多指手工钉的少量关键输出，后者指框架自动生成、数量很大的渲染快照。
- `coverage` 与 `conformance`：前者问这行跑过没有，后者问产出跟约定一致不一致。
- `coverage` 与 `mutation testing`：前者问代码被执行过没有，后者问代码被改坏时测试抓不抓得住。
- `probe` 与 log：probe 是字段名稳定的结构化约定；日志给人看，措辞随时能改，测试不该依赖。
