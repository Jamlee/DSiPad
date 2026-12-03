# dsipadd（iPad 端数据面守护进程）

由 launchd 常驻拉起，绑定 `9000` 收安卓报文：一路原样送 `127.0.0.1:9003`（rdmfi），一路加 `@<来源IP>#` 前缀镜像到 `127.0.0.1:9009`（DsiPad 界面）。

只处理四类报文，其余（`PING`、`STATUS` 等）既不转发也不镜像：

| 报文 | 频率 | 处理 |
|---|---|---|
| `DS4P ` | 30–60 Hz | 记录该端口 `gPadSeen`，两路转发 |
| `NAME ` | 2 s | 透传手柄真名，界面替换卡片上的 IP 行 |
| `ID ` | 2 s（与 `NAME` 同轮） | 透传设备 id，界面用它当卡片主键 |
| `MOVED ` | 事件 | 透传换槽位通知（带新 id），界面当场删旧卡 |

`FORGET ` 不过这里：界面点「忘记」时由 DsiPad 直接发往安卓 `9101`，`dsipadd` 不参与。

## 延时探针

独立线程 `rtt_thread`，每 0.5 s 对每个「3 秒内来过包」的端口发一次 `PING <port>` 到安卓 `9000`，40 ms 超时、只认 `PONG <同号>`；每端口独立指数平滑（α=0.3），结果以 `RTT <port> <ms>` 发到 `9003`，由 `rdmfi` 画成悬浮条。线程与收包循环分离，探测期间的阻塞不会堆住手柄包。

## 编译

```sh
clang -O2 -o dsipadd dsipadd.c
```

## 安装为 LaunchDaemon

```sh
cp dsipadd /chimera/demo/dsipadd
ldid -S -S/chimera/demo/ent3.plist /chimera/demo/dsipadd     # 必须在最终路径上签名
cp com.jamlee.dsipadd.plist /Library/LaunchDaemons/
launchctl unload /Library/LaunchDaemons/com.jamlee.dsipadd.plist 2>/dev/null
launchctl load -w /Library/LaunchDaemons/com.jamlee.dsipadd.plist
launchctl list | grep dsipadd      # 应为 <pid> 0 com.jamlee.dsipadd
```

排错：

- `launchctl list` 显示 `-  -9` 且没有进程 → 二进制签名没落在最终文件上，重新 `ldid` 后重载。
- 日志 `bind 9000 失败 errno=48` → 端口被 DsiPad 旧实例占着，先 `killall -9 DsiPad`。
- 运行日志 `/chimera/demo/dsipadd.log`，每 200 包记一行 `转发 #N →9003+9009`。
