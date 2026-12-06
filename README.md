# 本地阅览室

本地阅览室是一个面向 Android 的离线阅读器和播放器。用同一个应用整理手机上的 PDF、漫画、小说和视频，收藏喜欢的内容，并从上次的位置接着读或看。应用无需注册，无广告，阅读进度和观看记录保存在本机。

## 下载与安装

源码版本 **1.24.64**（176），支持 Android 7.0 及以上的 ARM64 设备（`arm64-v8a`）。

**[下载最新发布的 APK](https://github.com/Li-Ta/local-reading-room/releases/latest)** · [更新日志](CHANGELOG.md)

下载后在手机上打开 APK，按系统提示授权安装。已安装同签名版本的用户可以覆盖安装，继续使用原有的进度和收藏。

从 1.24.59 起，应用进入主界面时会定期检查 GitHub Releases。也可以在「更多 → 关于 → 检查更新」立即检查，在应用内下载 APK，再按 Android 提示确认安装。

## 支持的内容

| 类型 | 文件与目录 | 可以做什么 |
| --- | --- | --- |
| PDF | `.pdf` | 页面总览、大纲、跳页和续读。Android 15 及以上支持搜索有文字层的 PDF。 |
| 漫画 | CBZ、ZIP、CB7、7Z、CBR、RAR，或含至少五张直属图片的文件夹 | 按卷阅读、切换翻页方式、查看 GIF 和保存当前页。 |
| 小说 | TXT、EPUB | 查找章节和正文、连续滚动或左右翻页、调整字体和纸色、预览 TXT 编码、保存 EPUB 插图。 |
| 视频 | MP4、MKV、WebM、MOV、AVI、FLV、WMV、TS 等本地文件 | 续播、选集、同目录连播、切换音轨和内嵌字幕、调节倍速与画面比例。 |

实际解码能力取决于文件编码和设备。详细的格式限制、阅读手势和备份步骤见 [使用说明](dist/使用说明.txt)。

## 开始使用

1. **打开文件**。在对应板块点击右上角「打开」，通过系统文件选择器选择本地文件。
2. **整理书库**。在「更多 → 书库与扫描」设置目录，或授权扫描共享存储。视频也可以在视频库里直接点「选目录」。复制新文件后，点右上角「刷新」。
3. **继续读或看**。在首页从上次的位置继续，也可以在阅读或播放时点击星标，将条目加入收藏。
4. **备份记录**。在「设置 → 记录与备份」导出进度、收藏和观看记录。换机时另行复制原文件，再按需重新关联。

PDF、漫画和小说开启「读完接下一卷」后，上下滚动到卷末即可打开下一卷，左右翻页可从末页直接向前翻入下一卷。自动阅读到卷末也会打开下一卷，并停在该卷的续读位置。开关关闭且有下一卷时，可在卷末点击「开启并跳到下一章」，保存设置并立即换卷。相邻卷按同一目录内的同类文件名自然排序，也可在「定位 → 上一卷 / 下一卷」手动切换。

1.24.58 修复了 PDF、漫画和小说在复制时保留原修改时间导致的「新」角标漏标。视频库也会标出新增的视频，成功打开或播放后角标消失。

## 从源码构建

仓库的构建脚本在 Windows Git Bash 环境下验收。准备 JDK 17、Python 3（完整测试需要 Pillow）、Rust 工具链和 Android SDK。SDK 需要 Android 36 平台、Build Tools `36.0.0` 以及 Android NDK。当前构建使用 NDK `26.3.11579264`。

```bash
rustup target add aarch64-linux-android
python -m pip install Pillow
ANDROID_SDK=/c/Android/Sdk bash build.sh app
```

将 `ANDROID_SDK` 改为本机的 Android SDK 路径。首次构建会下载并校验 LibVLC 依赖。构建流程会运行桌面与 Rust 测试、检查 Android API 兼容性并签名，输出 `app/build/final.apk`。本地签名配置请参见构建脚本和 [架构说明](docs/architecture.md)。

应用内更新读取正式发行版。发布时请使用 `vX.Y.Z` 标签，上传同签名、版本号递增的 `local-reading-room-vX.Y.Z.apk`。

| 目录 | 内容 |
| --- | --- |
| `app/` | Android 界面、书库、阅读器和播放器。 |
| `rust/` | 基于 hayro 的 PDF 渲染引擎及测试。 |
| `tools/` | 构建、校验与回归测试工具。 |
| `docs/` | 架构、界面主题和维护记录。 |

## 文档与反馈

- [完整使用说明](dist/使用说明.txt)
- [逐版更新日志](CHANGELOG.md)与[维护记录](docs/maintenance.md)
- [架构与构建说明](docs/architecture.md) · [界面主题](docs/ui-presets.md) · [UnRAR 许可](third_party/unrar/license.txt)

遇到问题可以在 [GitHub Issues](https://github.com/Li-Ta/local-reading-room/issues) 提交反馈，附上应用版本、Android 版本和复现步骤。
