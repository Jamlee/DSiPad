# 测试方案

这份文档讲三件事：跑测试要什么环境、测试怎么分层、结果在哪看。

用例怎么写、门禁有哪些规矩、`layer` 字段怎么取值，见 `AGENTS.md`。

## 1 软件环境

### 1.1 监听端口

| 端口 | 谁听 | 用途 |
|---|---|---|
| 9000 | `dsipadd`（`0.0.0.0`）、手机 `PadBus` | 手机 → iPad 唯一的一条线；`PING` / `PONG` 与 `FORGET` 也走这个口 |
| 9003 | `rdmfi`（回环），只给 RetroArch | 收帧注入；`dsipadd` 往这里推 RTT |
| 9004 | `rdmfi`（回环），只给 PPSSPP | 同上，单独一个口，后台卡住的 RetroArch 抢不走 |
| 9009 | `DsiPad.app`（回环） | 守护进程把帧镜像给界面；手机直接发 `THEME?` / `HELLO` 到这里 |

一共这四个监听口。9001 / 9002 只活在常量里，两端都没 bind，已经从 `protocol.json` 删掉。

端口与协议字只有一份来源 `protocol.json`。改完跑 `python test\gen_proto.py`。

### 1.2 机器

| 机器 | 系统 | 干什么 | 怎么连 |
|---|---|---|---|
| 本机 | Windows | 跑门禁、编 Android、跑环回与契约 | — |
| Mac 虚拟机 | macOS · Xcode · x86_64 | 编 iPad 纯逻辑（`ios/test/LogicTest.m`）、跑 iPad 界面 XCUITest | `MAC_HOST` / `MAC_PORT` / `MAC_USER`，写在 `.env` |
| AVD | 实验室 192.168.1.11 上的 `Android10`（API 29） | 手机侧行为、simpad 假手柄热插拔（要 `/dev/uinput`）、发行包上机 | `ANDROID_SERIAL` 或 `.env` 的 `EMULATOR_SERIAL` 指到它，脚本是 `test/uipad.py` |
| 手机 | OPPO R17 Pro `PBDM00` · Android 10 · ColorOS V7.1 | 手机界面、跨端的一端 | 无线 `adb`，序列写在 `PHONE_SERIAL` |
| iPad | mini 2 · iOS 12.5.8 · 越狱 | 守护进程、`rdmfi`、界面自点 | `plink`，地址与口令写在 `IPAD_IP` / `IPAD_HOSTKEY` / `IPAD_PASSWORD` |

本机启动的模拟器（`emulator-…`）不进测试。它和实验室那台共用一份 userdata，状态栏厚度也不一样，
所以它的红绿既不代表实验室，也不代表手机。就算 `ANDROID_SERIAL` 指名也拒绝，没有开关能放开。
AVD 拿不到就是 `exit 2`，不拿手机顶上。

iPad 上三件产物（`DsiPad`、`rdmfi.dylib`、`dsipadd`）一律在 Mac 上交叉编译，设备上不编任何东西。
模拟器只跑界面用例，只证明「控件找得到、点得中」，不当产品判据。Mac 连上后第一件事是确认 Xcode
许可已同意，没同意时连 `clang` 都拒绝编译。

### 1.3 状态探针

探针是程序自己写出来给测试读的状态。测试不截图，也不抓日志。

| 文件 | 谁写 | 字段 |
|---|---|---|
| `Documents/state.json`（iPad） | `DsiPad.app`，每秒一次 | `theme`、`themeIdx`、`renderedTheme`、`cardGrey`、`bg`、`hideBg`、`langMode`、`logCount`、`zh`、`devices`（每张卡 `key` / `name` / `padNo` / `ip` / `online`）、`phoneIps`、`ts` |
| `files/state.json`（手机） | 手机 App | 只有皮肤这一小块：`theme`、`themeIdx`、`source`、`ts` |
| `files/vpad.json` | 手机 App | 屏幕手柄投递计数：`tx`、`fail`、`err`、`ts` |
| `files/acc.json` | 手机 App | `on`、`ts`；顶栏按它画，场景拿它跟 `settings get secure` 对照 |
| `files/page.json` | 手机 App | 映射页与连招页：`page`、`tab`、`map`、`saved`、`rowY`、`saveXy`、`keyXy`、`tabXy`、`macroRow`、`macroPick`、`macroNow`、`wipeXy`、`ts` |
| `Documents/tap.json` → `tap.out.json` | 测试写，App 回 | iPad 自点：`found`、`landed`、`sent`、`point`、`modal`、`theme` |

