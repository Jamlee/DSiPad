# Changelog

只记录可观察的行为变化。版本号对应 App 的 `versionName`，原生端与 iPad 端不单独编号，按需跟随。

## 2026-12-02

一天里把链路从头到尾捋了一遍：iPad 侧从「App 自己收包」改成「守护进程收包」，两端补齐了手柄识别、命名、卡片生死和延时显示。App 的 `versionName` 仍是 2.6（下面这些改动没跟着升号）。

**安卓端 ds4net**

- 支持 Xbox：补 `BTN_DPAD_*` 与 `ABS_GAS`/`BRAKE`（360 的扳机不走 Z/RZ），名字白名单放宽到 `Xbox`/`X-Box`/`XINPUT`/`Microsoft`；面键不用改映射，evdev 码与 DS4 天然对齐。
- 配置表里没有的手柄不再「等待分配端口」，而是就地占最小空端口立刻发包（旧行为是一个包都不发）。
- 端口级静音 `MUTE<i>`：手柄照抓、安卓本地照用，只是这一位不推给 iPad；卡片显示黄色「不推送」。
- `NAME <port> <K|V> <名字>`：真名低频透传（实体 2 s、虚拟 5 s），卡片上原来那行空 IP 换成名字。
- `MOVED <旧> <新> <K|V> <名字>`：换槽位当场通知，替代界面侧的 3 秒离线推断。
- `PING <n>` → `PONG <n>`：给 iPad 量逐端口往返延时用，回包只有一行。

**iPad 端**

- 新增 launchd 守护进程 `dsipadd` 独占 `9000`，一包两路：原始送 `9003`（rdmfi），加 `@<来源IP>#` 前缀镜像到 `9009`（DsiPad）。App 切后台被挂起不再影响转发。
- DsiPad 不再绑 `9000`、不再转发，只监听 `9009` 显示；`9001` 废弃（rdmfi 自己 `bind` 返回 `EPERM`）。
- 镜像只放行 `DS4P` / `NAME` / `MOVED`，杂包不再建卡（幽灵 `P3` 由此消失）。
- 延时显示：`dsipadd` 每 0.5 s 对活跃端口发探针，40 ms 超时、每端口 α=0.3 平滑，`RTT <port> <ms>` 推给 rdmfi，在 RetroArch 里画可拖动的悬浮条（P1 9.8ms / P2 11.2ms，<20 绿 / 20–40 黄 / >40 红）。
- 卡片列表改 `UIScrollView`，手柄多了能滚；卡片第一行 `△ ○ ✕ □` 下移 10pt，不再压住状态文字。
- 卡片生死：同槽断超 3 秒又收包视为重新上线，清空柱图/延时/计数；同槽换了名字视为换了手柄；`MOVED` 到达即刻删旧卡。

**App**

- 端口对话框加「关闭推送」，与「关闭手柄」区分开：前者只停止推给 iPad。
- 配置去重：同名手柄只认第一个 `DEVn`，下发时过滤、`onCreate` 时自愈历史数据（此前重复槽会让改 `DEV2` 端口毫无反应）。

**文档**

- `docs/protocol.md` 补齐四类包、`K|V` 来源标记、`NAME`/`MOVED` 结构、`MUTE`/`OFF` 键、端口分配规则、延时测量方式与端口一览。
- `ios/dsipadd/README.md` 更新放行报文表与探针说明。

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
