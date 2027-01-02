# DSiPad

用 PS4 或 Xbox 手柄，玩越狱 iPad 上的 RetroArch 与 PPSSPP。

iPad mini 2 跑 iOS 12，这两只手柄系统都不认。所以让手机读手柄，把每一次变化经局域网送到
iPad；iPad 上的守护进程把包交给插件，插件再以普通 MFi 手柄的身份报给游戏。

[English](README.md) | 简体中文

> 代码由 AI 编写，未经逐行审阅。

**当前版本：`v0.4.2`。** 已知问题见 [CHANGELOG.md](CHANGELOG.md)。

视频：[B 站](https://www.bilibili.com/video/BV1cD1aztEXS/)

## 1 截图

<div style="display: flex; justify-content: center; align-items: center; gap: 20px; margin: 20px 0;">
  <img src="docs/images/app-android.png" alt="DSiPad on Android" height="300" style="border-radius: 8px; box-shadow: 0 4px 8px rgba(0,0,0,0.1);">
  <img src="docs/images/app-ipad.png" alt="DsiPad on iPad" height="300" style="border-radius: 8px; box-shadow: 0 4px 8px rgba(0,0,0,0.1);">
</div>

## 2 结构

手柄 → 手机（UDP）→ iPad 守护进程 → 插件 → RetroArch 或 PPSSPP。

手机只翻译输入，不渲染，也不投屏。

```
DS4 (Bluetooth) --+
                  +--> Android: DSiPad --UDP 9000--> iPad: dsipadd (daemon) --+
Xbox 360 (USB)  --+
                                                                              |
                                                                              +--> 9003 rdmfi --> RetroArch
                                                                              +--> 9004 rdmfi --> PPSSPP
                                                                              +--> 9009 DsiPad UI
```

端口与协议字只有一份来源：`protocol.json`。一个报文的字节冻结在 `test/golden/pad_frame.txt`，
两端各有一条用例读它。

## 3 要求

- iPad：iOS 12.x，已越狱。RetroArch iOS 1.22.2（build 497）配 FBNeo 核心，PPSSPP 1.19.3。
- 手机：Android 8.0 及以上（minSdk 26），不需要 root。实测 OPPO R17 Pro，ColorOS V7.1（Android 10）。
- 手柄：DS4（蓝牙）、Xbox 手柄、Xbox 360（USB OTG），任意 evdev 手柄。
- 网络：同一个局域网，不需要外网。

## 4 安装

完整步骤：[docs/INSTALL.zh-CN.md](docs/INSTALL.zh-CN.md) · [English](docs/INSTALL.md)。安装包：[Releases](https://github.com/Jamlee/DSiPad/releases)。

```sh
dpkg -i dsipad_0.4.2_iphoneos-arm.deb   # iPad，SSH 以 root 执行
adb install -r DSiPad.apk               # 手机
```

然后打开 DSiPad 无障碍开关，扫描并选中 iPad，接上手柄。

## 5 开发

需要 JDK 17+、Android SDK，Python 侧用 `uv` 建虚拟环境。机器上的路径与设备地址写在 `.env`，从
`.env.example` 复制一份填上，见 [docs/build.md](docs/build.md)。

```sh
python test/gate.py --level pre-commit    # 静态检查 + 单元用例，不需要设备
python test/gate.py --level pre-push      # 再加 APK 与 androidTest 构建、AVD、iPad 界面
python test/gate.py --level pre-release   # 再加产物校验，归档到 dist/
```

门禁开跑前先查这一档要什么。缺一样就拒绝启动，退出码 2。不记跳过。

## 6 手柄支持

| 手柄 | 连接 | Android | 状态 |
|---|---|---|---|
| DualShock 4（CUH-ZCT1/ZCT2） | 蓝牙、USB | 10+ | 真机在用 |
| Xbox 360 有线 | USB + OTG | 9+ | 真机在用 |
| Xbox 无线控制器（One S/X、Series X\|S） | 蓝牙、USB | 9+ | 假手柄模拟 |
| Switch Pro（HAC-013） | 蓝牙 | 10+ | 假手柄模拟 |
| Joy-Con 一代，单只 | 蓝牙 | 9+ | 假手柄模拟 |
| Joy-Con 一代，一对 | 蓝牙 | 9+ | 假手柄模拟 |
| Joy-Con 2、Switch 2 Pro、NSO GameCube 手柄 | 蓝牙 LE，私有协议 | 9+ | 应用内 BLE 直连，未真机验证 |
| Xbox 初代 One（2013） | 仅 USB + OTG | 9+ | 假手柄模拟 |
| Xbox Elite 无线控制器 2 代 | 蓝牙、USB | 9+ | 假手柄模拟 |
| DualSense（PS5） | 蓝牙、USB | 12+ | 假手柄模拟 |
| DualSense Edge | 蓝牙、USB | 14+ | 假手柄模拟 |

`Android` 列是系统开始认这只手柄的版本，不是本应用的门槛：应用是 `minSdk 26`，Android 8.0 就能装。

`假手柄模拟` 指用 `android/simpad` 造一只同型号、同轴的假手柄，把整条路径跑通。细节见
[docs/CONTROLLERS.md](docs/CONTROLLERS.md)。

BLE 手柄走私有协议，假手柄造不出来。应用自己解码，还没在真机上验证，所以第一只真手柄可能要改一个
常量。只能走 USB 的那几代 Xbox 手柄要 OTG 转接，部分机型认不出。

## 7 常见问题

- **要越狱吗？** iPad 要，在目标应用进程内。手机不需要 root。
- **延迟？** 一段 Wi-Fi，7–8 ms。手机 Wi-Fi 休眠后头几个包会慢，那是网卡省电，不是链路。
- **别的 App 能用吗？** 插件对 RetroArch 与 PPSSPP 生效。
- **能双人吗？** 最多四路，实体手柄与屏幕手柄可以混用。

## 8 授权

MIT。与索尼、微软、苹果及 RetroArch 项目无隶属关系。[变更记录](CHANGELOG.md)。
