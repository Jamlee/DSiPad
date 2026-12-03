# 安装手册（中文）

面向第一次装的人。全程不需要外网，两台设备连同一个路由器即可。

- 预计时间：30–45 分钟（大部分花在越狱和装 RetroArch 上）
- 需要动手的地方：iPad（越狱 + 三条命令）、安卓手机（装 App + 起一个后台程序）
- 不需要：手机 root、开发者账号、Xcode

---

## 0. 先确认能不能装

| 检查项 | 要求 | 怎么确认 |
|---|---|---|
| iPad 系统 | iOS 12.x | 设置 → 通用 → 关于本机 |
| iPad 越狱 | 已越狱，能 SSH 登 root | `ssh root@<iPad IP>` 能进 |
| 模拟器 | 已装 RetroArch | 桌面上有图标，能启动 |
| 手机 | Android 8.0+，开好 USB 调试 | `adb devices` 能看到设备 |
| 网络 | 两台在同一网段 | 互相 ping 得通 |

> 越狱不是本项目提供的东西。本项目只在**已经越狱**的机器上工作。

---

## 1. iPad 侧

### 1.1 准备工具

越狱环境一般自带 `clang`、`ldid`、`uicache`。缺的话先在 Cydia/Sileo 里补：

- `ldid`（签名，必须有）
- `uicache`（刷新桌面图标，通常随越狱自带）

确认：

```sh
which clang ldid uicache sbreload
```

### 1.2 安装 RetroArch

**已验证版本：App Store 版 RetroArch 1.22.2（build 497）。** 其他版本理论上也能用，但插件注入位置和 MFi 驱动名可能不同，遇到问题先对齐这个版本。

最省事的做法是直接在 App Store 装。如果设备系统太老装不了，再从官方 buildbot 取 `apple/ios-arm64` 的 IPA，解包后放进 `/Applications/RetroArch.app`，用 `ldid -S` 签名并 `uicache --path /Applications/RetroArch.app` 注册。

两个容易踩的点：

- 从 SSH 会话里 `uiopen` 拉不起 GUI，**要在桌面上手点图标**启动一次。
- 首次启动后进 Settings → Video / Audio 确认能出声、能全屏，再继续。

### 1.3 方式 A：装 deb（推荐，一行搞定）

越狱环境自带 `dpkg`，把 release 里的 `dsipad_2.6.0_iphoneos-arm.deb` 传到 iPad，然后：

```sh
dpkg -i dsipad_2.6.0_iphoneos-arm.deb
```

它会一次性铺好守护进程、插件、界面三件套，并在安装后自动签名、拉起 `dsipadd`、刷新桌面图标。装完直接跳到 1.5 验证。

卸载：

```sh
dpkg -r com.jamlee.dsipad
```

也可以直接把这个 deb 丢进 Sileo/Filza 点安装，效果一样。

### 1.4 方式 B：用脚本装

适合想自己改二进制、或者 deb 装不上想看每一步干了什么的情况。

把 release 包（`dsipad-ipad-*.tar.gz`）传到 iPad 上解压，进去执行：

```sh
mkdir -p /var/root/dsipad && cd /var/root/dsipad
tar xzf dsipad-ipad-v2.6.0.tar.gz
cd dsipad-ipad-v2.6.0
sh install_ipad.sh
```

脚本依次装：

| 组件 | 落地路径 | 作用 |
|---|---|---|
| `dsipadd` + `com.jamlee.dsipadd.plist` | `/chimera/demo/dsipadd`，`/Library/LaunchDaemons/` | 常驻守护进程，独占 UDP 9000 |
| `rdmfi.dylib` + `rdmfi.plist` | `/usr/lib/TweakInject/` | 注入 RetroArch，伪造 MFi 手柄 |
| `DsiPad` + `Info.plist` | `/Applications/DsiPad.app/` | 卡片界面 |

**手动安装**（脚本失败时照着做）：

