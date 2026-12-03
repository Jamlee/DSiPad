# AGENT.md

给在本仓库干活的 AI / 维护者的约定。

## 规矩

- **发版必须等作者确认**：不要自己打 tag、建 GitHub Release、传资产。改动先 commit + push 到 main，发版等一句话。
- `docs/protocol.md` 只描述当前行为。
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
