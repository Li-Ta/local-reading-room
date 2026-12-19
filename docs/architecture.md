# 本地阅览室 · 架构说明

> 面向「要改这个项目的人」（包括三个月后的自己）。
> 项目历史与逐版变更见 [`../CHANGELOG.md`](../CHANGELOG.md)。
> 本文以 v1.26.0（191）源码为基准。历史条目保留当时的实现，当前验证结果见[维护记录](maintenance.md)。

---

## 1. 一句话结构

**Java 安卓外壳 + Rust 渲染内核**，中间一层 JNI。没有 Gradle，构建是 `build.sh` 手写流水线。

```
app/src/com/rita/pdftool/          Java 扁平包
  MainActivity  ── WorkspaceView（首页 / PDF / 漫画 / 小说 / 视频 / 更多）
                       └─ 分类书架、设置子页、收藏、已索引资源和文件入口
  PdfActivity   ── PdfView + PdfGestures + AutoScroller
      └─ PdfEngine
           ├─ RustEngine   → RustBridge (JNI) → libpdftool_core.so (hayro)
           ├─ SystemEngine → android.graphics.pdf.PdfRenderer
           └─ ComicEngine  → ComicSource → Zip / SevenZ / Rar / Folder
  NovelActivity ── NovelSource → NovelPagerLayout → NovelTextView
  VideoActivity ── VideoPlayback → MediaPlayer / LibVLC
```

**回退策略**：Rust 加载失败、或某文件 Rust 打不开 → 自动落回系统 `PdfRenderer`。
两条路并存不是冗余，而是「自研内核还不支持全部畸形 PDF」的现实兜底。

`ComicEngine` 也挂在同一个抽象层下，漫画可复用 PDF 的阅读器和封面渲染链路。`ThumbLoader` 另有 EPUB 封面分支：直接读取书内封面，不经过 `PdfEngine`。

### v1.26.0 · 漫画单击放大保存、视频截屏、TXT 净化与工程自动化

- **大图预览与漫画单击放大**：`ReaderImageViewer` 新增动图「暂停 / 播放」按钮、底部原图元信息胶囊（格式、分辨率、体积与当前缩放倍率）及单击显隐控制栏；`PdfView.pageAtPoint` 与 `PdfGestures` 在保留屏幕中心 30%–70% × 25%–75% 呼出工具栏的前提下，支持漫画模式下单击图片非中心区或长按任意页直接打开 `ReaderImageViewer` 放大查看并保存（由 `Prefs.isComicTapZoom()` 控制，默认开启）。
- **视频当前帧高清截图**：`VideoActivity.captureCurrentFrame` 使用 `PixelCopy` 按最高 2560 px 边长抓取当前 `SurfaceView` 画面，后台无损编码为 PNG 后经 `ImageExport.saveToGallery` 保存至 `Pictures/本地阅览室`。
- **TXT 正文净化规则**：新增零 Android 依赖的 `NovelTextCleaner`（支持合并多余空行、去行首尾空白、最多 50 条自定义文本/正则规则、内置去广告/去网址模板与纯文本转义序列化，随 `Prefs.PREF_KEYS` 参与换机备份），`TxtNovelSource` 按章懒净化并缓存，`NovelCleanerDialog` 提供可视化规则管理与当前章首段实时预览。
- **状态机抽离与工程自动化**：从 `PdfView` 抽离纯 Java 状态机 `ComicAnimScheduler` 并在 `tools/next_volume_test/ComicAnimSchedulerTest.java` 中锁死防互踢边界；`tools/novel_test/NovelTextCleanerTest.java` 覆盖 TXT 净化引擎；新增一键安全清理脚本 `tools/clean_cache.py` 与 GitHub Actions CI 工作流 `.github/workflows/ci.yml`。

### v1.25.6 – v1.25.8 · WebP 动图适配、漫画内联动图与新仓库更新通道

- **动图识别与索引缓存（v1.25.6）**：`ImageHeaderProbe` 扩展 `ANIM_NONE / ANIM_GIF / ANIM_WEBP`，解析 WebP `VP8X` 动画标志位（bit 1，`0x02`）并提供完整字节的 `ANIM`/`ANMF` 块校验，严格区分动图 WebP 与静态 WebP（`VP8 ` / `VP8L` / 未置动画位的 `VP8X`）。`ComicIndex` 缓存版本升至 `v4`（`VERSION = 3`），随尺寸一并落盘 `anim[]`，`ComicEngine` 按内容魔数（不依赖文件后缀）暴露 `animatedPageType` 与 `canInlineAnimate`。
- **漫画内联动图与大图预览（v1.25.6 / v1.25.8）**：`ReaderImageViewer` 在 Android 9+（API 28+）通过 `ImageDecoder.decodeDrawable` 统一解码播放 GIF 与动图 WebP，按格式绘制 `GIF` / `WEBP` 角标并保留原名与原格式导出。`PdfView` 在漫画模式下对屏幕内可见的非切片动图页按离屏幕中心距离选出至多 4 页活跃播放、缓存上限 6 槽（优先淘汰屏幕外页面，彻底杜绝同屏多动图互踢抽搐），仅在解码完成与状态变化时异步调 `start()`/`stop()` 并绘制纸底色与全视图 `invalidateDrawable`；支持缩放与夜间反色、跳过自动裁白边，由 `Prefs.isComicAnimAutoPlay()`（`comic_anim_autoplay`，默认开启）控制，Android 7–8 及超过 16 MB 的超大动图自动回退静态首帧。
- **EPUB 插图与 PDF 动图附件（v1.25.6）**：`NovelTextView` 按检测结果标注 `GIF` / `WEBP` 角标；Rust 侧 `gif_core.rs` 扩展提取 `.webp` / `image/webp` 嵌入附件并在入列前过滤静态 WebP。
- **应用内更新仓库迁移（v1.25.7）**：`GitHubUpdate.REPO` 切换至 `RitaLosveth/local-reading-room`，使禁用自动重定向的 `releases/latest` 查询直接命中 `HTTP 200` 并通过下载前缀校验。

### v1.25.5 · 智能书库和弹窗

- `SmartLibrary` 负责扫描进度、结果列表、保留项选择和删除确认。`LibraryInventory` 汇总已授权的资源，按分类统计数量与容量。`LibraryCheck` 先比较大小和文件前缀，再按完整 SHA-256 分组。相似名称独立列出，不能作为判定内容相同的依据。
- 单份查重删除由 `DuplicateRemoval` 重新核对目标与保留文件的摘要和状态。`DuplicateBatch` 按组生成任务，每个选中的组指定一份保留文件。普通列表的 `OriginalRemoval` 只接受手动选中的本地文件，逐项检查权限及文件是否变化，不递归删除目录，也不自动寻找副本。
- 删除原文件与清理应用内记录分开处理。删除成功后刷新相关列表与容量，原路径的收藏和进度继续保留。需要改用另一份文件时，可走重新关联流程。
- `AppDialogs` 统一普通弹窗和全屏预览的背景。窗口模糊仅作用于下层页面。跟随窗口挂载和移除注册、注销系统模糊状态监听。内嵌浮层使用 `UiPreset.dialogColors` 的不透明渐变，具体见[界面预设](ui-presets.md)。

### v1.24.69 · 记录恢复与异步任务