```sh
# 守护进程
cp dsipadd /chimera/demo/dsipadd && chmod 755 /chimera/demo/dsipadd
ldid -S -S/chimera/demo/ent3.plist /chimera/demo/dsipadd   # 必须在最终路径上签
cp com.jamlee.dsipadd.plist /Library/LaunchDaemons/
launchctl unload /Library/LaunchDaemons/com.jamlee.dsipadd.plist 2>/dev/null
launchctl load -w /Library/LaunchDaemons/com.jamlee.dsipadd.plist
launchctl list | grep dsipadd        # 期望 <pid> 0 com.jamlee.dsipadd

# 插件
cp rdmfi.dylib rdmfi.plist /usr/lib/TweakInject/
ldid -S /usr/lib/TweakInject/rdmfi.dylib

# 界面
mkdir -p /Applications/DsiPad.app
cp DsiPad Info.plist /Applications/DsiPad.app/
ldid -S /Applications/DsiPad.app/DsiPad
uicache --path /Applications/DsiPad.app
```

### 1.5 验证 iPad 侧

```sh
launchctl list | grep dsipadd              # 有 pid 才对
tail -5 /chimera/demo/dsipadd.log          # 应看到「开始监听 UDP 9000」
```

`dsipadd` 起来后会应答扫描。可以先用任意一台机器发一句验证：

```sh
printf 'WHOAMI' | nc -u -w1 <iPad IP> 9000    # 应回 HERE iPad mini 2 · iOS 12.5.8
```

（iPad 上没有 `nc`，随便用手机或电脑测。）

---

## 2. 安卓侧

### 2.1 安装 App

```sh
adb install -r DSiPad.apk
```

打开后在首页能看到「iPad 地址 · 扫描局域网里的 iPad」。

### 2.2 放入原生转发器

> **为什么不能只装一个 APK？**
> APK 里其实已经带了 `ds4net`，但读手柄靠的是 `/dev/input/event*`，这些节点权限是 `root:input 660`。
> 普通应用的 uid 不在 `input` 组里（实测：App uid 10283，组里只有 inet 之类；`shell` 的组里有 1004 input），
> 所以**免 root 的手机上，转发器必须由一次 `adb shell` 启动**——这也是 Android 上所有"读原始输入"的工具的共同限制。
> **手机有 root 的话不用管这些**：App 打开时会自己解出 `ds4net` 并以 root 拉起，真的只装一个 APK 就行。

release 包里已经带好 `ds4net`（arm64，Android 8+ 可直接跑）：

```sh
adb push ds4net /data/local/tmp/
adb shell chmod 755 /data/local/tmp/ds4net
adb shell "cd /data/local/tmp && (setsid nohup ./ds4net > ds4net.out 2>&1 </dev/null &)"
adb shell pidof ds4net        # 有 pid 即在跑
adb shell tail -5 /data/local/tmp/ds4net.out
```

日志里应出现 `控制口 0.0.0.0:9101`、`扫描中`、以及每支手柄的 `已独占 /dev/input/eventN`。

**自己编译**（想改代码时）：

```powershell
$ndk = "$env:LOCALAPPDATA\Android\Sdk\ndk\21.4.7075529\toolchains\llvm\prebuilt\windows-x86_64\bin\aarch64-linux-android26-clang.cmd"
& $ndk -O2 -o ds4net android\native\ds4net.c
```

### 2.3 开机自启（可选）

本项目不装系统服务，重启手机后需要重新执行 2.2 的命令。想省事可以写进 Tasker / MacroDroid 的开机动作里，命令同上。

---

## 3. 配对与使用

### 3.1 接手柄

**DualShock 4（蓝牙）**：长按 `PS` + `Share` 进配对模式，在手机蓝牙列表里连上。系统会把它认成 `Wireless Controller`。

