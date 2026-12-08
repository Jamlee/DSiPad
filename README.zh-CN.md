# DSiPad

用 PS4 / Xbox 手柄玩越狱 iPad 上的模拟器，不用买 MFi 手柄。iPad mini 2 跑 iOS 12 时，系统既不支持 Xbox 手柄，也不支持 DS（DualShock 4）；手柄只能配到手机上，输入转发进 iPad，这个方案存在的原因就在这里。

[English](README.md) | 简体中文

> 代码由 AI 编写，未经逐行审阅。

**当前版本：`v0.2.0-beta.1`** —— beta：功能已齐、核心路径能走通，已知问题见 [CHANGELOG.md](CHANGELOG.md)。

视频：[B 站](https://www.bilibili.com/video/BV1cD1aztEXS/)

## 截图

<div style="display: flex; justify-content: center; align-items: center; gap: 20px; margin: 20px 0;">
  <img src="docs/images/app-android.png" alt="DSiPad on Android" height="300" style="border-radius: 8px; box-shadow: 0 4px 8px rgba(0,0,0,0.1);">
  <img src="docs/images/app-ipad.png" alt="DsiPad on iPad" height="300" style="border-radius: 8px; box-shadow: 0 4px 8px rgba(0,0,0,0.1);">
</div>

## 结构

手柄 → 安卓手机（UDP）→ iPad 守护进程 → RetroArch 插件伪装成 MFi 手柄。手机只翻译输入，不渲染、不投屏。

```
DS4 (蓝牙)     ─┐
                ├─▶ 安卓 DSiPad ──UDP 9000──▶ iPad dsipadd ─┬─▶ 9003 rdmfi ─▶ RetroArch
Xbox 360 (USB) ─┘                     (守护进程)            └─▶ 9009 DsiPad 界面
```

报文格式：`protocol.json`（协议字与端口）、`test/golden/pad_frame.txt`（逐字节样本）、
`test/spec/proto.md`（必须成立的行为）。

## 要求

- iPad：iOS 12.x，已越狱；RetroArch iOS + FBNeo
- 手机：Android 10+，不需要 root。实测机型 OPPO R17 Pro，ColorOS V7.1（Android 10）
- 手柄：DS4（蓝牙）、Xbox 无线控制器、Xbox 360（USB OTG），任意 evdev 手柄
- 网络：同一局域网，不需要外网

## 安装

完整步骤：[docs/INSTALL.zh-CN.md](docs/INSTALL.zh-CN.md) · [English](docs/INSTALL.md)。安装包：[Releases](https://github.com/Jamlee/DSiPad/releases)。

```sh
dpkg -i dsipad_0.2.0-beta.1_iphoneos-arm.deb   # iPad，SSH 以 root 执行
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
- **延迟？** 一段 Wi-Fi，7–8 ms。手机 Wi-Fi 休眠后头几个包会慢，那是网卡省电，不是链路。
- **别的 App 能用吗？** 插件只对 RetroArch 生效。
- **能双人吗？** 最多四路，实体与屏幕手柄可混用。

## 授权

MIT。与索尼、微软、苹果及 RetroArch 项目无隶属关系。[变更记录](CHANGELOG.md)。