字段名是契约。改字段要同时改 `test/bdd/domain.py`，两边不一致时 `test/test_contract.py` 先红。
`rdmfi` 的探针没做，开关走 `/tmp/doubao/rdmfi_probe`。

### 1.4 配置与前置检查

- 本机配置只有 `.env`（gitignore），`test/localenv.py` 按 `KEY=value` 读；键清单是不含值的
  `.env.example`。地址、序列、密钥都写在这里，不靠发现。
- 手机侧不再走 `run-as`：`test/phone.py` 以 root 读写 App 的文件与无障碍开关，root 入口由
  `test/rootshell.py` 找（`su`、Magisk 两条路径、`/data/local/tmp/su`），并探出它的命令形状
  （`su -c cmd` 或 `su 0 sh -c cmd`）。给不了 root 的机器读回空串、写回 False，不退回对话框。
- 跑真机前先 `python test\preflight.py`。它看手机的 `mWakefulness`、`stay_on_while_plugged_in`、
  无障碍开关和语言档，也看 iPad 的 `WHOAMI` 应答与日志心跳。哪项不满足，`--level device` 就在第
  一条用例之前拒绝运行，并点名缺什么。
- 只能由人做的三件：手机常亮、iPad 解锁且自动锁设为永不、`lang` 不是 `en`。`en` 会让按中文文案
  找控件的用例假红。

## 2 测试矩阵

### 2.1 分层

判据只有一条：这条用例要几台机器。同一个「切皮肤」，在 iPad 上点一下是 L3，连着手机验就是 L4。

L1–L4 是本文的规模分组，不是报告里的字段。报告按工具链分 `layer`，两者的对照在 3.1。

| 层 | 判据 | 怎么跑 | 能证明 |
|---|---|---|---|
| L1 单元与契约 | 不碰网络，不碰设备 | JVM、逐字节比对、引用扫描；iPad 纯 C 逻辑要 Mac 上的 clang，归 `pre-push` | 判断对不对、生成物一致 |
| L2 环回 | 本机两个进程，真 socket，包不出网卡 | `fakeipad` 编成 Windows 程序后真发 UDP，中间可以夹代理 | 这串字节进来怎么处理、注入链路本身 |
| L3 单端界面 | 1 台机器 | 手机按文字与 `page.json` 断言；iPad 用 `tap.json` 自点 | 模型变了，屏幕跟没跟 |
| L4 真机 | 2 台机器 + RetroArch | `test_device.py` 加跨端场景，条件轮询 | 整条链路通、两端状态对得上 |

- L2 的代理用固定种子，可丢包、延迟、乱序、重复，同一颗种子每次同样的序列。它验的是分类与端口
  校验，不是真实网络。
- L3 手机侧：位号弹窗、熄屏黑幕、皮肤页、虚拟手柄、映射页、卡片收起与置前。iPad 侧三组：皮肤
  切换与重绘（每套一格）、设置页齿轮与语言档、清空与关闭。
- L4 只问「两台真机器连得上、按键到得了、两端状态对得上」。判断逻辑的语义在 L1 / L2 已经问过。
- 条数不写进本文。`test/floors.json` 记着每一档每一层跑绿时的条数，少一条就红。

### 2.2 门禁

四档按顺序往严里排：`pre-commit` ⊂ `pre-push` ⊂ `pre-release`，逐级只加不换。

`device` 不在这条链上。它只测真手机与真 iPad，不与 `pre-release` 挂钩，只有人明确说「真机测试」
时才跑。

| 档 | 跑什么 | 耗时 |
|---|---|---|
| `--level pre-commit` | L1 的 JVM 与契约部分 + L2。iPad 纯 C 要 Mac 的 clang，不在这档 | 约 40–60 s |
| `--level pre-push` | 加 APK 构建、androidTest 编译、iPad 纯 C 逻辑（Mac 上编）、手机侧行为（映射与连招、热插拔，在 AVD 上）、iPad 界面 XCUITest（Mac 的模拟器）。不接真机；要一台 Mac，够不到就整档 `exit 2` | 约 7 min |
| `--level pre-release` | 同 `pre-push` 的全套，再加 AVD 上的实体手柄热插拔与发行包上机、产物校验（APK 与 `.deb`）、归档。不碰真机 | 约 7 min |
| `--level device` | 真机 6 条、手机界面 36 条（手机）、iPad 单机与跨端场景；设备空出来才跑 | 约 25 min |

五条规矩：

