# DSiPad

**用十年前的越狱 iPad 配一支 PS4 / Xbox 组装手柄，玩街机 —— 不用买 MFi 手柄。**

[English](README.md) | 简体中文

[![平台](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android)](https://developer.android.com)
[![iOS](https://img.shields.io/badge/iOS-12.x%20已越狱-000000?logo=apple)](https://checkra.in)
[![License](https://img.shields.io/badge/license-MIT-blue)](LICENSE)

> ⚠️ **本软件全部由 AI 编写。** 没有人逐行审过，也没有测试团队，更没有售后。**你每次打游戏，本质上都在帮我做测试。** 真机确实跑通了（见「要求」一节），但请把它当成一个需要你帮忙折腾的玩具——坏了就提 issue。

> 介绍视频（B 站）：https://www.bilibili.com/video/BV1cD1aztEXS/

![总览](docs/images/overview.png)

## 要解决的问题

iOS 12 只认**官方 MFi** 蓝牙手柄，DS4 要 iOS 13 以上。于是停在这个系统上的 iPad mini 2 很尴尬：模拟器能跑、屏幕和喇叭都还很好，但就是接不上任何一支普通手柄。

DSiPad 绕开这件事：手柄插在**安卓手机**上，手机把按键压成很小的 UDP 包，**注入 RetroArch 的越狱插件**再把它们伪装成一支 MFi 手柄。模拟器完全不知道手柄在另一台机器上。

手机不渲染、不投屏，只做协议翻译。延迟只取决于局域网那一跳。

## 怎么跑起来的

![架构](docs/images/architecture.png)

```
DS4（蓝牙）  ─┐
              ├─▶ 安卓 ds4net ──UDP 9000──▶ iPad dsipadd ─┬─▶ 9003 rdmfi ─▶ RetroArch
Xbox 360（USB）┘    + DSiPad App            （守护进程）   └─▶ 9009 DsiPad 界面
```

| 组件 | 位置 | 做什么 |
|---|---|---|
| `ds4net` | 安卓（adb 起，不要 root） | 读 `/dev/input/event*`，认出手柄身份，排到 P1–P4，发帧 |
| `DSiPad` App | 安卓 | 扫描绑定 iPad、端口与映射、下拉刷新 |
| `dsipadd` | iPad（LaunchDaemon） | 独占 UDP 9000，一包两路：`9003` 给插件、`9009` 给界面 |
| `rdmfi` | iPad（注入 RetroArch） | 伪造 `GCController`，另带一条延时悬浮条 |
| `DsiPad.app` | iPad | 显示哪支手柄在线、在第几位、延时多少 |

完整报文格式与控制口见 [`docs/protocol.md`](docs/protocol.md)。

## 特点

- **最多 4 路手柄源 → P1..P4**，实体与屏幕虚拟手柄可以混用。
- **身份稳定**：DS4 用蓝牙 MAC（`EVIOCGUNIQ`），Xbox 360 退回设备名，同型号第二支补 `#2`。拔了再插、换个位置，仍是同一支，映射也跟着回来。
- **不会偷偷发包**：iPad 地址没绑定就一个包都不发。界面显示的状态和线上实际行为是同一件事。
- **没有「启动 / 停止」**：插上就能玩，下拉刷新是重新扫手柄。
- **端口级「P空」** 与 12 项按键重映射，都在手机侧完成。
- **屏幕保持干净**：不在画面上画任何虚拟按键圈，注入的手柄对模拟器界面不可见。
- 手机**不需要 root**，熄屏后照样转发。

## 需要什么

| | |
|---|---|
| iPad | iOS 12.x，**必须越狱**（实测 iPad mini 2 / iPad4,4 / 12.5.8 / Chimera 1.6.5） |
| 模拟器 | RetroArch iOS（实测 1.22.2 build 497）+ FBNeo 核心 |
| 手机 | Android 8.0+，**不需要 root**（实测 OPPO R17 Pro） |
| 手柄 | DualShock 4（蓝牙）、Xbox 360（USB + OTG 线）；任何在 Linux evdev 下能出节点的游戏手柄基本都行 |
| 网络 | 两台设备在同一个局域网，不需要外网 |

## 安装

分端逐步说明：**[docs/INSTALL.zh-CN.md](docs/INSTALL.zh-CN.md)**（中文）· **[docs/INSTALL.md](docs/INSTALL.md)**（English）

简版：

```sh
# iPad（SSH 上以 root 执行）—— deb 一步装
dpkg -i dsipad_2.6.0_iphoneos-arm.deb

# 安卓
adb install -r DSiPad.apk
# 有 root 的手机：APK 里已经带了 ds4net，打开 App 会自动以 root 拉起，下面两行跳过
adb push ds4net /data/local/tmp/ && adb shell chmod 755 /data/local/tmp/ds4net
adb shell "cd /data/local/tmp && (setsid nohup ./ds4net > ds4net.log 2>&1 </dev/null &)"
```

然后：手机打开 DSiPad → **扫描局域网里的 iPad** → 选中你的 iPad → 蓝牙或 OTG 接上手柄。卡片出现，RetroArch 里就能用了。

## 仓库结构

```
android/
  app/            DSiPad 安卓 App（Java，不用 Gradle，build.ps1 直接驱动 aapt/javac/d8）
  native/         ds4net.c —— 唯一原生源码，NDK 交叉编译
  build.ps1       产出 out/DSiPad.apk
ios/
  DsiPad/         设备上的界面 App（Objective-C，build.sh 在设备上编译）
  dsipadd/        收包分发的守护进程（C，附 LaunchDaemon plist）
  rdmfi.m         插件：假 GCController + 延时条
  install_v5.sh   编译并安装插件
  install_ipad.sh 一次装齐守护进程、插件、界面 App
packaging/
  DEBIAN/         deb 的 control 与 postinst/prerm
  build_deb.py    把 iPad 二进制打成 dsipad_<ver>_iphoneos-arm.deb
tools/
  make_icons.py   从 assets/icon-source.png 重新生成全部图标
docs/
  protocol.md     权威的报文与控制口定义
  INSTALL*.md     安装手册
  troubleshooting.md
CHANGELOG.md
AGENT.md          构建命令、提交与发版规矩、旧版对照
```

## 常见问题

**一定要越狱吗？** iPad 要。插件必须跑在 RetroArch 进程里。手机不需要 root。

**为什么不能直接蓝牙连 iPad？** iOS 12 没有 DS4 驱动，只认 MFi 认证手柄，而那种手柄比这台 iPad 还贵。

**延迟能感觉到吗？** 只有一跳 Wi-Fi 加 30–60 Hz 的包流。干净的 5 GHz 下是个位数到十几毫秒；真正拖后腿的是 2.4 GHz 拥塞，不是手机性能。

**能用在 RetroArch 以外的 App 吗？** 插件只对 RetroArch 生效。别的 App 需要自己的注入目标和一个手柄 API 的垫片。

**能双人吗？** 能，最多四路；第二个人可以直接用手机上的屏幕手柄。

更多见 [`docs/troubleshooting.md`](docs/troubleshooting.md)。

## 变更与发版

见 [`CHANGELOG.md`](CHANGELOG.md)。安装包与发版说明在 **Releases**。

## 授权

MIT，见 [LICENSE](LICENSE)。

与索尼、微软、苹果及 RetroArch 项目无隶属关系；文中产品名仅用于说明兼容性。