**Xbox 360（USB）**：一根 OTG 转 USB 线（或带 USB 口的扩展坞）接到手机上，系统直接认出 `Microsoft X-Box 360 pad`。

接上后手机上会出现一张卡片，标题是设备名，左下角是端口标签。

### 3.2 绑定 iPad

1. 手机点「扫描局域网里的 iPad」，等 1–2 秒
2. 列表里点你的那台（显示 `iPad mini 2 · iOS 12.5.8` 这种身份串）
3. 顶部圆点从黄变绿，表示已绑定、开始推送

**没绑定之前，手机一个包都不会往 iPad 发**——所以 iPad 上不会出现幽灵手柄。想断开就点「重设」。

手动填写地址也支持，IP 填 iPad 的局域网地址，端口保持 9000。

### 3.3 端口、映射、P空

点卡片左下角的 `P1` 标签打开归属列表：

| 选择 | 含义 |
|---|---|
| `P1　空闲` | 这支手柄指到第 1 位 |
| `P空　<手柄名>` | 这一位不推给 iPad，但手柄仍被手机独占（本机照用） |

`⚙ 映射` 打开 12 项表，格式是「目标位 ← 源位」，默认 `0..11` 一一对应。映射在手机侧生效，改完立刻下发，不用重启任何东西。

### 3.4 双人

底部「＋ 虚拟手柄」占一个空端口，点卡片上的「打开屏幕手柄」进全屏虚拟手柄页。这样一个人用实体手柄、另一个人用手机屏幕，各占一位。

---

## 4. 装完的验证清单

按顺序确认，哪一步不对就停在那里查：

1. `launchctl list | grep dsipadd` 有 pid
2. `dsipadd.log` 有「开始监听 UDP 9000」
3. `adb shell pidof ds4net` 有 pid
4. 手机上出现手柄卡片，右侧显示「在线」
5. 点扫描能列出 iPad，选中后圆点变绿
6. iPad 上 DsiPad 出现同一张卡（名字、P1、延时）
7. RetroArch 里进游戏，按 `Start` 能暂停

---

## 5. 卸载

```sh
# iPad
launchctl unload /Library/LaunchDaemons/com.jamlee.dsipadd.plist
rm -f /Library/LaunchDaemons/com.jamlee.dsipadd.plist
rm -f /chimera/demo/dsipadd /chimera/demo/dsipadd.log
rm -f /usr/lib/TweakInject/rdmfi.dylib /usr/lib/TweakInject/rdmfi.plist
rm -rf /Applications/DsiPad.app
uicache
sbreload

# 安卓
adb shell pkill -f /data/local/tmp/ds4net
adb shell rm -f /data/local/tmp/ds4net /data/local/tmp/ds4ipad.conf
adb uninstall com.jamlee.ds4ipad
```

---

## 6. 卡住了先看这几条

| 现象 | 大概率原因 | 处理 |
|---|---|---|
| iPad 扫不到 | `dsipadd` 没起，或不在同一网段 | `launchctl list`、`tail dsipadd.log` |
| 卡片一会儿在线一会儿离线 | 手柄被别的进程抢走，或 Wi-Fi 抖动 | 看 `ds4net.out` 有没有反复 `已独占` / `已释放` |
| iPad 上有卡但游戏里没反应 | 插件没加载，或 RetroArch 用的不是 mfi 驱动 | 看 `Documents/rd_mfi.log`，`retroarch.cfg` 里 `input_joypad_driver = "mfi"` |
| 摇杆推到底才动一点 | 老手柄量程不是 ±32768 | 用 `PROBE` 看 `EVIOCGABS` 量程 |
| 改端口后又跳回去 | 手机侧还留着旧端口 | 在端口对话框里重新指一次；不要手改配置文件 |
| 手机锁屏后断了 | 厂商省电策略冻结了 App | 把 DSiPad 加进电池优化白名单 |

更多见 [`troubleshooting.md`](troubleshooting.md)。