- 开跑前先查依赖（`require_env()`）。`pre-commit` 要 python + Gradle/JDK + SDK + clang，因为环回
  套件要把 `fakeipad` 编成 Windows 程序；`pre-push` 再加 AVD（`ANDROID_SERIAL`，没设时用 `.env` 的
  `EMULATOR_SERIAL`，指到实验室的 `Android10`，不接真机，本机模拟器不算）与一台装着 Xcode 的 Mac；
  `pre-release` 再加四个签名变量；`device` 要真手机、真 iPad、Gradle 与 SDK，因为手机界面那一段自己
  编两个 debug APK。缺一样就 `exit 2`，一条用例都不跑，也不写结果。要少跑某一段，用
  `--skip-build` / `--skip-ipad-ui` / `--skip-archive` 明说，那几段不进清单；`--skip-ipad-ui` 同时把
  Mac 从依赖里去掉。真机不靠旗标，它自成一档。发版时先跑 `pre-release` 出包，人点名再跑 `device`。
- 同一时间只跑一个门禁。抢 `out/gate.lock`，抢不到就报占用者 pid 并 `exit 3`，不排队也不覆盖。
- 每个套件有等待上限（一般 180 s，BDD 600 s）。超时杀掉并记失败，写明「N 秒没有返回」，不挂住
  整轮。
- 每层有用例数下限，登记在 `test/floors.json`。某一档跑绿之后，`--update-floors` 把这一档每层的
  条数写进去；平时只比对，红的 run 不写下限。还没登记过的那一档，控制台点名，不判红。每档还有一
  份「该出现的层」清单（`EXPECT_LAYERS`）：条数低于下限，或整层一条记录都没有，都红。`--skip-*`
  拿掉的层从这份清单里一并去掉。
- 不纳入的三件事：界面截图比对、给 Activity 和绘制类补单测、只跑改动相关的用例。覆盖率也不接，
  `build.gradle` 里已经去掉 JaCoCo。

### 2.3 CI

`.github/workflows/test.yml` 是 `main` 上唯一的 CI，三个 job。

| job | 跑什么 | 能证明 | 证明不了 |
|---|---|---|---|
| `gate` | ubuntu，每次 push 与 PR：`python test/gate.py --level pre-commit`、`assembleDebug` + `test/test_apk.py`、Android 10 上跑一遍 `connectedDebugAndroidTest`。APK 留 30 天，结果留 7 天 | L1 的判断逻辑与契约、L2 的环回、包名/版本/签名、Android 10 上的全部单机用例 | 其它版本的差异、画布手势、真机上的 RetroArch、控制器用例 |
| `emulator` | main 与 tag，API 30–36 各一台 AVD，`connectedDebugAndroidTest` 减掉带 `@RealScreen` 的用例 | 上面那些用例在 Android 11–16 上同样成立 | 画布上的手势、屏幕尺寸、真机上的 RetroArch |
| `ipad-ui` | `vars.DSIPAD_MACOS == '1'` 且不是 PR 时，在 `macos-14` 上跑 `test/ipad_ui.py` | iPad 界面能点、主题页列全 | 真 iPad 上的渲染 |

- Android 10 放在 `gate` 里，因为它就是手机抽屉里那台的版本，每次提交都该有一次结论。其余版本只在
  main 与 tag 上扫，PR 不必等七台模拟器。
- AVD 的屏幕固定 320x640。全屏画布拿不到窗口焦点，API 34+ 首次启动还会弹「为旧版 Android 构建」
  的系统框。按这些点判不动的用例标 `@RealScreen`，CI 用 `notAnnotation` 排除，真机上照跑。
- 各 job 同时解析同一批依赖会撞 Maven Central 的 429，所以都挂 `gradle/actions/setup-gradle@v4`
  复用 `~/.gradle`。`DSIPAD_NO_MIRROR=1` 让 Gradle 只走 `google()` 与 `mavenCentral()`。
- `ipad-ui` 默认不动：这个账号拿不到 macOS runner（探针 job 排队一秒即 `cancelled`）。绑定支付方
  式或挂自托管 Mac 之后，把仓库变量置 1。
- 真机套件不在 CI 里。`--level device` 要手机与 iPad，只在本地跑。本地 `pre-push` 与 CI 同口径：
  只用一台 AVD 与 macOS，不碰插着的真机；没有 macOS 时 iPad 那两段点名略过。
- 控制器用例也只在本地跑。CI 试过一版：装 NDK、编 `:simpad`、按 `prep` 的步骤改权限、装包、起
  App，最后卡在「拉一下找设备」这一步没有虚拟手柄应答，而且 320x640 的屏与手机布局不同。

### 2.4 本地与 CI 的分工

本地能给的结论比 CI 多：手机、iPad、Mac 三样 CI 都没有（拿不到 macOS runner，也没插真机）。
CI 反过来多的只有一件：Android 11–16 的版本扫描。

