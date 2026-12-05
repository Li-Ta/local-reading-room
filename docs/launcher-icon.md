# 启动图标

## v1.24.53 · 松绿精装书

暖纸底 `#F4EFE3` 呼应应用内默认外观。封面 `#326653` 左侧是深绿书脊 `#1F493D`，下方露出米色书页 `#E9DFC3` 和铜色书签 `#DE9A65`。拱窗的两格留空，在桌面主题重着色后仍可分辨。

标志整体倾斜 11°，完整轮廓位于 108 dp 画布中央的 66 dp 安全圆内。安卓桌面给背景和前景施加遮罩。Android 7.x 使用五档 PNG，Android 8+ 使用矢量自适应图标，Android 13+ 可读取主题单色层。矢量和 PNG 由同一组路径生成。圆形、圆角和水滴预览用于核对裁切，真机的外形随桌面主题而定。[Android 自适应图标规范](https://developer.android.com/develop/ui/compose/system/icon_design_adaptive)

```bash
python -B tools/make_adaptive_icon.py --preview
python -B tools/make_icons.py
python -B tools/test_launcher_icon.py

bash build.sh app
adb -s <设备序列号> install -r app/build/final.apk
python -B tools/check_launcher_on_device.py --serial <设备序列号>
```

默认预览目录为 `build/launcher-icon/`。安装包为 `dist/本地阅览室-v1.24.53.apk`。

- 10 项图标测试通过，覆盖安全区、拱窗留空、单色轮廓、五档 PNG 和版本资源。完整构建及签名验证通过。
- 小米 2211133C 覆盖安装 v1.24.53，15 项 Android 图标资源检查通过。实机桌面显示暖纸底、松绿封面和铜色书签，点图标可正常打开应用。
- 本地验收目录为 `build/release-1.24.53/launcher/`。其中 `device/launcher-home-icon.png` 为实机桌面截图裁切，`device/android-themed.png` 为手机绘制的单色预览。

## v1.24.46 · 林间书页（历史记录）

2026-11-24 主分支开发版。替换原橙色文档/书签图标，不改应用包名、版本号、业务代码、阅读偏好或授权。

### 视觉

- 深松绿背景 `#174E40`，呼应默认“林间工作室”，但不随应用内预设频繁改变桌面身份。
- 浅鼠尾草左页 `#C1DBCF` + 雾白右页 `#F7FAF6`，保留打开书本的简单轮廓。
- 右页内的播放符号是透明镂空，不是画一块背景色；系统为单色图标重新着色后仍然清楚。
- 去掉渐变、阴影、书签和细文字线，24/32/48 px 缩略预览仍可辨认。

### Android 资源

| 系统 | 资源 |
| --- | --- |
| Android 7.x | `mipmap-mdpi` 到 `mipmap-xxxhdpi` 的 48/72/96/144/192 px PNG |
| Android 8+ | `mipmap-anydpi-v26/ic_launcher.xml` 引用完整背景和透明前景矢量 |
| Android 13+ | `mipmap-anydpi-v33/ic_launcher.xml` 增加同一几何的 monochrome 图层 |

自适应画布为 108 dp，标志全部位于中心直径 66 dp 安全圆内。完整前景不预先加圆角遮罩；外形由桌面系统决定。预览使用约 72 dp 可见范围，圆形、圆角及水滴仅为形状模拟，不代表穷尽所有厂商桌面。

路径以 `tools/make_adaptive_icon.py` 为唯一来源，XML、PNG 与预览共用一份 M/L/Q/C/Z 几何，避免之前的双份绘制逻辑产生偏差。

### 检查结果

- 10 项桌面图标测试：XML 可再生成、一致尺寸、安全圆、真正透明的播放符号/书脊、单色同形、5 档 PNG 逐像素一致、API 26/33 资源分层、透明边角、Manifest 入口不变。
- 这套测试已接入 `tools/run_tests.sh`。6 套既有桌面测试、39 项 Rust 测试、构建安全和 UI 契约测试、API 检查与 Android lint 全部通过。
- 在连接的小米 2211133C（API 37）覆盖安装；12 项 Android 实际资源渲染检查通过，验证新背景、左右页颜色、系统遮罩、透明播放符号及 monochrome 图层。
- 系统资源读取测试运行于隔离 shell 进程，只加载已安装 APK 的公共图标资源，不读取应用私有数据、不改变桌面布局；测试临时设备目录在 finally 中清理。
- 应用启动正常，界面仍有 10 条最近记录。本次不切换用户正在使用的 UI 预设。
- `AndroidManifest.xml` 和所有原生库在新旧 APK 中逐字节一致；移除旧图标渐变子资源导致资源 ID 重排，DEX 中引用这些 ID 的常量/指令长度随之重新编译。不能仅用 DEX 哈希判断图标改动是否改变了业务功能。

### 图标开发版验收快照（1.24.46）

- 图标验收时的开发 APK：`app/build/final.apk`，61,259,141 字节；该路径随后被 v1.24.47 的构建覆盖。
- SHA-256：`7b96201545ed6d357dae80638e0b21281141e04d8f0701b9a232dee9c79c2a9d`，与当时手机安装的 APK 一致。
- 1024 px 导出：`build/icon-redesign/personal-toolbox-icon-1024.png`。
- 形状/尺寸预览、Android 渲染 PNG、构建日志和设备检查日志保留在 `build/icon-redesign/`。
- 开发版验收时版本为 1.24.46（158）；图标源码资源、生成器、检查脚本和文档同步到 GitHub `main`。`dist` 正式包未覆盖，不上传 APK/签名文件，不创建新的 APK Release。
- 构建后的可重建缓存与测试编译中间文件再次清理：删除 1,979 个文件、约 1.35 GB，668 个保留文件哈希校验不变。`app/res/` 图标属于源码资源，不属于缓存。

### 上传前复查与清理

- 本轮重新执行 10 项图标测试、9 项 UI 契约测试和 9 项构建安全测试，全部通过；另外核对原生库对齐、版本一致性、脚本语法、文档链接及提交差异。
- 完整构建/39 项 Rust 测试与手机 12 项图标渲染检查是上轮构建验收结果，本轮没有重新构建大型缓存或操作手机。
- 删除对比用的 `pre-icon.apk` 和 3 份已完成分析的诊断文件，共 61,285,524 字节（58.45 MiB）；这是本轮新增清理量，不重复计算上轮清理的约 1.35 GB。
- 对其他 670 个保留文件做前后哈希校验，全部一致。最新 APK、正式包、密钥和图标预览均保留；清理清单与验证日志存于本地 `build/maintenance-icon-20261124/`。
- `app/res/` 中三份矢量图层和五档 PNG 是必须提交的资源，不能按缓存清理。详见 [项目维护说明](maintenance.md)。

## 官方依据

- [AOSP 自适应图标遮罩与安全区](https://source.android.com/docs/core/display/adaptive-icons)
- [VectorDrawable 路径和兼容性](https://developer.android.com/develop/ui/views/graphics/vector-drawable-resources)
