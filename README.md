# DSiPad

把 PS4 / Xbox 等实体手柄，或者手机屏幕上的虚拟手柄，通过局域网送进越狱 iPad 上的 RetroArch，让模拟器认为是原生的 MFi 手柄。

一个仓库两半：**安卓端**（App + 原生转发器）抓手柄、管配置、发 UDP；**iPad 端**（注入模块）在 RetroArch 进程里伪造 `GCController`。中间只用局域网 UDP，手机不需要 root。

- [中文说明](README.zh-CN.md)
- [English README](README.en.md)
- 协议与端口：[docs/protocol.md](docs/protocol.md)
- 排障：[docs/troubleshooting.md](docs/troubleshooting.md)
- 变更记录：[CHANGELOG.md](CHANGELOG.md)

仓库里的 iOS 端由两部分组成，各自有单独的编译/安装说明：

- 界面 App：`ios/DsiPad/` —— 拉起 RetroArch、设备卡片、流量与延时
- 数据面守护进程：`ios/dsipadd/` —— launchd 常驻，收包后分发到 rdmfi 与界面

---

## 快速上手（TL;DR）

```powershell
# 1) 构建并安装 App
cd android; .\build.ps1
adb install -r out\DSiPad.apk

# 2) 推送并启动手机侧原生转发器（shell 身份，无需 root）
adb push <交叉编译产物 ds4net> /data/local/tmp/ds4net
adb shell chmod 755 /data/local/tmp/ds4net
adb shell "cd /data/local/tmp && (setsid nohup ./ds4net > ds4net.log 2>&1 </dev/null &)"
```

```sh
# 3) iPad 侧（设备上执行）
sh ios/install_v5.sh        # 编译 rdmfi.m → 备份旧版 → 安装
sbreload; sleep 16; uiopen -b com.libretro.dist.RetroArch
```

然后蓝牙连上手柄，App 里会自动冒出一张手柄卡片，直接去玩。

---

## 已验证环境

| 角色 | 具体设备 / 版本 |
|---|---|
| iPad | iPad mini 2（iPad4,4 / A7 / iOS 12.5.8 / Chimera 1.6.5 越狱） |
| 模拟器 | RetroArch 1.22.2（build 497），核心 FBNeo |
| 手机 | OPPO R17 Pro，Android 8.x，**未 root** |
| 手柄 | PS4 DualShock 4（蓝牙），`/dev/input/event*` 名字 `Wireless Controller` |

---

## 授权与致谢

MIT，见 [LICENSE](LICENSE)。思路来自 RetroArch 的 `mfi_joypad` 驱动行为与 GameController 框架的通知机制，代码与文档均由本项目自行实现。
