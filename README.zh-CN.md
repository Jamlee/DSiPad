# DSiPad

用 PS4 / Xbox 手柄玩越狱 iPad 上的模拟器，不用买 MFi 手柄。

[English](README.md) | 简体中文

> 代码由 AI 编写，未经逐行审阅。

视频：[B 站](https://www.bilibili.com/video/BV1cD1aztEXS/)

## 截图

| 安卓 | iPad |
| --- | --- |
| ![安卓 DSiPad：已绑定 iPad，DS4 与 Xbox 360 在线](docs/images/app-android.png) | ![iPad DsiPad：两台在线手柄与空位](docs/images/app-ipad.png) |

## 结构

手柄 → 安卓手机（UDP）→ iPad 守护进程 → RetroArch 插件伪装成 MFi 手柄。手机只翻译输入，不渲染、不投屏。

```
DS4 (蓝牙)     ─┐
                ├─▶ 安卓 DSiPad ──UDP 9000──▶ iPad dsipadd ─┬─▶ 9003 rdmfi ─▶ RetroArch
Xbox 360 (USB) ─┘                     (守护进程)            └─▶ 9009 DsiPad 界面
```

报文格式：[docs/protocol.md](docs/protocol.md)。

## 要求

- iPad：iOS 12.x，已越狱；RetroArch iOS + FBNeo
- 手机：Android 8.0+，不需要 root
- 手柄：DS4（蓝牙）、Xbox 360（USB OTG），任意 evdev 手柄
- 网络：同一局域网，不需要外网

## 安装

完整步骤：[docs/INSTALL.zh-CN.md](docs/INSTALL.zh-CN.md) · [English](docs/INSTALL.md)

```sh
dpkg -i dsipad_0.2.0_iphoneos-arm.deb   # iPad，SSH 以 root 执行
adb install -r DSiPad.apk                 # 安卓
```

然后：打开 DSiPad 无障碍开关，扫描并选中 iPad，接上手柄。

## 开发

需要 JDK 17+、Android SDK、`pytest`。路径写在 `AGENTS.local.md`，见 [docs/build.md](docs/build.md)。

```sh
python test/gate.py --level pre-commit    # 静态检查 + 单元用例
python test/gate.py --level pre-push      # 再加 APK 构建
python test/gate.py --level pre-release   # 再加真机、归档、报告
```

设备不在场时步骤记 SKIP 并给出原因，不算通过。

## 常见问题

- **要越狱吗？** iPad 要，在 RetroArch 进程内；手机不需要 root。
- **延迟？** 一跳 Wi-Fi，30–60 Hz，干净的 5 GHz 下十几毫秒。
- **别的 App 能用吗？** 插件只对 RetroArch 生效。
- **能双人吗？** 最多四路，实体与屏幕手柄可混用。

## 授权

MIT。与索尼、微软、苹果及 RetroArch 项目无隶属关系。[变更记录](CHANGELOG.md)。