| 套件 | 层 | 它要什么 | 本地 | CI |
|---|---|---|---|---|
| 跨端一致性 `test_contract.py` | contract | 无 | 三档 | `gate` |
| JUnit 5（`core/`、占位、连招） | unit | JDK + Gradle | 三档 | `gate` |
| 自点口子 `test_hook.py` | contract | 无 | 三档 | `gate` |
| 报告格式 `test_junit_xml.py` | contract | 无 | 三档 | `gate` |
| 环回与弱网 `test_fakeipad.py` | loopback | clang | 三档 | `gate` |
| APK 构建 + `test_apk.py` | build | SDK | `pre-push`、`pre-release` | `gate`（每次 push） |
| iPad 纯逻辑 `test_ipad_small.py` | unit | macOS + clang | `pre-push`、`pre-release` | 不跑 |
| 手机侧行为：映射与连招（AVD） | bdd-single | 实验室 AVD | `pre-push`、`pre-release` | 不跑 |
| 实体手柄热插拔（AVD） | bdd-single | AVD 上的 `/dev/uinput` + 已装 `:simpad` | `pre-push`、`pre-release` | 不跑 |
| iPad 界面 XCUITest | ui-ipad | macOS + Xcode + 模拟器 | `pre-push`、`pre-release` | `ipad-ui`（默认关） |
| 手机界面 36 条（instrumented） | ui | 手机或 AVD | `device`（手机） | `gate`（API 29）、`emulator`（30–36），都减 `@RealScreen` |
| 发行包上机 `test/release_smoke.py` | release-smoke | 实验室 AVD（真机也行，本机模拟器不行） | `pre-release` | 不跑 |
| 真机链路 `test_device.py` | device-real | 手机 + iPad | `device` | 不跑 |
| BDD 单机：iPad 换肤 / 设置页齿轮 / 语言档 / 包内插画 | bdd-single | 手机 + iPad | `device` | 不跑 |
| BDD 跨端：手机跟随 / 后台追平 / 冷启动被重新认领 | bdd-cross | 手机 + iPad + 局域网 | `device` | 不跑 |
| `.deb` 内容 `test_deb.py` | build | 无（读 Mac 打好的包） | `pre-release` | 不跑 |
| 归档到 `dist/` | — | 已构建的 APK | `pre-release` | 不跑 |

- CI 的 `gate` 跑的是 `--level pre-commit`，所以那四层照旧按门禁的规矩判定。APK 与 Android 10 上
  的 instrumented 是它自己加的旁路步骤，不进 `merged.json`，红了照样退出非零。
- 本地 `pre-push` 只用一台 AVD 与 macOS，不接插着的真机：`gate.py` 的 `handset_for(avd_only=True)`
  只认 `ANDROID_SERIAL` 指过去的 AVD，不指定就 `exit 2` 点名，既不拿手机顶上，也不挑 adb 里第一
  台。AVD 要先 `python test\uipad.py prep`（root、`/dev/uinput` 可写、断网），`:simpad` 要装一次
  （`python test\uipad.py install <apk>`）。CI 在 Android 10 那一步自己做这几件事。
- production 构建（抽屉里的手机）拒绝 `adb root`，`/dev/uinput` 改不了权限，所以热插拔那一组在它
  上面过不了。能跑的是 `google_apis` 镜像起的 AVD。反过来，`adb root` 开着的时候
  `uiautomator dump` 返回空串，整套读屏都会失败，所以跑之前要 `adb unroot`。
- CI 那列写着「不跑」的，就是只有本地能给的结论。CI 全绿不代表能发版，只代表代码在这台机器和八
  台 AVD 上站得住。

## 3 报告

### 3.1 当前报告

`out/test-results/merged.json`，判定只读它：

```json
{"level": "pre-push", "started_at": "...", "records": [ { ... } ]}
```

| 字段 | 用途 |
|---|---|
| `id` / `case_id` | `id` 一次执行唯一，`case_id` 跨运行稳定 |
| `status` | 门禁写出的只有 `passed` / `failed`。`skipped` / `pending` 留在格式里，是因为 JUnit XML 有这两个标签；写结果时 `skipped` 一律翻成 `failed` |
| `layer` | `unit` / `contract` / `loopback` / `bdd-single` / `bdd-module` / `bdd-cross` / `device-emulator` / `device-real` / `build` / `ui` / `ui-ipad` / `release-smoke` |
| `duration_ms`、`mounts`、`scenarios` | 耗时、用例挂在哪些标记上、场景清单 |
| `description` | 前提、期望、失败会怎样。空的一条让门禁直接失败 |
| `error` / `source` | 红在哪、哪个 runner 写的 |