- **书库与备份**。按书保存路径，兼读旧索引。清理、预览和导出如何处理路径不明及重复项，见 §5.2。
- **目录和接卷**。书籍相邻卷查找在后台执行。按最近阅读排序时，`PdfActivity` 在写入本次打开时间前捕获同目录顺序。`ReadOrderStore` 将文件名序列存到私有缓存的 `pdf-order/`，页面状态只保存当前路径及 36 字符的顺序标识。缓存缺失、损坏或目录不匹配时重新枚举。切书或离开后，界面丢弃过期查找结果。
- **阅读位置**。横向阅读时，`ReaderProgress` 以总页数减一换算滑块和页码，单页单独处理。`PdfActivity` 允许恢复图片目录，在引擎成功打开后按 `isComicEngine()` 决定菜单与翻页方向。小说恢复见 §3.4。
- **批量操作**。PDF、小说批量删除在后台逐项核对并删除，界面按实际成功清单更新。视频选择与关联在后台查询提供方并处理授权，合并顺序见 §5.4。
- **更新检查**。首次进入主界面可检查本地安装包。自动联网检查距上次成功通常至少 6 小时，同一进程重试间隔 10 分钟。手动检查可跳过间隔，若正在读取本地包则等待该结果。

### v1.24.68 · 液态玻璃原生光学引擎与五套外观搭配

- **外观预设扩展（`UiPreset` / `Palette` / `PresetPanel`）**：在完整保留原有四套纸感预设（`studio` / `forest` / `grove` / `mist`）的前提下，新增 5 套液态玻璃搭配（`liquid_glass`、`liquid_rose`、`liquid_aurora`、`liquid_lavender`、`liquid_amber`），每套自带独立浅色、深色曜石调色板及三色极光参数，全部纳入 `UiPresetTest` WCAG AA（>= 4.5）对比度与偏好隔离单测。
- **双层渲染与物理弹簧内核（`LiquidGlassShader` / `LiquidGlass`）**：Android 13+ 通过 AGSL `RuntimeShader` + `RenderEffect` 渲染纤薄水晶折射边、触摸焦散与悬浮底栏背景折射，API 31+ 启用弹窗背景虚化，Android 7–12 自动降级为晶透 Canvas 绘制，全部高 API 调用由源码与字节码双 API 守卫校验；内置半隐式欧拉二阶阻尼谐振弹簧（`LiquidGlass.Spring`），静止自动注销 `Choreographer` 回调。
- **全控件适配与透明承托**：主工作区以 `RoomAmbience.backdrop` 提供全屏无接缝极光画布，分类书架与设置页在液态模式下通过 `Palette.canvasBg` 透明承托，悬浮胶囊底栏与 `WorkspaceNav` 滑动放大镜透镜、通用控件（`Ui`、`LibraryToolbar`、`RecentShelfChrome`、`AppDialogs`）、阅读工具栏（`GlassPanel`、`ReaderTopBar`、`ReaderBottomBar`、`NovelStylePanel`）及视频播放器控制栏（`VideoActivity`、`ControlPulse`）全量切换，正文与视频画面保持纯净。

### v1.24.59 – v1.24.67 · 排序衔接、首页隐藏、倍速快寻与连播稳定

- **视频倍速快寻、连播防重播与首页加载防卡死（1.24.65 – 1.24.67）**：新增 `VideoSeek` 统一寻帧定位与关键帧落地判断；`VideoPlayback` 平台引擎改用 `MediaPlayer.SEEK_CLOSEST_SYNC`、LibVLC 启用 `setTime(target, true)` 与 `--file-caching=150`，并在串行队列合并连续排队寻帧（`drainQueuedSeek`），配合 `seekSerial` 与界面进度条精确对齐。1.24.66 将平台监听器统一串行至 `EngineThread.IO`，`VideoCompletion.reachedEnd` 按倍速自适应片尾容差，播完后阻断回退重播与 `applyRate` 隐式重启；`VideoDirectory` 与 `VideoActivity` 缓存同目录有序列表定位下一集并显式拦截自跳，修复播完切集时 `surfaceDestroyed` / `onResume` 误重启当前视频的问题。1.24.67 将 `VideoDirectory.neighbors` 升级为 `HashSet` + `VideoHistory.fastKey` 的 O(N) 纯内存去重定位、`VideoHistory.same` 消除不同本地文件的冗余 `canonicalPath` 磁盘调用、`VideoDirectory.children` 前置非视频过滤，并为 `WorkspaceView` 后台加载补充 1.5s 推荐超时、异常兜底与 `host.runOnUiThread` 投递。

- **排序一致的同目录连播（1.24.60 – 1.24.63）**：PDF、漫画、小说与视频的上一卷 / 下一卷、上一集 / 下一集统一跟随各书库当前排序。视频由 `VideoDirectory.compareVideos` 供 `VideoShelf` 与 `VideoDirectory.neighbors` 共用；书籍由 `Util.siblingBook` 按板块分发至 `sortFiles` / `sortComics` / `sortNovels`（同值以文件名自然序兜底）。PDF 选用「按最近阅读」排序时，`PdfActivity` 在打开目录首卷时捕获 `readOrderSnapshot` 并经 `Util.siblingFromSnapshot` 推进，避免写入最新打开时间引发回绕循环。卷末关闭自动续接时由 `ReaderDialogs.offerAutoNextVolume` 提供一键开启并换卷；视频播放器顶栏「更多 / 选集」及三类阅读页右上角菜单均提供页内连播开关。
- **首页「接着看」独立隐藏（1.24.64）**：`HomeResumePins` 在 `video_history` 共享偏好中以 `home_resume_hidden` 独立存储首页隐藏项与时间戳（`hiddenAt`）。在 `WorkspaceView` 首页「接着看」长按或点 `⋯` 选择「删除当前记录」仅写入隐藏名单并取消该项固定，不触碰各板块「最近」、收藏、进度或原文件；底部提供一键撤销，且后续再次打开该文件（打开时间晚于 `hiddenAt`）或重新固定时自动恢复显示。
- **应用内更新（1.24.59）**：`AppUpdates` + `GitHubUpdate` 定期或在「更多 → 关于」查询 GitHub 公开 `releases/latest` 接口，校验版本、资产名、大小、SHA-256 摘要与 APK 签名证书一致性后，通过 `UpdateApkProvider` 交由系统安装器确认更新。

### v1.24.54 · 四板块书库统一排布

`FolderBrowser`（PDF 书库）与 `VideoShelf`（视频库）对齐 `ComicView` / `NovelView` 的书库排布：四板块共用 `LibraryToolbar` 搜索与操作栏，默认列表模式、16 dp 圆角卡片行与 10 dp 透明分隔间距；PDF 书库采用与漫画、小说相同的 `liftLoose` 规则与统一列表/网格适配器，同层直接展示子文件夹和直属 PDF，不再包裹「本目录文件」条目；视频库列表行改为紧凑横向卡片并在全局扫描下统计目录视频数，「最近」与「收藏」保留宽图预览卡片。

### v1.24.52 · 阅读与播放界面

`NovelStylePanel` 共用默认排版对话框与小说底栏面板的草稿、字体导入和预设逻辑。小说正文在工具栏尺寸变化时按字符位置重排，选纸色时只重绘。PDF 与漫画的视口留出工具栏高度，高度变化时保留页内位置。阅读与视频的拖动进度条使用 `Ui.styleSlider`，续读与续播沿用原有记录。

### v1.24.51 · 统一界面

`WorkspaceView` 提供统一六栏导航，并通过同一个主容器展示原有的分类书库和 `MoreView`。全局收藏、索引和文件入口保留在首页。分类书库仍使用各自的页签、筛选和扫描数据。

`PresetPanel` 直接应用 `ui_preset` 并在重建后恢复当前设置页。常用开关批量操作全局阅读常亮及五个视频开关。控件使用 `Ui`、`Palette` 和 `ReaderTopBar` 共用样式。动画由 `WorkspaceNav`、`PageMotion`、`ControlPulse` 和 `RoomAmbience` 绘制并遵循系统设置。

