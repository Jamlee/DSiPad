# Changelog

只记录可观察的行为变化。版本号对应 App 的 `versionName`，原生端与 iPad 端不单独编号，按需跟随。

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
