# AGENT.md

给在本仓库干活的 AI / 维护者的约定。协议格式只写在 `docs/protocol.md`，**旧版本、废弃路径、踩过的坑放这里**，不要写回协议文档。

## 规矩

- **发版必须等作者确认**：不要自己打 tag、建 GitHub Release、传资产。改动先 commit + push 到 main，发版等一句话。
- `docs/protocol.md` 只描述当前行为，不写"早期版本如何"。
- 安卓界面没有「启动 / 停止」，静音一律叫 **P空**，不出现「不推送」字样。
- 画面停在扫描 / 手填，就表示 iPad 地址还没绑，此时一个包都不许发。
- 改协议：先改 `protocol.md`，再改两端；两端 id 语义必须一致。

## 构建

| 产物 | 命令 | 备注 |
|---|---|---|
| `android/out/DSiPad.apk` | `powershell -File android/build.ps1` | 会把 `out/ds4net` 打进 `assets/ds4net` |
| `ds4net` | `aarch64-linux-android26-clang -O2 -o ds4net native/ds4net.c` | NDK 21.4.7075529 |
| `DsiPad`（iPad） | 设备上跑 `ios/DsiPad/build.sh` | 需要越狱机的 clang + iPhoneOS.sdk |
| `.deb` | `python packaging/build_deb.py 2.7.0` | 需先把三个 iPad 二进制放进 `dist/ipad/` |
| 图标 | `python tools/make_icons.py` | 源图 `assets/icon-source.png` |

## 旧版对照

| 变化 | 之前 | 现在 |
|---|---|---|
| 收包进程 | DsiPad App 自己收 9000，切后台即停 | `dsipadd` 守护进程常驻，App 只管显示 |
| 转发目标 | App 转发一次给 rdmfi | 一包两路：9003 原始、9009 加 `@ip#` 前缀 |
| 收到哪些包 | 全部镜像，杂包也建卡 | 只认 `DS4P` / `NAME` / `ID` / `MOVED` |
| 手柄名字 | 界面只能显示空 IP | `NAME` 低频补发真名（虚拟手柄标 `V`） |
| 换槽位 | 3 秒离线 + 名字比对推断 | `MOVED` 事件直达，当场删旧卡 |
| 延时 | 无 | 每端口 `PING n`/`PONG n`，0.5 s 一轮、指数平滑，`RTT` 推给 rdmfi |
| 配置重复归属 | 改 DEV2 端口没反应 | 下发去重 + 启动自愈，同名只认第一个槽 |
| 未配置的手柄 | 等一个永远不来的端口号 | 就地占最小空端口，立刻发包 |
| 设备身份 | 按名字记，改名即新设备 | `ID` 给 MAC / 名字型 id，两端按 id 记 |
| 卡片主键 | `pad<port><K\|V>` | `K:<id>` / `V:virtV` |
| 推送闸门 | 扫过就推（扫描动作=放行） | 只看 `BOUND`：地址没绑一个包不发 |
| 唯一手柄端口 | 一律钉回 P1 | 只在未分配时给默认 P1 |
| 端口下发 | 每次 CONF 都带端口 | 只有用户亲手挪位才带 |
| 「关闭推送」 | 是，且文案这么写 | 改叫「P空」，端口标签直接显示 P空 |
| 界面开关 | 有「启动 / 停止」 | 没有，插上就有，只保留下拉刷新 |
| 忘记 | 只从界面移除 | `FORGET <id>` 两端一起删记录（不可逆） |

## 已废弃

- 旧手柄帧 `DS4 <seq> <bits> ...`：等价 `port = 0`，只为老客户端保留，新代码别再产生。
- 端口 `9001`：曾想让 `rdmfi` 在自己进程里绑口收屏幕手柄，实测 `bind` 返回 `EPERM`（沙盒不给非 launchd 进程开监听 socket），屏幕手柄改走同一条 9000。
- `ios/legacy/recv9009`：首个守护进程雏形，已从仓库删除，需要时查 git 历史。
- App 内「启动 / 停止」按钮、状态里的 `RUN` 开关：已移除，`RUN` 恒为 1。
