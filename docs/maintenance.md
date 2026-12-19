# 项目维护与产物保留

## 2026-12-19 · 本地阅览室 v1.26.0（191）

本次新增漫画单击图片放大查看与一键保存、大图预览器动图暂停/播放与原图元信息条、视频当前帧无损截图保存到相册、TXT 小说正文净化规则（纯 Java 引擎 + 实时预览管理弹窗），并完成 `ComicAnimScheduler` 抽离、桌面单元测试补充、一键安全清理脚本 `tools/clean_cache.py` 与 GitHub Actions CI 工作流接入。

| 项目 | 结果 |
| --- | --- |
| 正式版 | [v1.26.0](https://github.com/RitaLosveth/local-reading-room/releases/tag/v1.26.0)，包名 `com.rita.pdftool`，架构 `arm64-v8a` |
| 本地包 | `dist/本地阅览室-v1.26.0.apk`，53,838,589 字节，与 `app/build/final.apk` 一致 |
| 发行附件 | `local-reading-room-v1.26.0.apk` |
| APK SHA-256 | `7a2ebdb7ccaacb2526c5ecba8dc55b4ff0f5f07614d780808c698283c9ff4a05` |
| 证书 SHA-256 | `c98759c2bb7a99c8eadbb3d664439c0157bc09c41e9da5fed4eddf69484d78af` |

完整构建通过 6 套桌面回归测试（含新增的 `ComicAnimSchedulerTest` 与 `NovelTextCleanerTest`）、9 项构建安全检查、30 项界面契约检查、10 项图标检查、5 套 Rust 单测共 40 项、minSdk 24 源码（133 个 java）与字节码（347 个 class）双 API 守卫、Android Lint、6 处版本口径检查、16 KiB ELF 对齐与签名核对，并通过 `python -B tools/clean_cache.py` 清理本轮编译中间缓存且验证保留产物 SHA-256 全部一致。

## 2026-12-19 · 本地阅览室 v1.25.8（190）

本次修复漫画阅读页动图滑到主页面后抽搐的问题（`PdfView` 活跃动图配额扩展为 4 活跃 / 6 缓存且优先淘汰屏幕外页面、移出 `onDraw` 状态设置与同步启停、补充纸底色与全视图 `invalidateDrawable`），并完成正式发版与编译缓存清理。

| 项目 | 结果 |
| --- | --- |
| 正式版 | [v1.25.8](https://github.com/RitaLosveth/local-reading-room/releases/tag/v1.25.8)，包名 `com.rita.pdftool`，架构 `arm64-v8a` |
| 本地包 | `dist/本地阅览室-v1.25.8.apk`，53,838,589 字节，与 `app/build/final.apk` 一致 |
| 发行附件 | `local-reading-room-v1.25.8.apk` |
| APK SHA-256 | `461b868f997ea855fda7ccfe1e2cc9832ba718dcc24371e69eaea621010f5e67` |
| 证书 SHA-256 | `c98759c2bb7a99c8eadbb3d664439c0157bc09c41e9da5fed4eddf69484d78af` |

完整构建通过 6 套桌面回归测试、9 项构建安全检查、30 项界面契约检查、10 项图标检查、5 套 Rust 单测共 40 项、minSdk 24 源码与字节码双 API 守卫（337 个 class）、Android Lint、6 处版本口径检查、16 KiB ELF 对齐与签名核对，并在发版后清理本次新生成的编译中间缓存（保留 `app/build/final.apk`、`final.apk.idsig`、`signature-check.log`、`dist/本地阅览室-v1.25.8.apk`、`build/dependencies/` 与 `app/debug.keystore`）。

## 2026-12-19 · 本地阅览室 v1.25.7（189）

本次汇总 v1.25.6（WebP 动图全链路适配与漫画阅读页内联动图播放）与 v1.25.7（应用内更新仓库迁移至 `RitaLosveth/local-reading-room`）的正式发行，并完成项目构建缓存清理与文档同步。本地包和 GitHub 附件仅文件名不同，均使用同一份签名产物。

| 项目 | 结果 |
| --- | --- |
| 正式版 | [v1.25.7](https://github.com/RitaLosveth/local-reading-room/releases/tag/v1.25.7)，包名 `com.rita.pdftool`，架构 `arm64-v8a` |
| 本地包 | `dist/本地阅览室-v1.25.7.apk`，53,838,589 字节，与 `app/build/final.apk` 一致 |
| 发行附件 | `local-reading-room-v1.25.7.apk`（公开 `releases/latest` 直连 HTTP 200 与下载校验通过） |
| APK SHA-256 | `56db7780532a0c4c43090a6b7025f867b7d51a61a6506bf5e4f23c9a080ffbca` |
| 证书 SHA-256 | `c98759c2bb7a99c8eadbb3d664439c0157bc09c41e9da5fed4eddf69484d78af` |
| 已清理缓存 | 移除 **2,552 个生成文件**，释放 **1,632,218,571 字节（约 1,556.60 MiB / 1.52 GiB）**，覆盖 `rust/target/`、`rust/.cargo/`、`third_party/unrar/out/`、`tools/__pycache__/`、`build/local125/` 与 `app/build/` 编译中间产物 |
| 保留项 | `app/build/final.apk`、`final.apk.idsig`、`signature-check.log`、`dist/本地阅览室-v1.25.7.apk`、`dist/SHA256.txt`、`app/debug.keystore` 与 `build/dependencies/` 下已校验的 LibVLC 3.7.7 依赖 |

完整构建通过 6 套桌面回归测试（含新增的动图 WebP / 静态 WebP 边界校验）、9 项构建安全检查、30 项界面契约检查、10 项图标检查、5 套 Rust 单测共 40 项（含 `gif_attachment_test` 动图 WebP 附件与静态 WebP 过滤）、minSdk 24 源码（130 个 java）与字节码（337 个 class）双 API 守卫、Android Lint（No issues found）、6 处版本口径检查、16 KiB ELF 对齐与签名核对。清理前后全部保留产物的 SHA-256 均核验一致。

## 2026-12-18 · 本地阅览室 v1.25.5（187）

本次正式发行合并 v1.25.0 至 v1.25.5 的更改。上一公开版本为 v1.24.69（181）。本地包和 GitHub 附件仅文件名不同，均使用同一份签名产物。

| 项目 | 结果 |
| --- | --- |
| 正式版 | [v1.25.5](https://github.com/RitaLosveth/local-reading-room/releases/tag/v1.25.5)，包名 `com.rita.pdftool`，架构 `arm64-v8a` |
| 本地包 | `dist/本地阅览室-v1.25.5.apk`，53,838,589 字节，与 `app/build/final.apk` 一致 |
| 发行附件 | `local-reading-room-v1.25.5.apk` |
| APK SHA-256 | `94cf93ee670e00ac981b9038cbadbd7778e4ba62f7104f323d60b5436f9db559` |
| 证书 SHA-256 | `c98759c2bb7a99c8eadbb3d664439c0157bc09c41e9da5fed4eddf69484d78af` |

构建通过 6 套桌面回归测试、Rust 测试、字节码 API 检查和 Android 资源检查。书库检查包含 77 个断言，界面检查包含 30 项，磨砂与配色测试包含 15 项。另用 JVM 模拟了 1,152 组窗口场景。此次未做手机真机验收，[界面复测清单](ui-presets.md)列出了建议核对的步骤。

## 2026-12-13 · 本地阅览室 v1.24.69（181）

本次仅在本地整理构建目录和文档。应用版本、源码和签名包保持不变。对应源码提交为 `2ed86705e76c36e5568f7337b511a2285b27592c`，功能改动见[更新日志](../CHANGELOG.md)。

### 安装包与清理范围

| 项目 | 结果 |
| --- | --- |
| 正式包 | `dist/本地阅览室-v1.24.69.apk`，53,789,437 字节（约 53.79 MB） |
| APK SHA-256 | `c55e746121a80bc027cdf6d4c17c11c27958f4c692da436dffa4c27a5372e368`，与 `app/build/final.apk` 一致 |
| 签名证书 SHA-256 | `c98759c2bb7a99c8eadbb3d664439c0157bc09c41e9da5fed4eddf69484d78af` |
| 编译中间文件 | 移出 2,304 个文件，共 1,610,233,934 字节。范围包括 `rust/target/`、构建脚本生成的 `rust/.cargo/config.toml`、`third_party/unrar/out/` 和 `app/build/` 中间产物。 |
| 旧分发包 | v1.24.68 移至系统回收站，重新生成 `dist/SHA256.txt`，清单只列 v1.24.69。 |
| 保留项 | `app/build/final.apk`、`final.apk.idsig`、`signature-check.log`、`app/debug.keystore` 和 `build/dependencies/` 下已校验的 LibVLC 3.7.7 依赖。 |

项目目录移出的文件合计 1,664,006,987 字节，约 1.55 GiB。其中 120,245,404 字节进入回收站，包括旧 APK 和 6 个 Android 构建子目录。回收站中的文件仍占用磁盘空间。

### 验证范围

- **清理前复测**。执行 `bash tools/run_tests.sh`，6 套桌面测试、9 项构建安全检查、27 项界面契约检查和 10 项图标检查均通过。新增用例覆盖 499、500、501 条记录边界，10,000 条路径的阅读顺序恢复，2,001 条视频收藏，重看进度以及备份写入、刷新和关闭异常。
- **原版构建**。v1.24.69 发版时通过 5 套 Rust 集成测试共 39 项、Java 源码与字节码兼容性检查、资源 NewApi 检查及安装包签名验证。本次整理未重新构建，也未进行 Android 真机安装或界面测试。
- **清理后核对**。使用文末的本地检查命令核对版本、分发清单、签名、原生库对齐和文档差异。此前各节的文件名、测试数量和清理记录均为对应版本的历史快照。

## 2026-12-09 · 本地阅览室 v1.24.68（180）

- 当前安装包 `dist/本地阅览室-v1.24.68.apk` 为 53,773,053 字节（约 51.28 MiB / 53.77 MB），与 `app/build/final.apk` 的 SHA-256 均为 `79d9ffe2063653e5f7a38214d180112a543abcb7c22daeb58fabc090afe1859c`，签名证书沿用 CN=Rita（SHA-256 `c98759c2bb7a99c8eadbb3d664439c0157bc09c41e9da5fed4eddf69484d78af`）。`dist/SHA256.txt` 已按当前目录重新生成，旧版 `dist/本地阅览室-v1.24.67.apk` 已移除，仅保留 v1.24.68 正式包。
- 在完整保留原有四套纸感预设（`studio` / `forest` / `grove` / `mist`）的基础上，新增五套「液态玻璃」搭配（冰川清透 `liquid_glass`、晨露桃金 `liquid_rose`、极光翡翠 `liquid_aurora`、暮光薰衣草 `liquid_lavender`、黑曜鎏金 `liquid_amber`）；新增原生 AGSL GPU 着色器与阻尼弹簧物理引擎（`LiquidGlassShader`、`LiquidGlass`），Android 13+ 启用纤薄水晶折光边与悬浮底栏背景折射，Android 7–12 自动降级为晶透 Canvas 绘制；同步完成全主壳极光透明承托、底栏切页去方框波纹以及阅读栏/播放器液态玻璃换装。
- 完整构建通过 6 套桌面测试（含 9 套预设的 `UiPresetTest` WCAG >= 4.5 与偏好隔离校验）、23 项 UI 契约测试、9 项构建安全测试、10 项图标测试、39 项 Rust 测试、minSdk 24 源码（121 个 java）与字节码（309 个 class）双 API 守卫、Android lint（No issues found）、6 处版本口径核对及 `dist/SHA256.txt` 校验；同步清理本次构建中间缓存 2,303 个文件（1,610,571,893 字节，约 1,535.96 MiB / 1.50 GiB），复核 `app/build/final.apk`、`dist/本地阅览室-v1.24.68.apk`、`build/dependencies/` 与 `app/debug.keystore` 均完好。

## 2026-12-06 · 本地阅览室 v1.24.67（179）

- 当前安装包 `dist/本地阅览室-v1.24.67.apk` 为 53,756,669 字节（约 51.27 MiB / 53.76 MB），与 `app/build/final.apk` 及 GitHub Release 公开下载附件 `local-reading-room-v1.24.67.apk` 的 SHA-256 均为 `f8faf9ffa7f47aed52d3911fc453d0a2c383854deb776a2a70856564903fd454`，签名证书沿用 CN=Rita（SHA-256 `c98759c2bb7a99c8eadbb3d664439c0157bc09c41e9da5fed4eddf69484d78af`）。`dist/SHA256.txt` 已按当前目录重新生成，旧版 `dist/本地阅览室-v1.24.66.apk` 已移除，仅保留 v1.24.67 正式包。
- 修复安装后首页偶发卡在「正在读取本机记录…」：将 `VideoDirectory.neighbors` 去重与定位升级为 `HashSet` + `VideoHistory.fastKey` 的 O(N) 纯内存查找，`VideoHistory.same` 通过 `sameLocalPath`/`sameLeafOrRelative` 消除不同本地文件比较触发的 `File.getCanonicalPath()` 磁盘 I/O，`VideoDirectory.children` 前置隐藏文件与非视频文件过滤；同时为 `WorkspaceView` 首页推荐下一集补充 1.5s 超时保护、全局 `Throwable` 兜底与 `host.runOnUiThread` 投递。
- 完整构建通过 6 套桌面测试、22 项 UI 契约测试、10 项图标测试、39 项 Rust 测试、minSdk 24 源码（119 个 java）与字节码（298 个 class）双 API 守卫、Android lint（No issues found）、6 处版本口径核对、`dist/SHA256.txt` 校验及 GitHub `releases/latest` 公开直连下载核验；同步清理本次构建中间缓存 2,292 个文件（1,610,408,620 字节，约 1.50 GiB）及 2 个无引用空目录（`app/res/drawable-nodpi`、`app/res/raw`），复核 `app/build/final.apk`、`dist/本地阅览室-v1.24.67.apk`、`build/dependencies/` 与 `app/debug.keystore` 均完好。

## 2026-12-06 · 本地阅览室 v1.24.66（178）

- 当前安装包 `dist/本地阅览室-v1.24.66.apk` 为 53,756,669 字节（约 51.27 MiB / 53.76 MB），与 `app/build/final.apk` 及 GitHub Release 公开下载附件 `local-reading-room-v1.24.66.apk` 的 SHA-256 均为 `cecc01014c02189111ff83e821f06f3e6b17286a83ce216c3313056f66a76c15`，签名证书沿用 CN=Rita（SHA-256 `c98759c2bb7a99c8eadbb3d664439c0157bc09c41e9da5fed4eddf69484d78af`）。`dist/SHA256.txt` 已按当前目录重新生成，旧版 `dist/本地阅览室-v1.24.64.apk`、`dist/本地阅览室-v1.24.65.apk` 已移除，仅保留 v1.24.66 正式包。
- `v1.24.65 – v1.24.66` 连续完成两项视频播放关键修复：新增 `VideoSeek` 并将平台引擎切为 `SEEK_CLOSEST_SYNC`、LibVLC 启用 `setTime(target, true)` 与 `--file-caching=150` 且合并排队寻帧（`drainQueuedSeek` + `seekSerial`），消除倍速下拖动进度条卡顿；随后将 `VideoPlayback` 平台监听器统一串行至 `EngineThread.IO`，`VideoCompletion.reachedEnd` 按倍速自适应片尾容差，阻断播完后错误回退、`applyRate` 隐式重启与 `surfaceDestroyed`/`onResume` 误重置，并在 `VideoDirectory`/`VideoActivity` 缓存同目录有序列表定位下一集且显式拦截自跳，修复连续观看后反复重播当前集的问题。
- 完整构建通过 6 套桌面测试、21 项 UI 契约测试、10 项图标测试、39 项 Rust 测试、minSdk 24 源码（119 个 java）与字节码（298 个 class）双 API 守卫、Android lint（No issues found）、6 处版本口径核对、`dist/SHA256.txt` 校验及 GitHub `releases/latest` 公开直连下载核验。
- 清理项目内被 Git 忽略的编译中间缓存与临时产物共 **2,292 个文件**，释放 **1,610,399,850 字节（约 1,535.80 MiB / 1.50 GiB）**，涵盖 `rust/target/`、`rust/.cargo/`、`third_party/unrar/out/`、`tools/__pycache__/` 与 `app/build/` 中间产物（保留 `app/build/final.apk`、`build/dependencies/` 与 `app/debug.keystore`）。清理前后 `app/build/final.apk` 与 `dist/本地阅览室-v1.24.66.apk` 哈希核验一致；同步更新 `CHANGELOG.md`、`README.md`、`docs/architecture.md`、`docs/maintenance.md` 与 `dist/使用说明.txt`。

## 2026-12-06 · 本地阅览室 v1.24.64（176）

- 当前安装包 `dist/本地阅览室-v1.24.64.apk` 为 53,756,669 字节（约 51.27 MiB / 53.76 MB），与 `app/build/final.apk` 及 GitHub Release 公开下载附件 `local-reading-room-v1.24.64.apk` 的 SHA-256 均为 `155caa759cc34e004bc247b06e7727e0e36e06de9ccac4dc67759c88453b3a78`，签名证书沿用 CN=Rita（SHA-256 `c98759c2bb7a99c8eadbb3d664439c0157bc09c41e9da5fed4eddf69484d78af`）。`dist/SHA256.txt` 已按当前目录重新生成（仅保留 v1.24.64 正式包）。
- `v1.24.59 – v1.24.64` 累计完成同目录手动与自动接卷（含卷末一键开启）、应用内 GitHub Releases 更新检查与签名校验、四板块连播与书库排序统一（视频 `VideoDirectory.compareVideos`、书籍 `Util.sortComics` / `sortNovels` / PDF `SORT_READ` 会话快照）、视频与小说页内自动连播开关，以及首页「接着看」长按 / `⋯` 菜单「删除当前记录」（仅隐藏首页展示，保留其他位置记录、支持撤销与重开恢复）。
- 完整构建通过 6 套桌面测试、19 项 UI 契约测试、10 项图标测试、39 项 Rust 测试、minSdk 24 源码与字节码双 API 守卫（扫描 297 个 class）、Android lint（No issues found）、6 处版本口径核对及 GitHub `releases/latest` 公开直连下载校验。
- 清理项目内被 Git 忽略的编译中间缓存与历史残留共 **2,346 个文件**，释放 **1,664,575,033 字节（约 1,587.46 MiB / 1.55 GiB）**，涵盖 `rust/target/`、`rust/.cargo/`、`third_party/unrar/out/`、`tools/__pycache__/`、`build/public-release-1.24.58/`、`build/release-1.24.58/`、`build/volume-check/` 与 `app/build/` 中间产物（保留 `app/build/final.apk`、`build/dependencies/` 与 `app/debug.keystore`）。清理前后 `app/build/final.apk` 与 `dist/本地阅览室-v1.24.64.apk` 哈希核验一致；同步更新 `README.md`、`docs/architecture.md`、`docs/maintenance.md` 与 `dist/使用说明.txt`。

## 2026-12-05 · 本地阅览室 v1.24.58（170）

- 本地安装包 `dist/本地阅览室-v1.24.58.apk` 为 53,740,285 字节，使用与 1.24.57 相同的签名证书。安装包与 `app/build/final.apk` 的 SHA-256 均为 `15bcc5a5bb4b0ea250290d16fbc5679f495b80682155380cb6583974da55edbb`，已更新 `dist/SHA256.txt`。
- Android 15 模拟器从 1.24.57 覆盖安装到 1.24.58，核对了版本号、首次安装时间和保留旧修改时间的 PDF 角标。修复验收还覆盖了 PDF、CBZ、TXT 和 MP4 的列表、网格、打开或播放后消标、重启后保留未打开条目的角标，以及单独授权的视频目录新增文件和子目录。
- 完整构建通过六套桌面测试、39 项 Rust 测试、Android lint 和源码及字节码 API 守卫。安装包通过签名、16 KiB 对齐、六处版本一致性和校验清单核对。

## 2026-12-02 · 本地阅览室 v1.24.57（169）

- 当前安装包 `dist/本地阅览室-v1.24.57.apk` 为 53,740,285 字节（约 51.25 MiB / 53.7 MB），与 `app/build/final.apk` 的 SHA-256 一致，均为 `84ace39d88366b297e3d47cb98e803d21f8b8fc75a6d99cd7e0419e9e91bb328`。本地 `dist/SHA256.txt` 已按当前安装包重新生成，旧版 `dist/本地阅览室-v1.24.56.apk` 已移除。
- 修复小说看完仍显示 99% 的问题：`NovelActivity` 左右翻页（含自动翻页）翻入全书最后一页即刻确认读完，并在 `savePosition` / `updateCornerProgress` 按末章完成状态落盘与显示 100%；`NovelChapterFlow` 新增 `showsBookEnd` 判定，`NovelTextView` 在上下滚动露出全书最后一行即触发完成，解除 `bookEnd` 拦截继续下滑的问题，并通过 `pendingEnd` 修复已读完书籍首帧布局前重开丢失完成标记的竞态。
- 完整构建通过 6 套桌面测试（含新增的 `NovelChapterFlowTest` 6 项 `showsBookEnd` 边界用例）、9 项构建安全测试、17 项 UI 契约测试、10 项图标测试、源码与字节码双 API 守卫（minSdk 24，扫描 292 个 class）、39 项 Rust 测试、Android lint（No issues found）、6 处版本口径检查与 5 个 `.so` 的 16 KiB ELF 对齐校验。
- 清理项目内被 Git 忽略的编译中间缓存共 2,286 个文件，合计 1,610,239,497 字节（约 1.50 GiB / 1,535.64 MiB），涵盖 `rust/target/`、`rust/.cargo/`、`third_party/unrar/out/`、`tools/__pycache__/` 与 `app/build/` 中间产物（保留 `app/build/final.apk`、`build/dependencies/` 与 `app/debug.keystore`）。清理前后 `app/build/final.apk` 与 `dist/本地阅览室-v1.24.57.apk` 哈希核验一致。GitHub `main` 同步源码、测试与文档。

## 2026-12-01 · 本地阅览室 v1.24.56（168）

- 当前安装包 `dist/本地阅览室-v1.24.56.apk` 为 53,740,285 字节（约 51.25 MiB / 53.7 MB），与 `app/build/final.apk` 的 SHA-256 一致，均为 `0cc718c1150ab20492f3ca83f5a929a31f8bcf9edc741f82e3008137238444bb`。本地 `dist/SHA256.txt` 已按当前安装包重新生成，旧版 `dist/本地阅览室-v1.24.55.apk` 已移除。
- 完成缩略图、开卷、视频与阅读体验全套升级：引入 `ThumbQueue` LIFO 优先队列、Rust PDF 低分辨率直出缩略图、漫画文件夹首图快路径、7z 封面提前停解与视频封面并行提取；新增 `ImageHeaderProbe` 纯 Java 图片头探测、`FileStatCache` 主线程零 `stat()` 缓存与 `SystemEngine` 懒探测页比；彻底移除小说离线朗读（`NovelSpeech`/`NovelSpeechText` 与 `TTS_SERVICE`）；视频播放器新增画面长按临时 `2× / 3×` 倍速与「适应 / 铺满裁切 / 16:9 / 拉伸」四种画面比例切换并清理 `VideoPlayback` 冗余 catch 告警；新增 `ImageExport` 支持将 EPUB 插图、GIF 与漫画页无损保存至相册 `Pictures/本地阅览室`；PDF/漫画/小说书库新增「全部 / 未读 / 在读 / 已读」四态阅读状态筛选栏，小说正文新增长按段落复制。
- 完整构建通过 6 套桌面测试（含新增的 `ThumbQueue` / `ImageHeaderProbe` / `FileStatCache` 25 项测试）、9 项构建安全测试、17 项 UI 契约测试、10 项图标测试、源码与字节码双 API 守卫（minSdk 24，扫描 292 个 class）、39 项 Rust 测试、Android lint（No issues found）、6 处版本口径检查与 5 个 `.so` 的 16 KiB ELF 对齐校验。
- 清理项目内未跟踪杂项与被 Git 忽略的编译中间缓存共 2,458 个文件，合计 1,614,516,798 字节（约 1.50 GiB / 1,539.72 MiB），涵盖 `.agents/`（172 个文件）、`rust/target/`、`rust/.cargo/`、`third_party/unrar/out/`、`tools/__pycache__/` 与 `app/build/` 中间产物（保留 `app/build/final.apk`、`build/dependencies/` 与 `app/debug.keystore`）。清理前后 `app/build/final.apk` 与 `dist/本地阅览室-v1.24.56.apk` 哈希核验一致。GitHub `main` 同步源码、测试与文档。

## 2026-11-30 · 本地阅览室 v1.24.55（167）

- 当前安装包 `dist/本地阅览室-v1.24.55.apk` 为 53,723,901 字节（约 51.24 MiB / 53.7 MB），与 `app/build/final.apk` 的 SHA-256 一致，均为 `370620ac699366057f6d1c7363ee7cfb00135f1167ceb02cfdb67b9e429fa5e1`。本地 `dist/SHA256.txt` 已按当前安装包重新生成，旧版 `dist/本地阅览室-v1.24.54.apk` 已移除。
- 完成全链路 P0–P3 稳定性、性能与体积优化：`libc++_shared.so`（9,072.4 KB → 1,342.1 KB）与 `libunrar_jni.so`（726 KB → 520.6 KB）符号裁剪，APK 体积由 61,342,461 字节降至 53,723,901 字节（减少 7.62 MB）；Rust PDF 引擎改为 `opt-level = "s"` + 渲染热路径 `opt-level = 3`、复用页渲染缓冲、`<= 16 MB` 内存读取防 `SIGBUS` 并修复大纲解析问题；UnRAR JNI 修复线程安全、列表模式、固实包回跳与 UTF-16 文件名；新增字节码级 minSdk 24 API 守卫并修复 7z/PdfEngine 在 Android 7.x 的兼容隐患；修复漫画 EXIF 旋转/切片、PDF 缩放平移、孤儿键清理误删、`ComicView` 批量删除锁死；优化 `Prefs`/`ScanCache`/`VideoHistory`、小说流式探测与 `Paint.breakText` 线性折行、`VideoActivity` 旋转保活与缩略图缓存内存回收。
- 完整构建通过 6 套桌面测试、9 项构建安全测试、17 项 UI 契约测试、10 项图标测试、源码与字节码双 API 守卫（285 个 class）、39 项 Rust 测试、Android lint、6 处版本口径检查与 5 个 `.so` 的 16 KiB ELF 对齐校验。
- 完成一轮实机 UI 与交互打磨：顶栏去重并接入跨板块全局搜索、首页紧凑统计板块使「收藏」与「已索引资源」进入首屏、清除首页背景飘动尘点、续读卡新增 `⋯` 快捷固定；修复小说/PDF/视频空态文案与控件一致性、消除单条重复续读卡与 PDF 封面露边、视频文件夹新增角标、四书库单子目录链首次自动展开；「更多」页隐藏冗余顶栏图标、顶部卡片换用新桌面图标、动态展示浅色/深色/跟随系统状态、亮度/常亮改用太阳图标并消除所有孤字折行。
- 在设备 `7e3f3193`（小米 2211133C，Android API 37）通过隔离设备回归（EPUB 18 项 + 备份往返 + 39 项原生/PDF/RAR 检查 + 52 项工作台检查），并通过裁剪后 `libc++_shared.so` + `LibVLC` 独立加载验证、同签名覆盖安装与逐页截屏复核。
- 清理项目内被 Git 忽略的临时垃圾与编译中间缓存共 2,354 个文件，合计 1,630,998,336 字节（约 1.52 GiB / 1,555.44 MiB），涵盖 `build/fix-validation/`（保留 `build/dependencies/`）、`app/build/` 中间产物（保留 `final.apk`）、`rust/target/`、`third_party/unrar/out/`、`rust/.cargo/config.toml` 及 `tools/__pycache__/`，同时清理手机端临时截屏文件。清理前后 `app/build/final.apk` 与 `dist/本地阅览室-v1.24.55.apk` 哈希核验一致。GitHub `main` 同步源码、测试与文档。

## 2026-11-30 · 本地阅览室 v1.24.54（166）

- 当前安装包 `dist/本地阅览室-v1.24.54.apk` 为 61,342,461 字节，与 `app/build/final.apk` 的 SHA-256 一致，均为 `0ca1c221387e98c8b7373d91788865a61067e264fc0a57d72845ad0d1913c8b7`。本地 `dist/SHA256.txt` 已按当前安装包重新生成，旧版 `dist/本地阅览室-v1.24.53.apk` 已移除。
- 统一 PDF 书库（`FolderBrowser`）与视频库（`VideoShelf`）排列样式对齐漫画与小说书库：PDF 默认改为列表模式并取消「本目录文件」包裹，同层混排子文件夹与直属 PDF；视频库接入统一 `LibraryToolbar`，列表项改为紧凑横向圆角卡片并显示文件夹视频计数。
- 完整构建通过 6 套桌面测试、9 项构建安全测试、17 项 UI 契约测试、10 项图标测试、minSdk 24 API 守卫、39 项 Rust 测试、Android lint、6 处版本口径检查与 16 KiB ELF 对齐校验。
- 在设备 `7e3f3193` 同签名覆盖安装 `1.24.54`（166），使用四类本地测试素材（PDF、CBZ、TXT/EPUB、MP4）对比核验了四个板块书库根层、目录内列表与九宫格排布，无异常日志。
- 清理项目内被 Git 忽略的临时垃圾与编译中间缓存共 2,664 个文件，合计 1,524,133,677 字节（约 1.45 GB），涵盖 `build/` 下历史验收记录与测试样本（保留 `build/dependencies/`）、`app/build/` 中间文件（保留 `final.apk`）、`rust/target/`、`third_party/unrar/out/`、`rust/.cargo/config.toml` 及 `__pycache__/`，同时清理手机端 `/sdcard/ui.xml`。GitHub `main` 同步源码与文档。

## 2026-11-30 · 本地阅览室 v1.24.53（165）

- 当前安装包 `dist/本地阅览室-v1.24.53.apk` 为 61,342,461 字节，与 `app/build/final.apk` 和本次真机安装的 APK 的 SHA-256 一致，均为 `38bfb31be66c835f496aff159ea8228f670cd8a4b066430108c6062bdf356ac8`。本地 `dist/SHA256.txt` 按目录中的实际安装包重新生成。
- 完整构建通过 6 套桌面测试、39 项 Rust 测试和 Android lint。推送前复跑了 10 项图标测试、17 项界面契约检查和 9 项构建安全测试。APK 签名、版本一致性、校验清单以及 16 KiB ELF 和 ZIP 对齐均复核通过。
- 在小米 2211133C（Android API 37）同签名覆盖安装，15 项 Android 图标检查通过，并在手机桌面点新图标确认应用能打开。图标形状、配色及生成步骤见 [图标说明](launcher-icon.md)。
- 将构建暂存目录的 2,635 个文件和项目内 11 份重复的日志、截图及界面转储移入 Windows 回收站，合计 1,403,717,287 字节。暂存目录内的签名副本随目录移入回收站。原签名文件、当前 APK、增量签名文件及真机图标截图的哈希在项目清理前后复核一致。
- 清理清单、复查日志、构建记录和真机验收保存在本地 `build/release-1.24.53/`。GitHub `main` 同步源码、资源、测试和文档。

## 2026-11-30 · 本地阅览室 v1.24.52（164）

- 当时的本地安装包为 `dist/本地阅览室-v1.24.52.apk`，大小为 61,326,077 字节。该包与当时的 `app/build/final.apk` 和手机上的 APK 的 SHA-256 均为 `719ed154448497b5a907a4e88e1b3ad4e4d9480728d002e9db473331a28394e6`。
- 最终构建通过 6 套桌面测试、39 项 Rust 测试、Android lint、签名校验以及 16 KiB ELF 与 ZIP 静态对齐。推送前复跑了 6 套桌面测试、9 项构建安全测试、17 项界面契约检查和 10 项图标测试。
- 在小米 2211133C（Android API 37）完成同签名覆盖安装。隔离设备回归通过 37 项检查及 EPUB、备份套件，另通过 52 项工作台检查。
- 真机样本确认 PDF 前后翻页，重开回到第 3 页。小说左右翻屏、纸色预览与取消通过，重开回到同一章第 2 屏。视频拖动进度、暂停光圈和控制栏显隐通过，暂停于 00:29，重开时已续播至 00:30，切换竖屏后位置一致。测试文件和相应最近记录已移除，测试期间调整的阅读设置已恢复。
- 清理项目内 47 个重复日志、派生截图及浏览器或界面转储，另清理该项目的构建和验收暂存文件 5,719 个，合计 2,868,648,411 字节。发布和回滚 APK、增量签名文件的 SHA-256 在清理前后一致。清理统计见本地 `build/release-1.24.52/project-cleanup.json`。
- 该版本的构建日志、真机结果和代表截图在本地 `build/release-1.24.52/`。当时同步了源码、资源、测试与文档，并在本地归档发布和回滚 APK。

## 2026-11-30 · v1.24.51（163）

- 四套外观统一使用六栏导航。书库卡片、设置子页、阅读工具栏和播放器采用共用调色板，设置增加常用开关。
- 真机走查覆盖四类书库、主题切换、备份与维护入口。隔离设备回归通过 37 项检查及 EPUB、备份套件，以及 52 项工作台检查。证据保存在 `build/release-1.24.51/`。

## 2026-11-29 · v1.24.50（162）

- 「高级与维护」增加独立的视频观看记录清空、失效视频移出以及视频缩略图缓存清理。验证使用隔离样本，涵盖书籍记录、视频收藏、首页固定项和原文件的保留。
- 隔离设备回归通过 37 项检查及 EPUB、备份套件，以及 49 项工作台检查。证据保存在 `build/release-1.24.50/`。

## 2026-11-27 · 本地阅览室 v1.24.49（161）

- 本地安装包为 `dist/本地阅览室-v1.24.49.apk`（61,275,600 字节）。它与 `app/build/final.apk` 的 SHA-256 均为 `797044db55a5506e9c7185639f287fb28ee71967818eb67d6f6e93e3a5ce5d80`。
- 完整构建通过 6 套桌面测试、39 项 Rust 测试、Android lint 及 16 KiB ELF 和 ZIP 静态对齐检查。在小米 2211133C（API 37）通过 37 项设备检查及 EPUB、备份套件，并通过 40 项工作台检查。同签名覆盖安装后成功打开首页，手机 APK 哈希与本地安装包一致。
- 清理 30 个生成文件，共 61,436,654 字节。包括旧试用包、重复设备日志、编译中间文件和自动生成的本机配置。历史发布包和设计资料用于回滚与维护。
- 本次构建、真机回归、签名、覆盖安装和清理结果存放在本机 `build/release-1.24.49/`。`dist/SHA256.txt` 列出本地安装包的校验值。

## 2026-11-25 · v1.24.48 源码同步与清理

- 同步首页视频缩略图与续播、备份预览与批量关联、扩展点击动效，以及对应的回归测试和文档。GitHub `main` 只接收源码、测试和文档，不发布 APK。
- 扩展动效版 `app/build/final.apk`（61,275,600 字节）的 SHA-256 为 `fa297a2318b3cee9df3722d14b900de94ac2f3950b5ed9cd7a337f4e90cdf0f8`。已在小米 2211133C 同签名覆盖安装，手机包哈希一致。常用按钮微光的隔离回归包含布局后触发、像素绘制、连点替换和移除清理，不等于逐页手测。
- 扩展动效版通过完整构建、39 项 Rust 测试、Android lint 与 16 KiB 静态对齐；设备隔离回归通过 37 项引擎及行为检查、EPUB / 备份套件和 31 项工作台检查。本次清理前重跑 6 套桌面测试、14 项 UI 契约、9 项构建安全及 10 项图标测试，全部通过。
- 清掉 **2,143 个生成文件，共 1,578,628,488 字节（约 1.58 GB）**：Rust、Android、UnRAR 编译产物，LibVLC 下载缓存、设备测试样本及编译文件、过期动效试用包和一份重复的发布包。只清理预先核对为 Git 忽略且在仓库内的生成物。
- 保留原 `dist` 发布包、历史回滚包、当前动效 APK、签名密钥、设计稿和关键验收日志；重建 `dist/SHA256.txt` 以反映 `dist` 中实际文件。最新构建和设备日志在本机 `build/page-motion-expanded/`，本轮清单与桌面测试日志在 `build/maintenance-sync-20261125/`。清理没有操作手机或重建缓存。

## 2026-11-25 · v1.24.48 发布包快照（160，扩展动效前）

- 本地发布包：`dist/个人工具箱-v1.24.48.apk`（61,275,600 字节），SHA-256 `0a5a50068caf0bb125b92106fdc324bca511f60695e99800080b61ba1ada145c`。小米 2211133C（API 37）同签名覆盖安装成功，手机包哈希与本地发布包一致，原安装时间不变。v1.24.47 原包哈希 `044f8d95…` 的副本在本机 `build/bugfix-verification-20261125-192213/installed-before.apk`。
- 完整构建通过 6 套桌面测试、39 项 Rust 测试、Android lint 与 16 KiB 静态对齐；真机隔离回归通过原有 37 项及 EPUB/备份套件，另通过 19 项首页、视频记录、备份预览及候选匹配检查。备份关联的数据测试使用隔离记录和模拟文档提供者，不改手机书库；实际 MP4 取帧另行验收通过。
- 同一手机各测 5 次：冷启动首帧中位数 295 → 278 ms；新版首页内容就绪中位数 292 ms，回到首页后刷新中位数 25 ms。500 条合成索引中，连续绑定并布局 200 行耗时 80 ms，离屏软件绘制滑动 P95 约 0.45 ms。该合成用例不包含封面解码与系统合成，不能当作实际掉帧率；未据此更换列表框架。取消过期首页加载已接入。
- 首页就绪口径参考 [Android 启动性能指南](https://developer.android.com/topic/performance/issues/launch-time)。该阶段的本地日志保留于 `build/release-1.24.48/`。

## 2026-11-25 · v1.24.47（159）

- 本地发布包：`dist/个人工具箱-v1.24.47.apk`（61,259,216 字节），SHA-256 `044f8d95ab963cfbf724ce9a2d3fa264d581e06fa78df1dcfd7c483f525efaf9`。已验证与 v1.24.46 同签名，在小米 2211133C 上覆盖安装并成功启动。
- 通过 6 套桌面测试、39 项 Rust 测试、Android lint、16 KB ELF 与 ZIP 静态对齐、六处版本一致性及 SHA-256 检查。隔离真机回归通过 37 项检查以及 EPUB / 备份套件；静态对齐不等于完成 16 KB 内核设备实测。
- 清理 **23 个生成文件，共 124,861,081 字节（约 125 MB）**：未签名和中间 APK、资源及编译中间文件、临时截图和测试样本。删除前核对路径在仓库内、未被 Git 跟踪；目录递归清理未获执行环境允许，Rust、LibVLC 及 Android 等缓存目录仍在本地，不入库。
- 保留新 APK、签名文件、签名密钥、设计稿及关键验收记录。旧 APK、对应使用说明和校验清单归档在本地 `build/release-1.24.47/previous-dist/`，可用于回滚。构建、校验和清理记录位于本地 `build/release-1.24.47/`。
- GitHub 只同步源码、测试和文档，不上传 APK、签名密钥或本地验收文件。

## 2026-11-24 图标改版上传前复查

这次将“林间书页”启动图标的 3 份矢量资源、5 档 PNG、生成器、桌面/Android 渲染测试及说明文档同步到 GitHub `main`。不提升版本号、不覆盖 `dist` 正式包、不上传 APK 或签名密钥。

- 上轮图标构建收尾已清理 1,979 个文件、约 1.35 GB 编译缓存。本轮确认 `rust/target/`、UnRAR 输出、依赖下载缓存以及 Android 中间产物均未再次堆积。
- 本轮另删除 **4 个文件，共 61,285,524 字节（58.45 MiB，约 61.29 MB）**：图标改动前的临时对比包 `build/icon-redesign/pre-icon.apk`，以及 `resource-id-audit.json`、`dex-resource-diff.txt`、`apk-diff.json` 三份已结束分析的诊断文件。保留对比结论，不保留重复整包。
- 逐项校验删除路径位于项目内，拒绝重解析点和 Git 已跟踪文件；清理前后 **670 个保留文件**哈希一致，不含 `.git` 元数据。
- 保留最新 APK、正式/历史发布包、签名密钥、设计稿、1024 px 图标导出、形状/尺寸预览、Android 渲染 PNG、成功构建和设备检查日志。
- 重跑 **10 项图标测试、9 项 UI 契约测试、9 项构建安全测试**，均通过；APK 原生库对齐、版本一致性、脚本语法与文档链接通过。
- 不重复完整构建、不操作手机，以免生成刚清掉的大体积缓存或改变用户状态。完整构建与真机结果仍以 [图标验收记录](launcher-icon.md) 为准。
- 清理清单、结果和本轮检查日志仅保留在本地 `build/maintenance-icon-20261124/`，不提交设备临时文件。

该轮完成时保留的 APK（历史快照）：

| 产物 | SHA-256 |
| --- | --- |
| 新图标开发包 `app/build/final.apk` | `7b96201545ed6d357dae80638e0b21281141e04d8f0701b9a232dee9c79c2a9d` |
| 原正式包 `dist/个人工具箱-v1.24.46.apk` | `4693f2b6e15ceb0eeea7e7494f58d8d118428b6951d0f367bcda61016c2f336b` |

## 2026-11-24 清理与源码同步

本次清理在四套 UI 预设真机验收之后进行，**不改业务功能、不提升版本号、不替换正式发布包**。改版源码、回归测试和说明文档同步至 GitHub `main`；二进制产物继续按 `.gitignore` 排除，不作为 GitHub Release 发布。

### 清理结果

- 删除 **2,266 个生成文件**，释放 **1,390,456,347 字节（1,326.04 MiB，约 1.39 GB）**。
- 删除前逐项校验绝对路径必须位于当前项目内，拒绝重解析点/链接及 Git 已跟踪文件；没有使用全仓 `git clean -xfd`。
- 对清理范围之外 **637 个文件**执行清理前后 SHA-256 对比，全部一致（不含 `.git` 元数据）。
- 本次未操作手机、远端数据或用户原文件。

### 已清理

| 范围 | 内容 | 再次使用 |
| --- | --- | --- |
| `rust/target/` | Rust 编译、测试、链接缓存 | 下一次构建重新生成 |
| `app/build/` 中间文件 | classes、dex、gen、解包的 LibVLC、stripped、unsigned/aligned APK 等 | 保留 final APK，其余下次构建重新生成 |
| `third_party/unrar/out/` | 本机编译的 UnRAR 库 | 下次原生构建重新生成 |
| `build/dependencies/` | 可校验并重新下载的 LibVLC AAR | 下次构建联网下载固定版本 |
| `build/fix-validation/` | 隔离设备测试的编译产物与临时样本 | 原始设备日志先留存，再删除生成内容 |
| `build/ui-presets-implementation/` 冗余内容 | 失败/中间轮次日志、重复截图和 XML、视频样片 | 保留最新构建日志、测试结果、脚本和代表性截图 |

### 明确保留

- `app/build/final.apk`、增量安装签名文件 `final.apk.idsig` 及签名检查日志。
- `dist/个人工具箱-v1.24.46.apk`、校验文件与匹配这份正式包的使用说明。
- `build/release-1.24.46/` 中历史发布记录、回滚包及其使用说明/校验文件。
- `build/design-proposals/` 设计稿，不把用户已经确认的设计过程当缓存删除。
- `build/ui-presets-implementation/` 的关键验收证据，以及 `build/maintenance-20261124/` 的清理计划、结果和隔离设备日志。
- `app/debug.keystore` 签名密钥、源码、测试、依赖锁文件、已入库的 `libs/` 和第三方源代码。密钥不入库，也不输出内容。

### 本次清理当时的 APK 不变性（图标更新前）

| 产物 | SHA-256 |
| --- | --- |
| 已验证开发包 `app/build/final.apk` | `0ce8461700bb2a06d1a1e936fb13710b21e7fe613c67b893e2c2085ce826b1b9` |
| 正式包 `dist/个人工具箱-v1.24.46.apk` | `4693f2b6e15ceb0eeea7e7494f58d8d118428b6951d0f367bcda61016c2f336b` |

后续图标改版重新生成了开发 APK，上表是此次清理的历史快照；图标版历史快照见 [图标说明](launcher-icon.md)。开发包和正式包版本号相同，但内容不同，以路径和 SHA-256 区分。此次上传是源码同步，不强行把开发包覆盖正式包。

## 验证与重新构建

### 只核对现有安装包和文档

在项目根目录用 Git Bash 执行。命令读取保留的文件，无需重新生成编译缓存。

```bash
python -B tools/check_release.py -v
python -B tools/make_sha256.py --check
python -B tools/check_native_alignment.py app/build/final.apk
sha256sum app/build/final.apk dist/*.apk
SDK=${ANDROID_SDK:-/c/Android/Sdk}
"$SDK/build-tools/36.0.0/apksigner.bat" verify --verbose --print-certs app/build/final.apk
git diff --check
```

### 需要重新编译时

`bash build.sh app` 会先清空 `app/build/` 再生成资源和编译产物。保留 `dist/` 下的签名 APK 和项目签名密钥。构建脚本会校验本地 LibVLC 依赖，缺少时再下载。

```bash
bash build.sh app
```

完整构建已包含桌面测试。若要单独复测，应在清理前运行 `bash tools/run_tests.sh`，其中玻璃效果测试依赖生成的 `R.java`。有设备时可在完整构建后执行 `python -B tools/device_regression/run.py --serial <设备序列号>`，将占位符换成实际序列号。

清理时按目录逐项核对，尤其要区分 `app/build/` 的编译中间文件和根目录 `build/` 下的依赖、设计稿与验收记录。Git 忽略规则也覆盖签名密钥和分发包，不能据此批量删除。
