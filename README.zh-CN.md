# DSiPad

用 PS4 / Xbox 手柄玩越狱 iPad 上的模拟器，不用买 MFi 手柄。iPad mini 2 跑 iOS 12 时，系统既不支持 Xbox 手柄，也不支持 DS（DualShock 4）；手柄只能配到手机上，输入转发进 iPad，这个方案存在的原因就在这里。

[English](README.md) | 简体中文

> 代码由 AI 编写，未经逐行审阅。

**当前版本：`v0.3.1`** —— 功能已齐、核心路径能走通，已知问题见 [CHANGELOG.md](CHANGELOG.md)。

视频：[B 站](https://www.bilibili.com/video/BV1cD1aztEXS/)

## 截图

<div style="display: flex; justify-content: center; align-items: center; gap: 20px; margin: 20px 0;">
  <img src="docs/images/app-android.png" alt="DSiPad on Android" height="300" style="border-radius: 8px; box-shadow: 0 4px 8px rgba(0,0,0,0.1);">
  <img src="docs/images/app-ipad.png" alt="DsiPad on iPad" height="300" style="border-radius: 8px; box-shadow: 0 4px 8px rgba(0,0,0,0.1);">
</div>

## 结构

手柄 → 安卓手机（UDP）→ iPad 守护进程 → 插件伪装成 MFi 手柄，交给 RetroArch 与 PPSSPP。手机只翻译输入，不渲染、不投屏。

```
DS4 (蓝牙)     ─┐
                ├─▶ 安卓 DSiPad ──UDP 9000──▶ iPad dsipadd ─┬─▶ 9003 rdmfi ─▶ RetroArch
Xbox 360 (USB) ─┘                     (守护进程)            ├─▶ 9004 rdmfi ─▶ PPSSPP
                                                           └─▶ 9009 DsiPad 界面
```

报文格式：`protocol.json`（协议字与端口）、`test/golden/pad_frame.txt`（逐字节样本，两端各有一条
用例解析它）。

## 要求

- iPad：iOS 12.x，已越狱；RetroArch iOS 1.22.2（build 497）配 FBNeo 核心、PPSSPP 1.19.3
- 手机：Android 10+，不需要 root。实测机型 OPPO R17 Pro，ColorOS V7.1（Android 10）
- 手柄：DS4（蓝牙）、Xbox 无线控制器、Xbox 360（USB OTG），任意 evdev 手柄
- 网络：同一局域网，不需要外网

## 安装

完整步骤：[docs/INSTALL.zh-CN.md](docs/INSTALL.zh-CN.md) · [English](docs/INSTALL.md)。安装包：[Releases](https://github.com/Jamlee/DSiPad/releases)。

```sh
dpkg -i dsipad_0.3.1_iphoneos-arm.deb   # iPad，SSH 以 root 执行
adb install -r DSiPad.apk                 # 安卓
```

然后：打开 DSiPad 无障碍开关，扫描并选中 iPad，接上手柄。

ColorOS（实测的那套 ROM）第一次安装会拒绝 `adb install`，把 APK 拷进手机、用文件管理器打开即可。
装过一次之后，`adb` 升级是允许的。

## 开发

需要 JDK 17+、Android SDK，Python 侧靠 `uv` 建虚拟环境。路径写在 `AGENTS.local.md`，见
[docs/build.md](docs/build.md)。

```sh
python test/gate.py --level pre-commit    # 静态检查 + 单元用例，不需要设备
python test/gate.py --level pre-push      # 再加 APK 与 androidTest 构建、AVD、iPad 界面
python test/gate.py --level pre-release   # 再加真机套件、归档到 dist/
```

门禁开跑前先查这一档要的东西，缺一样就拒绝启动（`exit 2`），不记跳过：`pre-commit` 要 python
+ Gradle/JDK + SDK，`pre-push` 再加一台可 root 的 AVD 和 Mac 上的 Xcode，`pre-release` 再加真手机、
真 iPad。

## 手柄支持

| 手柄 | 连接 | Android | 状态 |
|---|---|---|---|
| DualShock 4（CUH-ZCT1/ZCT2） | 蓝牙、USB | 10+ | 真机在用 |
| Xbox 360 有线 | USB + OTG | 9+ | 真机在用 |
| Xbox 无线控制器（One S/X、Series X\|S） | 蓝牙、USB | 9+ | 模拟测试（假手柄），等真机反馈 |
| Switch Pro（HAC-013） | 蓝牙 | 10+ | 模拟测试（假手柄），等真机反馈 |
| Joy-Con 一代，单只 | 蓝牙 | 9+ | 模拟测试（假手柄），等真机反馈 |
| Joy-Con 一代，一对 | 蓝牙 | 9+ | 模拟测试（假手柄），等真机反馈 |
| Joy-Con 2、Switch 2 Pro | 蓝牙 LE，私有协议 | 9+ | 模拟测试（假手柄），等真机反馈 |
| Xbox 初代 One（2013） | 仅 USB + OTG | 9+ | 模拟测试（假手柄），等真机反馈 |
| Xbox Elite 无线控制器 2 代 | 蓝牙、USB | 9+ | 模拟测试（假手柄），等真机反馈 |
| DualSense（PS5） | 蓝牙、USB | 12+ | 模拟测试（假手柄），等真机反馈 |
| DualSense Edge | 蓝牙、USB | 14+ | 模拟测试（假手柄），等真机反馈 |

`Android` 一列是这只手柄被系统认成手柄所需的版本，不是本应用的门槛：应用本身 `minSdk 26`（Android 8.0 就能装），手机实测下限仍是上表的 Android 10。

`模拟测试（假手柄）` 指用 `android/simpad` 造一只假手柄（名字、厂商号、产品号、摇杆都和真的一样），让应用以为真手柄插上了，整条路径跑通：认成哪个型号、画哪张卡、按键落在哪一位。

假手柄覆盖不了二代 Joy-Con 和 Switch 2 Pro 的蓝牙握手：它们真机走私有协议，不在系统手柄列表里，模拟测试只能走系统手柄那条路，应用里的蓝牙解码只有单元测试。

手上都没有真手柄，第一次插上可能还要改一个常量（摇杆方向、二代上报的类型）。

Xbox 分两类。蓝牙的几代（One S/X、Series X|S、Elite 2）在 Android 上是同一套上报和同一张轴表，换外壳不改协议；Elite 2 的背键和扳机锁是额外的按钮，本项目不映射。初代 One 与 360 只有 USB，要靠 OTG 转接，部分机型认不出。Elite 1 没有蓝牙，只能 USB，与初代 One 同一条路。

## 常见问题

- **要越狱吗？** iPad 要，在目标应用进程内；手机不需要 root。
- **延迟？** 一段 Wi-Fi，7–8 ms。手机 Wi-Fi 休眠后头几个包会慢，那是网卡省电，不是链路。
- **别的 App 能用吗？** 插件对 RetroArch 与 PPSSPP 生效。
- **能双人吗？** 最多四路，实体与屏幕手柄可混用。

## 授权

MIT。与索尼、微软、苹果及 RetroArch 项目无隶属关系。[变更记录](CHANGELOG.md)。
