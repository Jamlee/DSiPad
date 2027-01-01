# 安装

iPad 一条命令，手机一条。然后配对。

## 1 前提

- iPad：iOS 12.x，已越狱，SSH 能登 root。
- 已装 RetroArch 或 PPSSPP（RetroArch 1.22.2 build 497；PPSSPP 1.19.3）。
- 手机：Android 8.0 及以上（minSdk 26），开 USB 调试。
- 两台设备在同一个 Wi-Fi。

iPad mini 2 跑 iOS 12，这只系统既不认 Xbox 手柄，也不认 DS4。手柄一律配到手机上，不要拿去连 iPad。

## 2 iPad

```sh
dpkg -i dsipad_0.4.2_iphoneos-arm.deb
```

一次装好守护进程、插件和界面 App，并自动签名、启动。也可以用 Sileo 或 Filza 打开同一个文件。

```sh
launchctl list | grep dsipadd    # a pid means it is running
dpkg -r com.jamlee.dsipad        # uninstall
```

## 3 手机

```sh
adb install -r DSiPad.apk
# then enable Settings -> Accessibility -> Downloaded services -> DSiPad once per install
```

带安装管家的 ROM 会拒绝第一次 `adb install`，报 `Failure [-99]`（ColorOS 如此）。把 APK 拷进手机，
用文件管理器打开一次即可；之后 `adb` 升级是允许的。

手柄通过无障碍服务读取，所以不需要 root，也没有第二个守护进程。升级 App 会清掉这个开关，每次装完
都要再打开一次。

## 4 配对

1. 打开 DSiPad，扫描局域网。
2. 选中你的 iPad，圆点变绿。
3. 接上手柄（DS4 用蓝牙，Xbox 360 用 OTG 线），卡片出现。
4. 在 iPad 上打开 RetroArch 或 PPSSPP，进游戏。

绑定之前不发送任何数据，所以 iPad 上不会冒出幽灵手柄。断开点「重设」。

卡片上的 `P1` 选归属位。`P空` 表示这位只在本机用，不推给 iPad。

构建与环境问题见 [build.md](build.md)。
