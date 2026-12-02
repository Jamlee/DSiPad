# Changelog

只记录可观察的行为变化。版本号对应 App 的 `versionName`，原生端与 iPad 端不单独编号，按需跟随。

## v2.7（iPad 数据面拆分）

App 的 `versionName` 仍是 2.6，这一版改的是 iPad 侧进程结构，先记在这里。

- 新增 launchd 守护进程 `dsipadd`：独占 `9000` 收包，一包两路——原始送 `127.0.0.1:9003`（rdmfi），加 `@<来源IP>#` 前缀镜像到 `127.0.0.1:9009`（DsiPad）。原因：App 切后台会被挂起，收包线程一停转发全断。
- DsiPad 不再绑 `9000`、不再转发，只监听 `9009` 做显示；前台后台、被不被挂起都与手柄无关。
- `9001` 废弃：rdmfi 在自己进程里 `bind` 返回 `EPERM`，屏幕手柄改走同一条 `9000`。
- 镜像只放行 `DS4P` / `NAME` / `MOVED`，`PING`/`STATUS` 等杂包不再建卡（曾出现幽灵 `P3`）。

## v2.8（监听侧补全）

- `NAME <port> <K|V> <名字>`：手柄真名低频透传（实体 2 s、虚拟 5 s），卡片那行空 IP 换成真名。
- `MOVED <旧> <新> <K|V> <名字>`：换端口主动通知，界面当场删旧卡，不再等 3 秒离线判定。
- 逐端口延时：`PING <n>` → `PONG <n>`（数据口 9000），`dsipadd` 每 0.5 s 一轮、40 ms 超时、α=0.3 平滑，`RTT <port> <ms>` 推给 `rdmfi`，在 RetroArch 里画悬浮条。
- 端口级静音 `MUTE<i>`：手柄照抓、安卓本地照用，只是不推该位。
- 未在配置表里的手柄就地占最小空端口，不再「等待分配端口」一个包都不发。
- 配置去重：同名手柄只认第一个 `DEVn`，App 下发时过滤、启动时自愈；此前重复槽会让改 `DEV2` 端口毫无反应。

## v2.6

- 顶部按钮改为「启动 / 停止」开关：停止即 `EVIOCGRAB 0` 把手柄交还系统，同时停止发包；再点恢复。
- 虚拟手柄重排：左侧大十字、右侧 ○△□✕、L1 / R1 贴两上角、SELECT/START 居中靠下、退出按钮移到顶栏正中。
- 修掉面键失效：十字键命中编码改为 100–103，与面键 0–3 分离。
- 去掉压在 L1 下的小字标签；补 `LAYOUT_FULLSCREEN / LAYOUT_HIDE_NAVIGATION`，顶部灰条消失。

## v2.5

- 原生端改为热插拔：每 2 s 扫 `/dev/input`，出现即独占，消失即释放。
- 配置模型由 `SRC=d,d,d,d` 换成「名字 → 端口」绑定表（`DEVnNAME` / `DEVnPORT`），实现同名缓存回位。
- 新增 `LOG` 控制命令与内存环形日志；`STATUS` 增加 `DEV` 明细行。
- 修 `build_log` 起止下标算错导致日志全空。
- 修 `exec` 自重启继承 9101 fd 造成「绑定失败」自尽。
- 首页不再显示「原生端未运行」，状态改为标题旁圆点；日志移入设置。

## v2.0–2.4

- 虚拟手柄页替代旧的点坐标方案：全几何绘制、多点触控、60 Hz 直发、全屏横屏。
- 手柄源改为卡片列表，每卡可自选 Px，端口互斥。
- 下拉刷新（自绘，不引入 appcompat）。
- 前台服务保活：`PARTIAL_WAKE_LOCK` + `WifiLock(HIGH_PERF)`，锁屏 30 s 内 seq 持续增长。

## v1.x 与之前

- 单手柄链路打通：DS4 → evdev → UDP → 假 MFi → RetroArch → FBNeo，四键、十字、Start/Select 全部有反应。
- 摇杆死区问题用 `EVIOCGABS` 读真实量程解决；上下反向在收包侧取负修正。
- 早期实验（已废弃）：iOS 12 蓝牙直连、App 内 `IOHIDEventSystemClientDispatchEvent`、SpringBoard 触摸派发、伪造 `UITouch`、`NSProxy` 假手柄。
