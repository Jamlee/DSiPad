# DsiPad（iPad 端界面）

iOS 12.5.8 / iPad4,4 / Chimera 环境下自研工具链的前端：拉起 RetroArch、展示设备卡片与流量/延时、打开设置页。

## 编译（在设备上，clang 14 + iPhoneOS.sdk）

```sh
clang -fobjc-arc -isysroot /usr/share/SDKs/iPhoneOS.sdk \
      -target arm64-apple-ios12.0 \
      -framework UIKit -framework Foundation -framework QuartzCore \
      DsiPad.m -o DsiPad
```

> 不要链接 `AVFoundation`：本机 SDK 是 iOS 16 的，会转发依赖 `AVFAudio.framework`，而 iOS 12 没有该库，进程会在 dyld 阶段 `SIGABRT`。

## 安装

```sh
cp DsiPad /Applications/DsiPad.app/DsiPad
ldid -S -S/chimera/demo/ent3.plist /Applications/DsiPad.app/DsiPad
killall -9 DsiPad
```

`ent3.plist` 需含 `platform-application` 权限；重装后用 SpringBoard 图标手动拉起（`SBSLaunchApplicationWithIdentifier` 返回 9，不可用）。

## 数据来源

只监听 `9009`（守护进程镜像），自身不占 `9000`、也不再转发给 `rdmfi`。详见 `docs/protocol.md` 第 4 节。
