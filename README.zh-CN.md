# DSiPad · 中文说明

把 PS4 DualShock 连到安卓手机上，按键经局域网 UDP 送进越狱 iPad，由注入在 RetroArch 进程里的模块伪造一个 **虚拟 MFi 手柄**，让核心以为是原生手柄。走的是真实 GameController 输入通道，不是点坐标。

- [English README](README.en.md)
- 协议细节：[docs/protocol.md](docs/protocol.md)
- 排障手册：[docs/troubleshooting.md](docs/troubleshooting.md)

## 目录

1. [能力与边界](#能力与边界)
2. [架构](#架构)
3. [目录结构](#目录结构)
4. [安装](#安装)
5. [日常使用](#日常使用)
6. [配置文件与协议](#配置文件与协议)
7. [iPad 端要点](#ipad-端要点)
8. [常见问题](#常见问题)
9. [开发](#开发)

---

## 能力与边界

- 最多 **4 个手柄源 → 1P..4P**；每个源可以是实体手柄，也可以是手机屏幕上的虚拟手柄。
- 端口归属（Px）互斥，配置按手柄名缓存：拔了再插回原位，映射也跟着回来。
- 手柄被原生端 `EVIOCGRAB` 独占，所以**不会一边玩游戏一边误操作安卓界面**；拔掉或关闭这张卡才放开独占。
- 熄屏继续转发：前台服务持唤醒锁 + Wi-Fi 高性能锁。
- 不含：iOS 13+ 的蓝牙手柄直连（本项目是针对 iOS 12 的绕行方案）、RetroArch netplay、屏幕投流。

## 架构

```
实体手柄 ──蓝牙──▶ /dev/input/eventN
                        │
                        ▼
        ds4net（原生二进制，adb shell 身份，无 root）
        ├─ 每 2s 扫 /dev/input：热插拔，出现即 EVIOCGRAB 独占
        ├─ 读 evdev，60Hz 解析按键 / 摇杆 / 扳机 / 十字键
        ├─ 按映射表重排成 RetroPad 位
        └─ UDP ──▶ <iPad>:9000   「DS4P <port> <seq> <bits> ...」
                                                │
DSiPad App（com.jamlee.ds4ipad）                │
├─ 手柄源卡片（实体自动出现 / 虚拟手动添加）    │
├─ 端口归属 P1–P4 + 按键映射                    │
├─ 虚拟手柄页（全屏，多点触控）                  │
├─ BridgeService（前台服务，熄屏保活）          │
└─ 127.0.0.1:9101 控制 ds4net                   │
        （PING 查状态 / CONF 改配置 / LOG 取日志）│
                                                 ▼
                iPad：/usr/lib/TweakInject/rdmfi.dylib
                注入 RetroArch，按端口动态造 1~4 个假 GCController
                                                 │
                                                 ▼
                RetroArch 1.22.2 → mfi_joypad 驱动 → 核心（FBNeo）
```

为什么拆成两段：`/dev/input` 只有 shell / input 组能读，普通 App 摸不到；而界面、映射、虚拟手柄放在 App 里最舒服。两者用本机回环 UDP 通信，绕开沙箱与 root。

## 目录结构

```
ds4ipad/
├─ README.md / README.zh-CN.md / README.en.md
├─ CHANGELOG.md · LICENSE · .gitignore
├─ docs/
│  ├─ protocol.md          数据包与控制口的格式（权威定义）
│  └─ troubleshooting.md   排障手册
├─ android/
│  ├─ build.ps1            一键构建 APK（aapt + javac + d8 + zipalign + apksigner）
│  ├─ ds4ipad.jks          签名 keystore（口令 android / android，别名 ds4ipad）
│  ├─ app/
│  │  ├─ AndroidManifest.xml
│  │  └─ src/com/jamlee/ds4ipad/
│  │     ├─ Cfg.java              配置模型（SharedPreferences + 下发文本）
│  │     ├─ Ui.java               暗色卡片控件工厂
│  │     ├─ PullRefresh.java      自绘下拉刷新，不依赖 appcompat
│  │     ├─ MainActivity.java     手柄源卡片 / 端口归属 / 映射 / 日志
│  │     ├─ BridgeService.java    前台服务，熄屏保活
│  │     ├─ PadView.java          虚拟手柄绘制与多点触控
│  │     └─ VirtualPadActivity.java 全屏横屏虚拟手柄，60Hz 直发
│  ├─ native/
│  │  └─ ds4net.c                 热插拔版：扫描 / 独占 / 转发 / 控制口
│  └─ out/                        构建产物（已 gitignore）
└─ ios/
   ├─ rdmfi.m                     v5：4 路虚拟 MFi
   ├─ rdmfi.plist                 Filter：只注入 RetroArch
   └─ install_v5.sh               设备上编译 + 备份 + 安装
```

历史单路版（`ds4net_v1.c`、`rdmfi_v4_working.m`）已从工作区移除，需要时从首个提交 `git show "初始化仓库:…":android/native/legacy/ds4net_v1.c` 取回。

## 安装

### 1. 安卓 App

```powershell
cd android
powershell -ExecutionPolicy Bypass -File .\build.ps1
adb install -r out\DSiPad.apk
```

依赖：JDK 8、Android SDK build-tools 30.0.3、`platforms\android-32`。脚本里的 `$Java` / `$Sdk` 按自己机器改。

### 2. 手机侧原生转发器

```powershell
adb push ds4net /data/local/tmp/ds4net
adb shell chmod 755 /data/local/tmp/ds4net
adb shell "cd /data/local/tmp && (setsid nohup ./ds4net > ds4net.log 2>&1 </dev/null &)"
```

它没有自启能力（无 root）：手机重启、adb 断开、进程被杀后重跑一次即可，配置早已落盘。

### 3. iPad 侧注入

```sh
sh ios/install_v5.sh
sbreload; sleep 16; uiopen -b com.libretro.dist.RetroArch
```

`install_v5.sh` 会先把旧的备份成 `rdmfi.dylib.v4.bak`，再编译安装并 `ldid -S` 签名。

## 日常使用

### 手柄源列表

- **实体手柄**：连上自动出现，卡片标题就是设备名；拔掉后超过「失联 N 秒」（默认 10，设置里改）自动消失，配置留在绑定表里。
- **虚拟手柄**：底部「＋ 开启虚拟手柄」占一个空端口，点卡片上的「打开屏幕手柄」进全屏页。

### 端口归属

点卡片上的 `Px` 徽标打开 P1–P4 归属列表，写清当前谁占着。一个端口同一时刻只属于一张卡片：被抢走的那位会立刻让开（实体再自动找空位）。

### 什么时候才会往 iPad 推

没有「启动 / 停止」这个概念，插上就有。唯一决定推不推的，是**iPad 地址有没有绑定**：

| 界面状态 | 行为 |
|---|---|
| 显示「扫描局域网里的 iPad」或手填地址框 | 一个包都不发，连名字都不往外透 |
| 已绑定某台 iPad | 正常推送 |
| 点「重设」 | 立刻停推，状态点转黄 |

顶部圆点也跟着这个走：黄＝地址没绑（这台机没在用），绿＝已绑且原生端在跑，灰＝已绑但原生端不在。

### 忘记一支手柄

卡片上点 ✕，会向安卓发 `FORGET <id>`：这条记录、它的端口归属和映射一起删掉，下次再连就是一支新手柄。这个动作不可逆，和「暂时关闭」不是一回事。

### 映射

每张卡片的 `⚙ 映射` 打开 12 项表：RetroPad 目标位 ← 源位。默认 `0..11` 一一对应，想交换 ○ 与 △ 写 `0,2,1,3,...`。映射只发生在手机侧，iPad 不参与。

### 日志

右上 ⚙ →「查看运行日志」读原生端内存里的最近 40 行（每 500 包一行转发统计）。

## 配置文件与协议

- 手机侧配置文件：`/data/local/tmp/ds4ipad.conf`（`IP` / `PORT` / `TIMEOUT` / `RUN` / `BOUND` / `DEVnNAME` / `DEVnID` / `DEVnPORT` / `OFFn` / `MUTEn` / `MAPn`）
- 数据端口：`<iPad>:9000`，一行一帧 `DS4P ...`
- 控制端口：`127.0.0.1:9101`，`PING` / `CONF` / `LOG` / `SAVE` / `SCAN` / `PROBE` / `FORGET <id>`

格式与字段含义见 [docs/protocol.md](docs/protocol.md)。

## iPad 端要点

RetroArch 1.22.2 的 `input/drivers_joypad/mfi_joypad.m` 在 iOS < 13 只走 `extendedGamepad` 分支，于是假手柄必须：

- `extendedGamepad` 返回真实对象；`microGamepad` / `gamepad` 一律 `nil`（否则被当成 Siri Remote）
- 提供 `leftThumbstickButton` / `rightThumbstickButton`（`@available(iOS 12.1)` 会读 `.pressed`）
- Start 只能靠 `controllerPausedHandler` 发 100ms 脉冲，Select 走驱动的「L1 + Menu」组合分支
- 用真实 `NSObject` 子类，别用 `NSProxy`（没有 ivar 存储，读垃圾指针必崩）

需要的 `Documents/RetroArch/config/retroarch.cfg` 片段：

```
input_joypad_driver = "mfi"
input_overlay_enable = "false"          # 屏幕不要虚拟按键（想开就改 true）
input_player1_analog_dpad_mode = "1"    # 摇杆可当十字键
input_player2_analog_dpad_mode = "1"
```

改完 cfg 的节奏：`sbreload` → 等 12~15 s → `uiopen`。

注入日志：`Documents/rd_mfi.log`（v5 行以 `[v5]` 开头）；模式开关 `Documents/rdmfi_mode`：`off` / `probe` / `fake`。

## 常见问题

**Q：RetroArch 里原来的屏幕虚拟按键不见了？**
A：是 `retroarch.cfg` 里 `input_overlay_enable = "false"` 关掉了（早期为了让屏幕上不出现多余按键）。想恢复就把它改成 `"true"`，或在 RetroArch 菜单里打开 *On-Screen Overlay*，然后 `sbreload`。覆盖层用的贴图是 `~/Documents/RetroArch/overlays/gamepads/arcade/arcade.cfg`。

**Q：手柄连上后还能拖动安卓桌面？**
A：说明原生端没在独占。看日志有没有 `已独占 /dev/input/eventN`；如果这张卡在「已关闭」名单里，点「恢复」；如果是 iPad 地址没绑，先扫描绑定。

**Q：摇杆推到底才动一点点？**
A：轴量程不是 ±32768 的老手柄。`ds4net` 用 `EVIOCGABS` 读真实量程再归一化，换手柄时确认 `X/Y/RX/RY` 的实际范围。

**Q：2P/3P/4P 在 iPad 上没反应？**
A：`rdmfi` 按「首次收到该端口的数据包」才创建假手柄，把对应卡片指到一个端口并从 App 发一次即可。

其余问题见 [docs/troubleshooting.md](docs/troubleshooting.md)。

## 开发

```powershell
# APK
cd android; .\build.ps1

# 原生端交叉编译（必须用 .cmd 包装器）
$ndk="$env:LOCALAPPDATA\Android\Sdk\ndk\21.4.7075529\toolchains\llvm\prebuilt\windows-x86_64\bin\aarch64-linux-android26-clang.cmd"
& $ndk -O2 -o ds4net android\native\ds4net.c
```

```sh
# iPad 侧（设备上，Chimera 自带 clang / ldid / iPhoneOS.sdk）
cd ios && sh install_v5.sh
```

回滚：iPad 用设备上的 `rdmfi.dylib.v4.bak` 覆盖后 `sbreload`；安卓原生端与单路版源码用 `git log` 找到首个提交，`git show <commit>:android/native/legacy/ds4net_v1.c` 取回并重新交叉编译；App 直接装旧 APK。

## 许可

MIT，见 [LICENSE](LICENSE)。
