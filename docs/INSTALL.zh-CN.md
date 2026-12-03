# 安装手册（中文）

iPad 一条命令，手机两条，装完就能玩。

## 0. 前提

- iPad：iOS 12.x，**已越狱**，能 SSH 登 root
- iPad 上已装 RetroArch（**实测 App Store 版 1.22.2 / build 497**）
- 手机：Android 8.0+，开 USB 调试
- 两台设备在同一个 Wi-Fi

## 1. iPad：装 deb

把 `dsipad_2.6.0_iphoneos-arm.deb` 传到 iPad，执行：

```sh
dpkg -i dsipad_2.6.0_iphoneos-arm.deb
```

守护进程、RetroArch 插件、卡片界面一次装齐，自动签名、自动启动。也可以直接丢进 Sileo / Filza 点安装。

验证与卸载：

```sh
launchctl list | grep dsipadd        # 有 pid 就对了
dpkg -r com.jamlee.dsipad            # 卸载
```

## 2. 手机：装 App + 起一次转发器

```sh
adb install -r DSiPad.apk
adb push ds4net /data/local/tmp/ && adb shell chmod 755 /data/local/tmp/ds4net
adb shell "cd /data/local/tmp && (setsid nohup ./ds4net > ds4net.log 2>&1 </dev/null &)"
```

手机有 root 的话后两条可以不做：APK 里已经带了 `ds4net`，打开 App 会自己以 root 拉起。

免 root 省不掉这一条的原因：手柄靠 `/dev/input/event*` 读，这些节点是 `root:input 660`，普通应用不在 `input` 组里。

手机重启后要重新执行一次启动命令。

## 3. 配对

1. 手机打开 DSiPad → 点「扫描局域网里的 iPad」
2. 选中你的 iPad，右上角圆点变绿
3. 接上手柄（DS4 蓝牙 / Xbox 360 用 OTG 线），卡片出现
4. iPad 上打开 RetroArch，进游戏

**绑定之前手机不会往 iPad 发任何数据**，所以 iPad 上不会冒出幽灵手柄。断开点「重设」。

卡片左下角的 `P1` 改归属位；选 `P空` 表示这一位只在本机用，不推给 iPad。

## 4. 出问题先看这几条

| 现象 | 原因 | 处理 |
|---|---|---|
| iPad 扫不到 | 守护进程没起 / 不在同一网段 | `launchctl list \| grep dsipadd` |
| 卡片在线离线来回跳 | 手柄被别的进程抢 / Wi-Fi 抖 | 看 `/data/local/tmp/ds4net.log` |
| 卡片在，游戏没反应 | 插件没加载 | `retroarch.cfg` 里 `input_joypad_driver = "mfi"` |
| 摇杆推到底才动 | 老手柄量程不是 ±32768 | 用 `PROBE` 看 `EVIOCGABS` |
| 锁屏就断 | 厂商省电冻结 App | 把 DSiPad 加进电池白名单 |

更多见 [`troubleshooting.md`](troubleshooting.md)。