### v1.24.47 · 界面预设

新增 `UiPreset → Palette → Ui/AppDialogs/ReaderBottomBar` 外观链和 `WorkspaceView` 导航外壳。`MainActivity` 保留旧分类页的懒加载容器，外壳仅负责统一首页、收藏和已索引资源；不会新增一套书库持久化存储。预览仅在对话框本地更新，应用写入 `ui_preset` 后重建 Activity。视频与小说纸色仍使用独立偏好。

构成、恢复边界和测试详见 [`ui-presets.md`](ui-presets.md)。本增量已纳入 v1.24.47。构建产物保留与安全清理规则见 [`maintenance.md`](maintenance.md)。

`WorkspaceNav` 保留固定的可点击导航按钮，单独绘制并移动选中底色；系统导航区留白放在圆角卡片外。`ReaderTopBar` 统一两行居中排版；`ReaderChapters` 为 PDF 缓存页码到章节的索引，换文档时清空并拒绝旧回调，图片漫画按卷退回页码。

小说 `pg2_` 仍记录章内虚拟屏。全书列表、右下角进度和完成筛选使用 `NovelPosition`，打开、定位和重排与主动到达全书结尾分开；v1.24.57 起，左右翻页翻入全书最后一页以及上下滚动视口底部露出最后一行（含短末章与 `bookTail` 留白区，见 `NovelChapterFlow.showsBookEnd`）即确认读完，并通过 `pendingEnd` 避免首帧布局前丢失已读状态。视频收到解码结束事件后才判定完成，已知总时长时还核对实际播放位置是否接近末尾。手动纠正只更新完成标记。

### v1.24.50 · 视频清理

`VideoHistory` 在一次偏好更新中移除最近记录和打开时间，并清除收藏及首页固定项内保存的续播位置和完成标记。收藏和固定项保留文件 URI 与时长。最近记录的读取授权仅在目录、收藏和固定项均未使用时释放。无法访问的最近视频先列为候选，确认后仅移出选中项。

`VideoThumbnails` 在同一个工作队列清理私有缓存，设置页显示磁盘文件的实际大小。视频设置与高级维护共用清理入口的处理方法。

### v1.24.49 · 固定续读和前台刷新

`WorkspaceView` 在读取已有打开记录时组装首页主卡和最多两条续读记录。`HomeResumePins` 单独保存最多三个固定项，书籍按类型与路径区分，视频沿用 `VideoHistory` 的 URI 比较。视频最近记录到达上限后，固定项仍保留续播位置和所需的文件读取授权。

`MainActivity.onResume` 会刷新已显示的首页或分类页。PDF、漫画和小说在后台检查现有索引，按当前扫描范围及检查代数合并结果。视频库根据全局扫描或系统文档目录分别刷新。固定书籍的原路径失效时，首页仍可显示原进度和重新定位入口。同一文件回到原路径后，下一次刷新即可恢复直接续读。

### v1.24.48 · 首页推荐与备份预览

统一首页在后台读取进度，优先推荐仍在读、在看的记录。最近视频已播完时，和播放器复用 `VideoDirectory.neighbors` 的同目录排序（1.24.63 起跟随视频库当前排序）。推荐不写历史，不扩大授权；横向卡片与列表复用 `VideoThumbnails`。`reportFullyDrawn` 在首页内容就绪后报告，不等待装饰性缩略图；返回首页的更新只记本机诊断耗时。

`Prefs.previewBackup` 与实际合并使用同一套判断，但不写入，也不触发旧进度迁移。目录批量匹配只提供候选，默认不勾选；选定的视频在确认时才持久化系统文件授权。旧备份没有大小字段时正常保留为未知；视频扫描与时长探测设上限。

### v1.24.48 · 点击动效

