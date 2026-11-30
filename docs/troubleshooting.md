# 排障手册

按「症状 → 先查什么 → 常见原因」组织。命令默认在 PowerShell 里跑，`adb` 指 SDK 的 platform-tools。

## 0. 三个必查点

```powershell
# 手机：原生端在不在、拿到哪些设备
adb -s 192.168.31.177:5555 shell "ps -A | grep ds4net; cat /data/local/tmp/ds4ipad.conf"

# iPad：注入模块有没有起来
plink -ssh -batch -hostkey <h> -pw alpine root@192.168.31.123 "tail -40 /var/mobile/Containers/Data/Application/0C807CB8-7FF6-46DF-ACAE-DDF2A812F812/Documents/rd_mfi.log"
```

| 现象 | 先查 | 原因 / 处理 |
|---|---|---|
| App 里圆点是灰的、卡片全空 | `ps -A \| grep ds4net` | 进程没起或被系统杀了。重跑：`cd /data/local/tmp && (setsid nohup ./ds4net > ds4net.log 2>&1 </dev/null &)` |
| 圆点黄、按「启动」没反应 | `ds4net.log` | 端口 9101 被占（旧进程没死干净）。先取 pid 再 `kill <pid>`，不要 `pkill -f ds4net`（会连自己的 adb shell 一起杀） |
| 卡片出现但 iPad 无反应 | iPad 日志有无 `[v5]` 行 | 注入没生效：`sbreload` 后等 12~16 s 再 `uiopen`；锁屏状态下 `uiopen` 会假成功 |
| 手柄能动桌面/界面 | 日志有 `已独占` 吗 | 没独占＝`RUN=0`。点「启动」；或 `CONF RUN=1` |
| 摇杆推满才动一点 | `EVIOCGABS` 量程 | 换过手柄，轴量程不是 ±32768 中心 128。ds4net 已在运行时读量程，换手柄后重启进程 |
| 上下左右反了 | `rdmfi.m` 收包处 | `gLY = -ly; gRY = -ry;` 的符号，改完重编重装 |
| 只有 1P 有反应 | `DEV` 行 | 该端口从没收到过包。给卡片指到 P2，并从 App 发一次 |
| 屏幕虚拟按键不见了 | `retroarch.cfg` | `input_overlay_enable="false"`，改 `true` 后 `sbreload` |
| App 读不到 `/tmp` 文件 | — | 沙箱隔离。状态读写走 9101，配置放 App 自己的目录 |

## 1. 恢复顺序（越狱 iPad）

1. 设备重启后先跑 Chimera 越狱，否则没有 SSH、注入也不加载。
2. `sbreload` 后等 12~16 s，再用 `uiopen -b com.libretro.dist.RetroArch`。
3. 检查 `/usr/lib/TweakInject/rdmfi.dylib` 与 `rdmfi.plist` 都在，plist 的 Filter 只匹配 RetroArch。
4. `Documents/rdmfi_mode` 应为 `fake`（`probe` 只打日志不造手柄，`off` 完全停用）。

## 2. 交叉编译坑

- 必须用 `aarch64-linux-android26-clang.cmd` 包装器，直接调裸 exe 在 PowerShell 下失败。
- 平台 jar 固定 `platforms\android-32\android.jar`；`d8.bat` 不可靠，用 `java -cp <bt>\lib\d8.jar com.android.tools.r8.D8`。
- 编译完的二进制要用 `chmod 755` 才能在 `/data/local/tmp` 执行。

## 3. 已证伪的路径（别再试）

- iOS 12 蓝牙设置里配对 DS4：系统不认。
- RetroArch iOS 版 netplay：不支持。
- App 沙箱内 `IOHIDEventSystemClientDispatchEvent`：无效。
- SpringBoard 里派发 hand/finger：收不到。
- `launchctl setenv DYLD_INSERT_LIBRARIES`：无效。
- App 内伪造 `UITouch`：必进 `TXs` 停等态。
- `NSProxy` 版假手柄：无 ivar 存储，必崩。
