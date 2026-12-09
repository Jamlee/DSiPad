# 安装

iPad 一条命令，手机两条。

## 前提

- iPad：iOS 12.x，已越狱，SSH 能登 root
- 已装 RetroArch（实测 1.22.2，build 497）
- 手机：Android 10+，开 USB 调试
- 两台设备在同一个 Wi-Fi

iPad 这一侧的系统（iPad mini 2，iOS 12）既不支持 Xbox 手柄，也不支持 DS（DualShock 4）。手柄一律配到
手机上，不要拿去连 iPad。

## iPad

```sh
dpkg -i dsipad_0.2.0-beta.1_iphoneos-arm.deb
```

一次装好守护进程、插件和界面 App，并自动签名、启动。也可以用 Sileo 或 Filza 打开同一个文件。

```sh
launchctl list | grep dsipadd    # a pid means it is running
dpkg -r com.jamlee.dsipad        # uninstall
```

## 手机

```sh
adb install -r DSiPad.apk
# then enable Settings -> Accessibility -> Downloaded services -> DSiPad once per install
```

第一次安装被 ROM 拒掉时（ColorOS 会报 exit 99），把 APK 拷进手机、用文件管理器打开即可；装过一次
之后 `adb` 升级是允许的。

手柄是通过无障碍服务读的，所以不需要 root，也没有侧边守护进程。升级 App 会把这个开关清掉，
每次装完都要再打开一次。

## 配对

1. 打开 DSiPad，扫描局域网。
2. 选中你的 iPad，圆点变绿。
3. 接上手柄（DS4 蓝牙，Xbox 360 用 OTG 线），卡片出现。
4. 在 iPad 上打开 RetroArch，进游戏。

绑定之前不会发送任何数据，所以 iPad 上不会冒出幽灵手柄。断开点「重设」。

卡片上的 `P1` 选择归属位。`P空` 表示这位只在本机用，不推给 iPad。

## 出问题

| 现象 | 原因 | 处理 |
|---|---|---|
| 扫描不到 iPad | 守护进程没起，或不在同一网段 | `launchctl list \| grep dsipadd` |
| 卡片在线离线来回跳 | 手柄被别的 App 抢，或 Wi-Fi 抖动 | 关掉别的 App，检查 Wi-Fi |
| 卡片在，游戏没反应 | 插件没加载 | `retroarch.cfg` 里 `input_joypad_driver = "mfi"` |
| 摇杆推到底才动 | 老手柄，量程不是 ±32768 | 用 `PROBE` 看量程 |
| 屏幕黑掉 | 厂商省电 | App 只支持伪息屏 |

构建与环境问题见 [build.md](build.md)。