`WorkspaceNav` 在选中背景上绘制微光，`PageMotion` 为其他按钮复用同一绘制逻辑，通过 [ViewOverlay](https://developer.android.com/reference/android/view/ViewOverlay) 加在控件上，不接管触摸，也不改动原点击回调。筛选切换如果重建按钮，会在新选中控件布局后播放。连点会替换上一个效果，动画结束或控件离开窗口时移除叠层。

`ReaderFavorite` 和 `VideoActivity` 仍只在成功加入收藏时播放涟漪。动效没有独立的持久化偏好，时长跟随系统，正文、视频画面和滚动不添加叠层。

### 1.1 小说为什么不走 PdfEngine（1.23.0）

小说**刻意**没有做成 `PdfEngine` 的第四个实现，也没有给 `PdfView` 加文字分支。
判据只有一条：**`PdfEngine.open()` 把页几何定死了，而文字流的页几何随字号变。**

- `PdfEngine` 的语义是「打开一本书 → 页数、页比例确定 → 按页渲染位图」。
  漫画能塞进去，是因为它的「页」也是位图，几何在图被解码时就定下了；
- 文字不行。字号从 18 sp 调到 20 sp，一屏能装的字数全变，**整个分页结果作废**。
  若硬塞进 `PdfEngine`，等于每次调字号都要「换一本书」重新 `open()`，
  而 `PdfView` 里那条渲染队列 / 页缓存 / 比例门禁全都要跟着重来；
- 所以小说是一条**平行的独立链**：`NovelSource`（数据）+ `NovelPagerLayout`（分页算法）
  + `NovelTextView`（自绘）+ `NovelActivity`（界面）。四处都不碰 PDF 的东西。

代价与守则：

| 代价 | 守则 |
|---|---|
| 小说不复用 `PdfView` 的渲染队列与裁边 | 文字按当前字号在主线程排版；EPUB 位图单独异步解码和缓存，见 §3.4 |
| 章节与分页 | `Prefs.setNovelPosition` 同时保存章号、章内屏号和位置锚点，见 §5.1。纵向连续滚动用虚拟屏计算进度，横向翻页直接按屏显示。 |
| 排版尺寸变化 | 优先按正文字符和插图序号定位。只有旧记录缺少可用锚点时才用章内屏号和比例估算。 |
| 一本书 N 章，画布只装 1 章会「滚到底不动」（1.24.1） | 画布装**当前章 + 下一章**两段，滚过 `switchY` 就地切换（`scrollY -= switchY` 后重排）。**只多排一章**：整本几 MB 全排要几十秒，一章几千字 < 3 ms。跨章由视图自己完成，`Activity` 只收 `onChapterAutoSwitched` 落盘章号——**绝不在那边调 `setChapter`**，那会把 `scrollY` 归零、画面跳回章首 |

---

## 2. 目录与职责

| 路径 | 职责 | 注意点 |
|---|---|---|
| `app/src/com/rita/pdftool/` | 全部 Java，**扁平包**（无子包） | 命名按职责组织 |
| `app/res/` | 资源 | 颜色全部走 `Palette`，禁止直接 `getColor(R.color.x)` |
| `app/src/com/rita/pdftool/PdfView.java` | 阅读器核心：排版、渲染队列、绘制 | **最复杂的一个文件**，改动前先读第 3 节 |
| `app/src/com/rita/pdftool/PdfGestures.java` | 手势判定：缩放 + 点击/双击/长按/拖动/甩动（1.14.22 从 PdfView 搬出） | 只管**怎么判**，动作（滚动/翻页/重排）仍在 PdfView；靠包内可见的 `v.xxx` 读写状态 |
| `app/src/com/rita/pdftool/AutoScroller.java` | 自动阅读纵向滚动的时间轴（1.14.23 从 PdfView 搬出） | **零 android 依赖**，时间由调用方传入；三条规则互相制衡，改一条要想清另两条 |
| `app/src/com/rita/pdftool/NovelSource.java` | 小说源抽象 + txt/epub 两个实现（1.23.0） | **零 android 依赖**，改这里立刻跑 `tools/novel_test/run.sh`；`Util.isNovelName` 只是转发，规则由它持有 |
| `app/src/com/rita/pdftool/NovelPagerLayout.java` | 文字分页算法：宽度/字号/行距 → 屏（1.23.0） | **零 android 依赖**；宽度由 `Measure` 回调传入，中文避头尾禁则写在这里 |
| `app/src/com/rita/pdftool/Prefs.java` | 书籍记录和通用偏好 | 按书与全局键见 §5。视频记录、视频偏好和自动更新使用独立存储。 |
| `rust/src/lib.rs`、`rust/src/gif_attachment.rs` | JNI 入口、渲染调度与 GIF 附件读取 | 与 `RustBridge.java` 的声明配套，异常处理见 §4。 |
| `rust/src/pdf_shell.rs` | PDF 外壳识别：剥 multipart 壳、`startxref` 饱和溢出边界 | 由 `mod pdf_shell` 挂进 lib.rs；测试用 `#[path]` 引**同一个文件** |
| `rust/src/blit.rs` / `outline.rs` / `gif_core.rs` | 位图拷贝、大纲遍历、GIF 附件提取的纯 Rust 生产模块 | 由 `lib.rs` 与 PC 侧单测共享，避免手抄副本漂移 |
| `rust/tests/` | Rust 侧 PC 单测（不需要 NDK） | `blit_test`(5) / `pdf_shell_test`(18) / `outline_test`(5) / `destination_test`(9) / `gif_attachment_test`(2) = 39 条 |
| `rust/src/destination.rs` | PDF 大纲目的地解析 | 显式数组、命名目标、旧式 Dests 与名称树共用有界解析；真实 PDF 回归在 `rust/tests/destination_test.rs` |
| `tools/` | 构建辅助 + PC 侧测试 | `run_tests.sh` 是六套测试的统一入口，已挂进 `build.sh` 第 5 步 |
| `third_party/unrar/` | UnRAR 7.1.6 源码（RAR4 + RAR5） | 补丁随源码走（`os.hpp` 关掉 Android 没有的 `lutimes`），重新解包会被覆盖 |
| `third_party/unrar-jni/` | JNI 桥 `unrar_jni.cpp`（注意与 `unrar/` **平级**，不在里面） | 只暴露 open / count / name / size / encrypted / extract / close / error |
| `libs/` | Java 第三方 jar（3 个，d8 打进 dex） | commons-compress(7z) / xz(LZMA) / commons-io |
| `dist/` | 发布产物（`*.apk` 与 `SHA256.txt` 不入库） | `make_sha256.py` 维护清单；`pack.py` 刻意**不**往这里写 |

---

## 3. 渲染线程模型（改 PdfView 前必读）

### 3.1 一条硬约定

每个阅读引擎的原生操作都交给创建它的渲染线程。Rust 的 `Doc` 持有包含 `Rc<RefCell<…>>` 的渲染缓存，不能在线程之间转移。

`PdfView.open()` 通过 `submitTask` 排队创建引擎。渲染线程读取页比例、渲染位图、提取大纲并关闭引擎。主线程接收结果、处理布局与绘制。PDF 正文搜索另开只读句柄，不占用当前阅读引擎。

### 3.2 渲染队列

```
主线程                          渲染线程 (pdf-render)
  onDraw ──enqueueRender──▶ pageJobs (PriorityQueue, 按距当前页远近)
                                   │
  beginJump() ──renderGen++──▶      │ 旧代际的任务直接丢弃
                                   ▼
                             runRenderJob → renderPageBitmap → MAIN_HANDLER.post 回主线程入 LRU
```

- `renderGen` 标记位图任务。跳页或切换文档后，旧任务及已回投的旧位图失效。`failedPages` 避免每次绘制都重复请求失败页面。
- `openSeq` 标记当前文档。`submitRatioTask` 回投前核对文档序号、引擎和页数。跳页会改变 `renderGen`，同一文档的比例结果仍然有效。
- 新文档的初始进度由 `nextRestore` 传入。排版或比例尚未就绪时，跳页会更新 `pendingRestore`。两者就绪后，`applyPendingPosition()` 才应用最终位置并通知页面。

### 3.3 切书与关闭

1. 渲染线程把刚打开的引擎登记在 `pendingOpenedEngine`。只有匹配当前文档的主线程回调可接管。打开期间取消时由创建线程关闭，投递失败时由 `closePendingOpen()` 回收。
2. `close()` 使旧文档请求失效。在 `taskLock` 内，当前引擎和待接管的引擎进入 `retiredEngines`，普通任务与页面队列分别清空。主线程发出通知后返回。
3. `renderLoop` 每次先取待释放的引擎，在锁外关闭，再处理下一本书。停止且清退队列为空时，在锁内清空线程引用后退出。连续换卷可以复用同一个渲染线程，无需在主线程等待。

### 3.4 小说加载、分页与 EPUB 插图

- `novel-load` 后台线程打开小说，解析章节、正文与插图引用。主线程接收解析结果，用 `Paint.measureText` 排版并绘制。
- 绑定新书时重新应用单书亮度和排版。加载完成并且页数有效后才保存页面状态。首次布局尚未完成时，`NovelTextView` 暂存字符、插图序号或旧页码，等待分页后再恢复。阅读时长同时计入单书和每日统计。
- TXT 分章保留连续标题，避免把「第二回合」一类正文当作章名。EPUB 的归档路径按百分号转义解码，字面加号保留。
- **失败退出（1.24.46）**：未加载成功的错误弹窗用 `setOnCancelListener` 与「返回」按钮一起结束 Activity；不能改成所有 dismiss 都退出，否则「更换编码」会误关阅读页。取消编码选择会重现错误弹窗，已加载书籍更换编码失败仍保留原书。
- **EPUB 元数据（1.24.46）**：OPF、container、NAV、NCX 与加密声明改用有界、离线 SAX 解析，禁用外部实体并提供空实体解析器，限制节点与嵌套深度。支持合法 XML 属性空白和命名空间；IDPF / Adobe 字体混淆不视为正文 DRM，真实正文加密与缺失 spine 章节明确失败。
- **正文插图（1.24.19）**：可见插图由 `epub-illustration` 工作线程从书内读取并采样解码，再回主线程写入阅读器位图缓存。回调核对书籍身份，避免换书后贴错图。切书或销毁阅读页时关闭旧 EPUB 的 `ZipFile`；读不到图时回退为提示。
- **书架封面（1.24.19）**：`ThumbLoader` 在自己的后台线程读取、缩放并缓存封面。书架只解析封面所需的条目，不逐章解正文。
- **插图存档（1.24.19）**：`NovelSource` 仍提供原有正文字符坐标，插图按坐标单独记录。`NovelPagerLayout` 在显示坐标中加入占位块；对外保存时换回正文字符坐标；位置落在图上时再保存一个章内图序号。纯图页并入相邻文字章，不重排旧的文字章号。恢复时校验图序号及其正文偏移，不匹配或旧记录没有图序号时回退到正文字符定位。

- **字体与粗细（1.24.19）**：使用手机的系统字体，预览和正文共用 `NovelTypography.apply`；正文绘制和行宽测量共用 `textPaint`。确认应用时重建章节排版缓存，从当前正文或插图锚点重排，而不是沿用旧页码。字体与粗细是独立于 PDF、漫画的小说偏好，并随「恢复默认设置」重置。

- **排版与大图（1.24.20）**：排版面板在当前页预览草稿，用打开面板前的阅读锚点重排；应用才持久化。导入字体用后台验证，Android 10+ 配系统衬线回退。大图在独立窗口处理缩放，解码有尺寸上限，不把手势交给正文。
- **字符边界（1.24.20）**：正文按补充平面字符和常见组合序列折行，保留 UTF-16 偏移以兼容原有存档。EPUB 命名及数字实体只解码一次；不把原始正文统一正则替换成另一种 Unicode 形式。

### 3.5 外部文件与阅读记录

- PDF 和漫画：`PdfActivity.openFromUri` 在后台通过 `LocalDocuments.path` 解析候选本地路径。支持的原件可读时沿用规范化路径；否则由 `Util.copyToCache` 读取内容流。只有缓存副本由阅读页负责清理，原件不属于这一清理链。
- 小说：可读的 `file://` 原件直接交给 `novel-load`；需要复制的内容流由 `novel-copy` 处理。`NovelActivity.bindBook` 恢复位置并成功加载后才写「最近」，`NovelView.pushRecent` 拒绝临时路径。书架、搜索和系统选择器的点击本身不写小说历史。
- `Prefs.isTransientPath` 同时检查文件名与应用私有缓存目录。外部书库里同名的原件仍可收藏、备份和接卷。外部小说使用临时副本时，重建页面会重新解析原 URI，退出阅读时再清理临时副本。

---

## 4. 跨语言边界

### 4.1 panic 必须被拦住

`Cargo.toml` 是 `panic = "unwind"`，**每个 JNI 入口都包 `catch_unwind`**。
原因：native 侧任何 panic 若走 `abort`，Java 的 `catch (Throwable)` 在另一个世界，拦不住，
表现是「打开某本畸形 PDF，阅读器直接消失」。

- 渲染类入口 panic → 返回 `-7`（`RustBridge.RENDER_ERR_PANIC`），Java 记进 `failedPages`
- 打开类 panic → 记 `ERR_PANIC=3`，上层报「解析出错」而不是「文件损坏」

**可验证**：`MoreView` → 关于 → 阅读引擎 → 「自检」按钮，第二行就是 panic 拦截结果。
这是「修好了也看不出来」的能力，所以留了主动触发入口。

### 4.2 位图拷贝的字节序

`PremulRgba8` 是 `#[repr(C)] { r, g, b, a }`，Android `ARGB_8888` 的内存布局**也是 R,G,B,A**。
所以 `blit_to_bitmap` 的快路径可以直接 `memcpy`，不需要逐像素重排。
`rust/tests/blit_test.rs` 的 `fast_path_bytes_are_rgba_order` 锁住了这个前提——
若 vello 改了字段顺序，那条测试会红。

### 4.3 页尺寸的精度

**页比例不走 int 截断。** `nativePageSize` 仍把 `f32` 截断成 `int` 再打包，但它现在
**在 Java 侧已经没有消费者**（全库 grep `.pageSize(` 零命中）。

页比例走 `nativeAllPageRatios`：在 native 侧用 `f32` 一次算完 `h / w`，以 `float[]`
直传，全链路不下采样。原来那条路是「取 int 尺寸再在 Java 相除」，
595.276×841.89 被截成 595×841，比率 1.414381 → 1.413445（0.07%）——
单页无感，3000 页的纵向列表累积下来会让「滚到最后」的总高度差出好几页。

`int` 那条只在**老 `.so` 没有新符号**的升级过渡期当回退用（见
`PdfEngine.RustEngine.openRust`：`nativeAllPageRatios` 返回 ≤0 才退回
`nativeAllPageSizes`）。1.14.11（L7）修复，`CHANGELOG` 的 L7 行有原始数据。

---

## 5. 偏好存储

### 5.1 两类键

| 类型 | 例子 | 特点 |
|---|---|---|
| 全局 | `dark` / `vertical` / `auto_crop` / `seen_at` / `novel_text_size` | 一个键一个值 |
| 按书 | `pg2_<hash>`、`read_<hash>`、`nch_<hash>`、`nbk_<hash>`、`pgpath_<hash>` | `keyOf(path)` 取路径 SHA-256 的前 8 字节，以 16 位十六进制表示。 |

| 键前缀 | 内容 |
| --- | --- |
| `pg2_` | 页号、总页数和页内比例。小说按章内屏计算。 |
| `nch_`、`nbk_` | 小说章号、正文字符、插图位置及完成状态等。跨进程恢复优先使用持久记录。 |
| `read_`、`ot_`、`rt_` | 打开标记、打开时间和累计阅读秒数。仅打开过的书也能保留记录。 |
| `vert_`、`comicrtl_`、`br_` | 单书阅读方向、漫画左右翻页方向与亮度。 |
| `pgpath_` | 记录对应的原路径，用于备份、重新关联及核对文件是否仍存在。 |

### 5.2 路径恢复、清理和备份

**路径恢复**。旧索引 `pgidx` 只保留 500 条路径。1.24.69 起，新记录分别写入 `pgpath_<hash>`。读取时合并两种索引，扫描和导出时从书库、扫描快照与首页固定项中按路径哈希匹配旧记录。导出会同时核对最近与收藏，无法定位的条目通过 `unresolvedRecords` 提示用户。

**手动清理**。入口为「更多 → 高级与维护 → 清理已删除书的记录」。`Prefs.pruneOrphanDocKeys` 跳过最近、收藏和固定项。只有权限可用、父目录可列举、列表中不存在该文件且再次确认文件缺失时，才将其列入清理范围。原路径缺失、目录不可访问或扫描期间进度版本变化时保留记录。

**备份往返**。备份格式为 v4。JSON 文件上限为 8 MiB，每个书籍列表上限为 50,000 条。预览和导入共用合并逻辑，先按路径去重，取较远的进度并分别保留较大的阅读时长和打开时间。导入时同步写入路径，即使只有历史标记也能再次导出。`BackupFormat.writeResult` 在输出流成功关闭后才报告导出成功。

### 5.3 「新」角标与书架缓存

自 1.24.58 起，本地条目在内容修改或文件状态变更晚于 `seen_at` 时可以标「新」，因此保留原修改时间的
副本也能识别。首次安装初始化基线，升级保留旧值。成功打开的书籍用 `read_<hash>`
移除角标。视频用 `opened_<hash>` 记录打开时间，从 30 条最近列表自动淘汰时仍保留。授权目录还能通过前后两次列表识别新增项，
包括提供方只返回旧修改时间或未提供时间的文件。

PDF、漫画、小说扫描快照分别存 `scan_cache.txt`、`scan_cache_comic.txt`、
`scan_cache_novel.txt`。当前 `ScanCache.VERSION` 为 5，读取时核对版本和书架类型。失效后重新扫描，阅读记录和设置独立保留。

图片文件夹按直属图片的合计字节数排序。扫描及重新统计时由 `ImageFolder` 更新缓存，书架和接卷共用这一计算规则。

**收藏（1.24.19）**：`Prefs` 用 `fav_pdf`、`fav_comic`、`fav_novel` 分别保存书籍的绝对路径，与最近记录、扫描快照分开；三个键都不在恢复默认设置的白名单内。备份 v3 分书架导出收藏及可选插图序号，导入时合并路径集合，兼容 v1 / v2，不复制原书；换机后可选本地目录扫描同名候选，按用户确认将旧路径记录合并至新路径。`ShelfSwipeOrder` 管理五个实际页面：最近三页、收藏、书库；`RecentShelfChrome` 的阅读状态筛选只在最近三页显示。三个书架先排除找不到的文件再计算最近的筛选条数，不修改底层路径或进度记录；最近列表保留阅读器写入的先后顺序，不经过书库或收藏的排序器。`MissingShelfGroup` 只供收藏使用。

**书库目录（1.24.31）**：`ComicView` 和 `NovelView` 共用 `PdfGrouping.computeShelfLibRoot`。
当所有条目都直接位于同一个目录时，以该目录的上一级为库根，保留真实的文件夹入口；
直接放在内部存储根目录的书籍仍直接显示。图片漫画目录作为书籍条目参与分组，
不会展开为单张图片。PDF 继续使用 `computeLibRoot`，不受此规则影响。

**小说书库排序（1.24.32）**：`Prefs` 保留 `novel_sort` 原编号（0 名称、1 修改时间），新增 2 表示按扩展名排序。`NovelSort` 实现比较器。不区分扩展名大小写，同格式用 `Util.naturalCompare` 排文件名；不读文件内容。书库文件列表和 `LibrarySearch` 共享比较器，排序改变时搜索索引按新方式重建。文件夹不参与此项排序，「最近」仍按打开顺序；选择格式时收藏按名称显示。

### 5.4 视频播放与关联

**文件选择与播放**。`MainActivity.handlePickedVideo` 在后台读取名称和 MIME 类型。`VideoPlayback` 为 MP4、M4V、3GP 和 WebM 优先尝试系统 `MediaPlayer`，必要时回退到 LibVLC。关闭自动播放时，LibVLC 等用户点播放后才启动。`VideoActivity` 按播放状态尝试补取封面，旋转后依照相邻集与可选轨道重建控件。

**恢复顺序**。`VideoBackup.linkAll` 按备份中的记录顺序处理选中的视频。`VideoHistory.RestoreBatch` 保留现有最近列表顺序和本机有效进度，将新增记录追加到末尾。目录匹配每批最多核对 50 条。最近列表已满、无法取得授权或持久记录已变动时，未成功的条目继续留在待关联列表中。

**视频缩略图（1.24.35）**：`VideoThumbnails` 通过后台队列向文档提供者请求预览，失败再用 `MediaMetadataRetriever` 取帧；另外从已在播放器显示的画面用 `PixelCopy` 补齐。缓存按文档标识及修改时间索引，内存限制 8 MiB、磁盘最多 240 张；行复用后不接受上一条目的异步结果。`VideoPrefs` 和观看记录分开，重置只清除显示和播放偏好，目录授权和进度保留。

**扫描范围（1.24.36）**：前三个书库用 `Prefs` 中各自的扫描根；无自定义路径时由 `Util.sharedStorageRoots` 枚举可访问的共享存储卷。`PdfGrouping.scanDisplayRoot` 以实际扫描范围为分组基准，不因只有一个文件夹就折叠层级。视频默认使用相同文件遍历器和自己的格式筛选，按目录建立后台快照；选定 `ACTION_OPEN_DOCUMENT_TREE` 后改用该树的文档 URI，逐层读取，不查询其他目录。范围切换使旧快照失效，不修改阅读或观看记录。前三类磁盘缓存升为 v5，以重扫更深层级和新发现的共享卷。

**观看状态**。视频最近页按「在看 / 看完 / 全部记录」筛选，同一份有序快照决定显示顺序和续播目标。播放完成后保存 `finished`。重新播放并产生有效位置后，保存时归回「在看」。导出时本机重看进度优先于待关联记录中的旧完成标记。

**视频控件与元数据（1.24.38）**：`VideoActivity` 在画面上叠加和阅读页配色一致的工具栏；锁定时仅保留解锁入口。两种播放器各自调整速率，系统播放器只在播放或开始播放时设置非零倍速（否则会意外启动）。亮度仅覆盖当前窗口。书库用扫描元数据，视频历史和漫画图片合计走后台 `FileMetadata`；文档大小未知不假报为零。

**视频库屏蔽与 GIF 预览（1.24.39）**：本地视频目录按规范路径做边界匹配，已授权目录按本地路径或提供者文档 ID 判断；屏蔽在扫描/列目录时生效，规则不触碰访问授权和观看历史。`ReaderImageViewer` 在 Android 9+ 使用系统动画 Drawable，7–8 回退为静态帧。漫画从索引映射到原始条目，EPUB 从插图资源中读取；Rust PDF 引擎仅读取 EmbeddedFiles 名称树和当前页 FileAttachment 批注，支持无过滤或单一 FlateDecode 的 GIF 附件，限制解压输出，不运行 PDF 动作。

**视频库搜索与备份（1.24.40）**：全局扫描复用文件夹快照；指定目录时按授权树建立有限的搜索索引。`VideoDirectory` 同时提供目录条目及相邻视频。备份 v4 携带独立的 `video` 字段，旧版本阅读记录仍可导入；导入的视频位置仅作为提示，不会用于打开 URI，须经用户选择并确认后恢复。

**视频画面手势（1.24.41）**：`VideoSwipeControls` 只处理画面容器收到的触摸。起点决定亮度或音量，越过触摸阈值且以纵向为主才开始调节；多指、取消事件和播放锁定不触发调节。亮度沿用播放窗口覆盖值，音量用 `AudioManager.STREAM_MUSIC`，不修改铃声。

**视频加载与横屏（1.24.42）**：`VideoPlayback` 在串行工作线程上打开本地描述符、控制并释放解码器。常见容器先用系统 `MediaPlayer.prepareAsync()`；该路径超时、失败、或发现内嵌字幕时改用 LibVLC。`VideoActivity` 等待画面 Surface 就绪，向 LibVLC 传递单个原始 Surface（字幕由引擎合成），不把停止解码绑到 UI 的 Surface 销毁回调；取消后丢弃过期事件，加载超时提示可返回或重试。横屏为默认方向，使用独立单行底栏。`VideoSwipeControls` 越过阈值后锁定方向，横向只做预览并在单指松手时提交一次跳转；纵向仍以起点左右决定亮度或媒体音量。

**库页导航与视频预览（1.24.43）**：`ShelfFolderBar` 提供统一的一级返回与只读路径。返回父目录时清空当前目录关键词并按子目录标识恢复位置；库根层返回只清除搜索（如果有搜索）。搜索自动使用当前板块及所在目录，不再提供跨书架切换。`VideoThumbnails` 在可见目录中后台查找可取帧的视频，复用视频预览缓存并限制查询次数；刷新、换目录和屏蔽时失效。`VideoSwipeControls` 按系统双击时间和距离阈值仲裁点按，避免把双击同时作为单击处理。

**同目录连播**。`VideoActivity.findNeighbors()` 复用视频库当前排序。到达目录末尾或关闭自动连播时停在完成页。界面上的「自动播放」和「同目录连播」分别控制打开文件和播放结束后的行为。

**文件移位（1.24.45）**：显式刷新时，阅读库复用当前板块扫描结果，视频库使用全局快照或授权树，按失效路径和同名候选建议重新定位，不自动改记录。视频可用 `ACTION_OPEN_DOCUMENT_TREE` 授权后在应用内选择原视频；`VideoHistory.move` 同步更新最近与收藏，接回原进度、完成标记和父目录。阅读记录通过 `Prefs.relinkBook` 迁移。

**缩略图、开卷、视频手势与原图导出（1.24.56）**：
- `ThumbQueue` 提供有界 LIFO 去重任务队列，`ThumbLoader` 与 `VideoThumbnails` 共享按可视区优先淘汰旧任务的机制；Rust 端补充 `nativeRenderThumb` 低分辨率直出路径，`ImageFolder.firstImage` 与 `SevenZComicSource` 分别避免全目录排序与整包解压。
- `ImageHeaderProbe` 以纯 Java 解析 PNG / GIF / BMP / WebP / JPEG+EXIF 尺寸与方向，配合 `ComicIndex` 文件夹多线程并行探测及大压缩包按需懒探测（`ensureProbed`），`PdfEngine.SystemEngine` 同样只在开卷时预探测前 4 页宽高比，显著降低大卷打开耗时。
- `FileStatCache` 在后台预热 `File` 长度/修改时间/存在性缓存（45 秒 TTL），供 `ShelfText`、`Ui.bindNewBadge` 与四个书架列表在主线程直接读取。
- `VideoSwipeControls` 新增 `Mode.BOOST` 长按临时倍速手势（默认 `2× / 3×` 持久化于 `VideoPrefs`，长按中左右滑切换档位、松手还原），`VideoActivity` / `VideoPlayback` 新增 4 种画面比例模式（适应 / 铺满裁切 / 16:9 / 拉伸）并同步下发给 LibVLC。
- `ImageExport` 负责将 EPUB 插图、GIF 与漫画原始字节无损保存到相册 `Pictures/本地阅览室`（API 29+ 走 `MediaStore` 零权限写入，API 24–28 回退公共 `Pictures` 目录并触发媒体扫描）；小说彻底移除离线 TTS 模块（`NovelSpeech` / `NovelSpeechText` 与 `TTS_SERVICE` 声明），同时在 `NovelTextView` 补充段落长按复制。

## 6. 卡片化外观（1.24.17）

三个书架的列表行与底部导航都使用暖色圆角卡片，但导航的选中态由按钮自身的 state drawable 管理。

- **列表行**：`HomeView` / `ComicView` / `NovelView` 的「最近」和「全部」都走
  10dp 圆角卡片，内边距 13/10、封面 42×54、书名 14sp 两行、副标题 11sp、
  行间 1dp。参考实现是 `FolderBrowser.BookListAdapter`，改一处记得对齐其余两处。
- **网格不走这套**：漫画/小说的瓦片仍用 `setBackgroundColor` 加自己的间距
  （`gridMode` / `tiles` 分支）。
- 普通书架用 `Glass.navInsetPx` 预留底栏空间。液态玻璃模式由 `WorkspaceView.syncLiquidBottomPadding()` 计算系统底部安全区加上 `max(88dp, 底栏实测高度 + 18dp)`，扣除列表已有的预留量后补到外层 `SwipePager`。创建子页、测量与布局都使用扣除补差后的高度。首页内容栈独立留白。

⚠️ **`setBackgroundColor()` 会把水波一起冲掉**：`Ui.touch()` 返回的是
`RippleDrawable`，再调 `setBackgroundColor` 换掉它，按下就没反馈了。卡片行里
一处都不能留。

### 6.1 共用阅读底栏与空态刷新

- PDF、漫画和小说共用 `reader_bottom_bar.xml` 与 `ReaderBottomBar`；各 Activity 绑定具体动作。`ReaderChromeLock` 只控制工具栏与状态栏，不吞正文手势。主界面导航独立于阅读底栏。
- PDF 页码提示随实际阅读底栏高度让位。三个阅读器的底栏通过系统 insets 给手势区域留空间，不手工假设导航栏高度。
- `ComicView.rebuild` 重建数据后先通知列表和网格的适配器，再切换可见性或焦点。取消最后一本收藏、过滤至零条、刷新至空目录都是正常路径，不能漏掉通知。

## 7. 文件夹封面（1.22.0）

首页「全部」与漫画「全部」的文件夹条目，封面是一个自绘的**微缩拼贴**
（[`FolderThumb`](../app/src/com/rita/pdftool/FolderThumb.java)）：主图铺满、
右上两张小图、左下文件夹徽章。

两条实现约定：

- **它继承 `ImageView`**，因为两个页面的封面槽位原本就是 `ImageView`（还带
  `setScaleType / setImageResource / setColorFilter`）。继承后**文件条目分支零改动**，
  文件夹分支只调 `setGroup()`；内部用 `collageMode` 分流，非拼贴模式走
  `super.onDraw()` 把封面交回父类。
- **不要跟位图绘制共用 `Paint`**：小图的深色描边曾和 `drawBitmap` 共用一个
  `Paint`，`setColor(0x33000000)` 之后所有位图都带上半透明黑（真机表现为
  「主图变成一块浅色」）。描边用独立的 `shadePaint`，位图前再 `resetDrawPaint()`。

---

## 8. 构建流水线

```
build.sh app
 ├─[1/8] 清理
 ├─[2/8] Rust 编译（cargo --locked，NDK clang 直连，max-page-size=16384）
 ├─[2b] UnRAR 编译（max-page-size=16384）
 ├─[3/8] aapt2 compile 资源
 ├─[4/8] aapt2 link + 生成 R.java
 ├─[5/8] 六套桌面测试 + Python 构建、界面与图标检查 + API 和版本检查 + 五套 Rust 测试
 ├─[6/8] javac --release 8
 ├─[7/8] Android lint --check NewApi（资源层）
 └─[8/8] d8 + .so ELF 对齐检查 + STORED + zipalign -P 16 + 签名
```

**失败即停止（1.24.46）**：Rust 构建、测试与 UnRAR 编译的失败不会被日志管道吞掉；本轮未构建的 Rust 库不再从旧目录捡回。所有待打包 `.so` 均经 `tools/check_native_alignment.py` 检查 ELF LOAD 段 16 KB 对齐，包括增量复用的 UnRAR 库；APK 另走 16 KB ZIP 对齐。`tools/test_build_safety.py` 覆盖失败传播和 ELF 校验。

**手机隔离回归**：`python -B tools/device_regression/run.py --serial <设备>` 使用新构建 APK 的类和原生库，在 shell 独立进程内测试引擎生命周期、目录、EPUB 与备份，不安装 APK、不读取应用私有记录。该脚本不同于已安装应用的 UI 回归。当前实测手机内存页为 4 KB；静态对齐通过不替代 16 KB 内核设备测试。

### 8.1 Android API 兼容性检查

| 检查工具 | 检查范围 | 注意事项 |
|---|---|---|
| `lint --check NewApi` | **res/ 与 AndroidManifest** | 本工程不是 Gradle 项目，lint 在独立描述符模式下**不分析 Java 源码**（实测 `.java:` 命中 0）。它的「0 条」只代表资源层干净 |
| `tools/check_api_level.py` | **Java 源码** | 读 SDK 自带的 `api-versions.xml` 判定；javac 的 `--release 8` 只管 JDK 版本，不管 Android API 级别 |
| `tools/check_bytecode_api.py` | 编译后的 Java 字节码 | 检查目标 API 24 下不可用的方法引用等问题。 |

### 8.2 签名

口令走 `SIGN_PASS` 环境变量；`debug.keystore` **不入库**（`.gitignore`），
但文件仍在本机 `app/debug.keystore` —— 已装设备的覆盖升级路径不受影响。

⚠️ 历史泄露未消除：旧密钥还在 git 历史里。要彻底解决得换新 key 并接受一次卸载重装。

---

## 9. 已知取舍（不是 bug，是主动选的）

| 取舍 | 理由 |
|---|---|
| 只有 arm64-v8a | 1.11.0 起砍掉 32 位，体积省一半；`pack.py` 会主动拒绝误塞旧 ABI |
| Java 源码集中于同一包 | 以类名前缀区分阅读器、书架和视频等职责。 |
| PDF 正文搜索需要 Android 15 及以上 | `PdfTextSearch` 使用单独的 `PdfRenderer` 逐页查询文字层，扫描图片需要另行识别文字。 |
| PDF 大纲只跳本文件目标 | 支持显式数组、`/A /D`、命名目标、旧式 `/Dests` 和嵌套名称树；有环、超出遍历预算或无法解析的目标显示无页码，不执行远程跳转 |
| 小说只认 `.txt` / `.epub` | 主人 1.23.0 明确指定「基本就这两个，没有的后面再加」。`NovelSource.NOVEL_EXT` 是唯一真源，加格式只要动那一处（`Util.isNovelName` 是转发）。**别顺手把 `.md` / `.html` 塞进去**——它们不是同一类排版问题 |
| EPUB 不还原原书版式 | 支持正文中的包内位图，仍不渲染远程图片、SVG 矢量图、CSS 背景及其他原书样式；不支持 DRM |
| 小说独立排版 | `NovelTextView` 处理文本、插图与字号变化，PDF 和漫画由 `PdfView` 绘制位图。 |
| 小说边缘点击翻页保留，PDF 侧没有 | PDF 从 1.8.9 起只有中间矩形切栏（避免误触缩放后翻页）；小说是**文字**，没有缩放，边缘点击/甩动/拖动三种都通，全走 `NovelTextView.Listener` |
| 小说目录单独排除 | 在小说书库长按目录可以排除，进入「更多 → 书库与扫描 → 小说排除文件夹」恢复。 |
| 旧版章内进度仅能近似恢复 | 旧记录缺少字符锚点时，换字号后按屏号与比例估算。 |
| 无障碍只有最小集 | 阅读器是单个自绘 View。现在有「声明可聚焦 / 播报『第 X 页，共 Y 页』/ 上一页下一页滚动动作 / 翻页后主动播报」（`PdfView` 的 `onInitializeAccessibilityNodeInfo` + `performAccessibilityAction`）。**每页正文对 TalkBack 仍不可读**——那需要把文本抽取暴露成虚拟节点，是另一个量级的工程 |
| 自动阅读面板在两个 Activity 各写一份（1.24.16） | `NovelActivity` 与 `PdfActivity` 是两条独立的界面栈，面板只是 20 行的 `AlertDialog` 拼装，抽公共类反而要多传「当前是滚还是翻」「定时器挂谁身上」这些只有各自知道的东西。**两边的语义必须一致**：四档标签、定时选项、按钮文案、点屏幕即停、定时器撤销点。改一处记得同步另一处——不一致比重复更贵 |
| 悬浮底栏按预设切换 | 纸感经典和液态玻璃使用不同的底栏布局。核对两类预设的留白、点击范围和明暗外观。 |
| 网格瓦片不套卡片样式（1.24.17） | 卡片语义是「一条横向的、有明确边界的长方形」。格子里封面铺满、条目高度随列数变，套 10dp 圆角反而会把封面自己切成圆角、并让相邻格子之间的留白忽大忽小。所以 `gridMode` / `tiles` 分支保留 `setBackgroundColor` 和原有间距，**只让列表行卡片化**。想统一观感要改的是间距与封面裁切，不是给格子加圆角 |

---

## 10. 改代码时的检查清单

- [ ] 碰了 `PdfView` → 确认没破坏「同一引擎同一线程」
- [ ] 碰了手势层（`PdfView` / `PdfGestures`）→ 真机跑 `bash tools/device_selftest.sh`，**必须 8 / 8**；
      横向翻页与放大平移它覆盖不到，再照 `tools/device_gesture_test.sh` 里的人工清单过一遍
- [ ] 碰了自动滚动（`AutoScroller`）→ 跑 `tools/run_tests.sh` 的 `AutoScrollTest`（30 条）；
      **别只调真机手感** —— 时间轴的边界（离开 1.5s、单帧 40ms 封顶）在真机上看不出来
- [ ] 碰了自动阅读的**界面层**（`NovelActivity.showAutoControls` / `PdfActivity.showAutoControls`，
      或任一处 `onCenterTap`）→ 两处必须同步，且逐个走一遍停下来的四条路：
      面板「暂停」、点屏幕中间、读到末尾、`onPause`。**定时器 `autoSleepStop`
      在四条路上都要被 `removeCallbacks`**，漏一条就会在已经停下的页面上弹出
      「定时结束，已停止自动阅读」。**判据**：设 1 分钟定时 → 开跑 → 20 秒后
      用该路径停掉 → 再等 45 秒 → 画面两帧必须一致、且没有那条提示
- [ ] 搬了类/方法 → 检查 `next_volume_test` 里的**源码断言**是否绑死在旧文件名上（1.14.20 / 1.14.22 各踩一次）
- [ ] 碰了小说数据层（`NovelSource` / `TxtNovelSource` / `EpubNovelSource`）或分页器
      （`NovelPagerLayout`）→ 跑 `bash tools/novel_test/run.sh`。
      **这四个类不许引 `android.*`**——`run.sh` 的 javac 刻意不挂 `android.jar`，
      往里塞一个 `Log.d` 就会当场编译失败。这是护栏，不是巧合
- [ ] 碰了分页算法 → 最硬的判据是**「把所有屏拼回去逐字等于原文」**；
      别只翻几页看顺不顺眼，避头尾禁则的错位要逐页读才看得出来
- [ ] 加页签 → `MainActivity` 的 `TAB_TITLE` / `TAB_ICON` **必须同长同序**，
      `createPage` 加一支，且**「更多」恒等于最后一页**（`moreTab()`）；
      `switchTo` 里写死的页号一并检查（1.23.0 加「小说」就踩到「更多跑到中间」）
- [ ] 碰了 JNI 入口 → 新入口也要包 `catch_unwind`
- [ ] 加了颜色 → 走 `Palette`，不要 `getColor(R.color.x)`
- [ ] 加了 Android API 调用 → 跑 `python tools/check_api_level.py`
- [ ] 新增按书偏好时，核对路径索引、清理范围和备份往返测试。
- [ ] 加了新偏好键（任何类型）→ 在 `ResetDefaultsTest` 里分类登记：
      用户数据进 `DATA_PREFIXES` / `DATA_KEYS`，设置项进 `Prefs.PREF_KEYS`。
      这个测试拿 `Prefs.java` 源码扫键，漏登记会让构建当场红。
      ⚠️ 它扫的是**字面量**：像 `K_NOVEL_CH = "nch_"` 这种「常量 + `_` 拼接」的键
      扫不到，得手工按前缀登记（1.23.0 的 `nch_` 就是这种情况）
- [ ] 存了「跨进程/跨重建」的状态 → 落 `Prefs`，**别只塞 Bundle**。
      Bundle 只在「进程被系统回收后重建」时有效，从书架返回再进拿到的是 null
      （1.23.0 的章号就栽在这里：读到第二章，杀进程重开永远回第一章）
- [ ] 自绘 View 里共用了 `Paint` → 给位图绘制单独一个 `Paint` 或在画之前复位，
      否则前一处 `setColor` 会把后一处 `drawBitmap` 一起糊掉
- [ ] 改了 `PdfEngine.open` 的调用形态 → `DocSwitchStateTest` 的 #2 断言要跟着改
- [ ] 修改书架列表或底栏后，检查 `Ui.touch` 的按压反馈。分别使用手势导航和三键导航，放大字体后滚到底，核对最后一条能完整显示并点击。
- [ ] 碰了主界面返回键 → 页面内部先消费（`handlePageBack`：多选 / 文件夹 / 搜索 / 子页），
      根层必须走「连按两次」再 finish。**不要**在 `MainActivity` 末尾直接
      `super.onBackPressed()` —— 那是 1.24.15 之前的老写法，会让任务根直接结束、回到桌面
- [ ] 增加 Java 类、JNI 入口或调整引擎时，更新 §1 的结构图和 §2 的职责表，同时检查 `RustBridge.java` 与各 Rust 模块的导出函数。
- [ ] 跑 `bash build.sh app`（八步全绿再提交）
