//! PDF工具箱 核心引擎（Rust + hayro）
//!
//! ## 设计：原生句柄
//! Java 侧只持有一个 `long`，真正的 `Pdf` + `RenderCache` 活在 native 堆上。
//! 好处：100MB 文件只读一次/解析一次，不跨 FFI 拷贝，缓存跨页复用，不占 Java 堆。
//!
//! ## 线程约定（重要）
//! `Doc` 内的 `RenderCache` 含 `Rc`，**不是 Send**。
//! 同一句柄的 `nativeRenderToBitmap` 必须在**同一线程**调用。
//! Java 侧用单一渲染线程满足这个约束。

use std::os::raw::c_void;

use hayro::hayro_interpret::util::TransformExt;
use hayro::hayro_interpret::InterpreterSettings;
use hayro::hayro_syntax::Pdf;
use hayro::kurbo::Affine;
use hayro::vello_cpu::color::palette::css::WHITE;
use hayro::vello_cpu::{Pixmap, RasterizerSettings, RenderContext, Resources, TargetInit};
use hayro::{render_into, RenderCache, RenderSettings};

use jni::objects::{JClass, JObject, JString};
use jni::sys::{jint, jlong, jstring};
use jni::JNIEnv;

// ============================================================
//  最近一次打开失败的原因
// ============================================================

/// 没有错误
const ERR_NONE: jint = 0;
/// 需要密码（加密 PDF，或密码不对）
const ERR_NEED_PASSWORD: jint = 1;
/// 文件损坏 / 根本不是合法 PDF
const ERR_INVALID_PDF: jint = 2;

thread_local! {
    /// 打开失败的原因。
    ///
    /// <p>为什么用 thread_local 而不是全局变量：Java 侧可能在多个线程
    /// （缩略图池、总览引擎）同时 open，全局变量会互相踩。
    /// 而 `nativeOpen` 和随后的 `nativeLastError` 一定在同一条线程上
    /// （Java 侧是同步调用），所以线程内就够了。
    static LAST_ERROR: std::cell::Cell<jint> = const { std::cell::Cell::new(ERR_NONE) };
}

/// 最近一次 `nativeOpen` 失败的原因：0=无 1=需要密码 2=文件无效
///
/// 用法：`nativeOpen(path, pw)` 返回 0 之后**立刻**调本方法，
/// 据此决定「弹密码框重试」还是「报文件损坏」。
#[allow(non_snake_case)] // 与 Java_ 符号一一对应，故意保留驼峰
fn nativeLastError_impl(
    _env: JNIEnv,
    _cls: JClass,
) -> jint {
    LAST_ERROR.with(|c| c.get())
}

/// 把错误码清成「无」（1.9.8）。
///
/// Java 侧在「根本不会调 native」的早退路径上（如文件不存在）需要显式清掉它，
/// 否则 `nativeLastError()` 读到的是**上一次**调用的残留 ——
/// 上一次若是加密 PDF，就会把「文件不存在」误报成「需要密码」。
#[allow(non_snake_case)] // 与 Java_ 符号一一对应，故意保留驼峰
fn nativeClearLastError_impl(
    _env: JNIEnv,
    _cls: JClass,
) {
    LAST_ERROR.with(|c| c.set(ERR_NONE));
}

// ============================================================
//  文档句柄
// ============================================================

static ACTIVE_DOCS: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);

#[no_mangle]
pub extern "system" fn Java_com_rita_pdftool_RustBridge_nativeActiveCount(
    _env: JNIEnv,
    _cls: JClass,
) -> jint {
    ACTIVE_DOCS.load(std::sync::atomic::Ordering::Relaxed) as jint
}

struct Doc {
    /// 页面尺寸在打开时一次性算好，渲染时直接用，省掉重复查询
    sizes: Vec<(f32, f32)>,
    /// 页对象号 -> 页索引映射（按需延迟构建，仅首次读大纲时遍历页树，不拖慢打开与缩略图）
    page_obj_map: Option<std::collections::HashMap<i32, i32>>,
    pdf: &'static Pdf,
    cache: RenderCache<'static>,
    settings: InterpreterSettings,
    /// 可复用渲染上下文与缓冲（单线程持有 Doc，避免每页翻页重复分配 ~10 MB Pixmap）
    render_ctx: Option<(u16, u16, RenderContext)>,
    render_pixmap: Option<Pixmap>,
    render_resources: Resources,
}

impl Doc {
    fn page_count(&self) -> usize {
        self.sizes.len()
    }
}

// ============================================================
//  jnigraphics 绑定
// ============================================================

#[repr(C)]
struct AndroidBitmapInfo {
    width: u32,
    height: u32,
    stride: u32,
    format: i32,
    flags: u32,
}

const ANDROID_BITMAP_FORMAT_RGBA_8888: i32 = 1;

type JObjectRaw = *mut c_void;

extern "C" {
    #[link_name = "AndroidBitmap_getInfo"]
    fn ab_get_info(env: *mut c_void, jbitmap: JObjectRaw, info: *mut AndroidBitmapInfo) -> i32;
    #[link_name = "AndroidBitmap_lockPixels"]
    fn ab_lock_pixels(env: *mut c_void, jbitmap: JObjectRaw, addr: *mut *mut c_void) -> i32;
    #[link_name = "AndroidBitmap_unlockPixels"]
    fn ab_unlock_pixels(env: *mut c_void, jbitmap: JObjectRaw) -> i32;
}

// jnigraphics 必须显式出现在 NEEDED 列表里，否则上面三个符号保持 UND，
// dlopen 时报 "cannot locate symbol AndroidBitmap_getInfo"，System.loadLibrary 直接失败。
#[link(name = "jnigraphics")]
extern "C" {}

// ============================================================
//  容器外壳剥离（踩过大坑，别动）
// ============================================================

/// 零拷贝的 PDF 数据视图：持着 mmap，只对外暴露 `[start..]`。
///
/// # 为什么需要它
///
/// 从网页表单 / 网盘抓下来的 PDF，常被存成带 **multipart 外壳**的文件，
/// 开头长这样（真机实测遇到的例子）：
///
/// ```text
/// --224eab037b815f97fab93a0f54490630fb74802f26533a39586ecfb8db8c
/// Content-Disposition: form-data; name="file"; filename="丽塔.pdf"
/// Content-Type: application/octet-stream
///
/// %PDF-1.4
/// ...（真正的 PDF，整体比原来后移了 174 字节）
/// ```
///
/// 外壳把内容整体推后 N 字节，**但 PDF 内部的 `startxref` 偏移值没跟着改**。
/// 于是 hayro 按偏移去找 xref 表，找到的是一段垃圾数据，只能退化成
/// **全文件扫描重建索引**——2GB 文件实测要 **25.4 秒**（手机上表现为「打不开」，
/// 因为用户等不到）。剥掉外壳后同样的文件 **0.015 秒**，快 1700 倍。
///
/// 注意 hayro 自己会向前扫描找 `%PDF-` 头（`find_version`），所以「能找到头」
/// 不等于「偏移自洽」——必须比对 `startxref` 的实际落点才能判断。
/// 16 MB 以下常规 PDF 读入自有 Vec<u8>（彻底免疫外部截断/卸载存储卷导致的不可捕获 SIGBUS），
/// 超大 PDF 继续走 mmap 按需分页，兼顾内存占用与安全性。
const OWNED_READ_THRESHOLD: u64 = 16 * 1024 * 1024;

enum PdfBacking {
    Owned(Vec<u8>),
    Mmap(memmap2::Mmap),
}

impl PdfBacking {
    fn as_bytes(&self) -> &[u8] {
        match self {
            PdfBacking::Owned(v) => v.as_slice(),
            PdfBacking::Mmap(m) => m.as_ref(),
        }
    }
}

struct PaddedPdf {
    backing: PdfBacking,
    /// 真正的 PDF 数据从这里开始；0 = 不需要剥离
    start: usize,
}

impl AsRef<[u8]> for PaddedPdf {
    fn as_ref(&self) -> &[u8] {
        &self.backing.as_bytes()[self.start..]
    }
}

/// 把一页渲进**恰好 `dst_w × dst_h`** 的 pixmap，复用 Doc 内部的 RenderContext / Resources / Pixmap。
fn render_page_into(doc: &mut Doc, index: usize, dst_w: u16, dst_h: u16, sx: f64, sy: f64) {
    let page = &doc.pdf.pages()[index];
    let ctx = match doc.render_ctx.as_mut() {
        Some((w, h, ctx)) if *w == dst_w && *h == dst_h => {
            ctx.reset();
            ctx
        }
        _ => {
            doc.render_ctx = Some((dst_w, dst_h, RenderContext::new(dst_w, dst_h)));
            &mut doc.render_ctx.as_mut().unwrap().2
        }
    };
    let transform = Affine::scale_non_uniform(sx, sy) * page.initial_transform(true).to_kurbo();
    render_into(
        page,
        &doc.cache,
        &doc.settings,
        &RenderSettings::default(),
        ctx,
        transform,
    );
    ctx.flush();

    let need_alloc = doc
        .render_pixmap
        .as_ref()
        .map_or(true, |pm| pm.width() != ctx.width() || pm.height() != ctx.height());
    if need_alloc {
        doc.render_pixmap = Some(Pixmap::new(ctx.width(), ctx.height()));
    }
    let pixmap = doc.render_pixmap.as_mut().unwrap();
    ctx.render_with(
        pixmap,
        &mut doc.render_resources,
        RasterizerSettings {
            target_init: TargetInit::Clear(WHITE),
            ..Default::default()
        },
    );
}

// ============================================================
//  JNI 接口
// ============================================================

/// 引擎版本探针
#[allow(non_snake_case)] // 与 Java_ 符号一一对应，故意保留驼峰
fn nativeVersion_impl(
    env: JNIEnv,
    _cls: JClass,
) -> jstring {
    // 1.14.10（L6）：版本串不再硬编码——Cargo.toml 一改，这里跟着变。
    // hayro 的版本号也用它自己的 CARGO_PKG_VERSION（在 hayro crate 内编译期展开不了，
    // 所以这里保留手写，但把 pdftool-core 换成编译期常量）。
    const VER: &str = concat!("hayro 0.8 / pdftool-core ", env!("CARGO_PKG_VERSION"));
    match env.new_string(VER) {
        Ok(s) => s.into_raw(),
        Err(_) => std::ptr::null_mut(),
    }
}

/// 链路自检
#[allow(non_snake_case)] // 与 Java_ 符号一一对应，故意保留驼峰
fn nativeAdd_impl(
    _env: JNIEnv,
    _cls: JClass,
    a: jint,
    b: jint,
) -> jint {
    a.wrapping_add(b)
}

/// 打开文档，返回句柄（0 = 失败）
///
/// # 加密 PDF（1.9.2 新增）
/// 第三个参数是密码。**空字符串表示「试一下不加密」**，绝大多数 PDF
/// 都属于这一类（包括那些只设了「权限密码」、内容其实没加密的文件——
/// 空密码照样能打开）。
///
/// hayro 的 README 把加密支持写在「限制」里，但源码里
/// `Pdf::new_with_password(data, password)` 是公开 API 且真的实现了
/// RC4 / AES-128 / AES-256 解密（`hayro-syntax/src/crypto/`）。
/// 之前只调 `Pdf::new()`（内部就是传空密码），所以加密文件必然打不开。
#[allow(non_snake_case)] // 与 Java_ 符号一一对应，故意保留驼峰
fn nativeOpen_impl(
    mut env: JNIEnv,
    _cls: JClass,
    path: JString,
    password: JString,
) -> jlong {
    let p: String = match env.get_string(&path) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };
    // 密码取不到就当空密码试（调用方总是会传，这里只是防御）
    let pw: String = env.get_string(&password).map(|s| s.into()).unwrap_or_default();

    // 用 mmap 而不是 fs::read：100MB 级 PDF 若整个读进堆，
    // 常驻内存会翻倍（实测系统引擎 190MB vs 读进堆 532MB）。
    // mmap 让内核按需分页，页面只是被映射、不占常驻内存。
    //
    // ⚠️ 失败分支必须**清掉 LAST_ERROR**（1.9.8 修）。
    // LAST_ERROR 是 thread_local，跨调用会保留上一次的值：
    // 先打开一个加密 PDF（置 ERR_NEED_PASSWORD），紧接着打开一个被删掉的文件，
    // 这条 return 0 不清错误码，Java 侧就会读到残留的「需要密码」，
    // 对一个普通文件弹出密码框 —— 用户输什么都没用。
    let file = match std::fs::File::open(&p) {
        Ok(f) => f,
        Err(_) => {
            LAST_ERROR.with(|c| c.set(ERR_NONE));
            return 0;
        }
    };
    let file_len = match file.metadata() {
        Ok(m) if m.len() > 0 => m.len(),
        _ => {
            LAST_ERROR.with(|c| c.set(ERR_NONE));
            return 0;
        }
    };
    let backing = if file_len <= OWNED_READ_THRESHOLD {
        match std::fs::read(&p) {
            Ok(bytes) => PdfBacking::Owned(bytes),
            Err(_) => {
                LAST_ERROR.with(|c| c.set(ERR_NONE));
                return 0;
            }
        }
    } else {
        match unsafe { memmap2::Mmap::map(&file) } {
            Ok(m) => PdfBacking::Mmap(m),
            Err(_) => {
                LAST_ERROR.with(|c| c.set(ERR_NONE));
                return 0;
            }
        }
    };

    // 有的文件（从网页/网盘抓的）外面套了一层 multipart 外壳，
    // 得先剥掉再交给 hayro，否则慢上千倍。详见 PaddedPdf 的注释。
    let start = detect_pdf_start(backing.as_bytes());
    let data = std::sync::Arc::new(PaddedPdf { backing, start });
    let pdf = match Pdf::new_with_password(data, &pw) {
        Ok(v) => v,
        Err(e) => {
            // ⚠️ 把「加密/密码错」和「文件坏了」区分开（1.9.2）：
            // 只有前者值得弹密码框让用户重试，后者再问密码纯属骚扰。
            // 记到线程局部里，由 nativeLastError() 取走。
            let code = match e {
                hayro::hayro_syntax::LoadPdfError::Decryption(_) => ERR_NEED_PASSWORD,
                hayro::hayro_syntax::LoadPdfError::Invalid => ERR_INVALID_PDF,
            };
            LAST_ERROR.with(|c| c.set(code));
            return 0;
        }
    };
    LAST_ERROR.with(|c| c.set(ERR_NONE));

    // 一次性把每页尺寸算出来（hayro 内部有缓存，成本很低）
    let sizes: Vec<(f32, f32)> = pdf
        .pages()
        .iter()
        .map(|pg| pg.render_dimensions())
        .collect();

    let leaked: &'static Pdf = Box::leak(Box::new(pdf));
    let doc = Doc {
        sizes,
        page_obj_map: None,
        pdf: leaked,
        cache: RenderCache::new(),
        settings: InterpreterSettings::default(),
        render_ctx: None,
        render_pixmap: None,
        render_resources: Resources::default(),
    };
    ACTIVE_DOCS.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
    Box::into_raw(Box::new(doc)) as jlong
}

/// 关闭文档，释放 native 内存
#[allow(non_snake_case)] // 与 Java_ 符号一一对应，故意保留驼峰
fn nativeClose_impl(
    _env: JNIEnv,
    _cls: JClass,
    handle: jlong,
) {
    if handle == 0 {
        return;
    }
    unsafe {
        let doc = Box::from_raw(handle as *mut Doc);
        let pdf_ptr = doc.pdf as *const Pdf as *mut Pdf;
        drop(doc);
        drop(Box::from_raw(pdf_ptr));
    }
    ACTIVE_DOCS.fetch_sub(1, std::sync::atomic::Ordering::Relaxed);
}

/// 页数；-1 = 句柄无效
#[allow(non_snake_case)] // 与 Java_ 符号一一对应，故意保留驼峰
fn nativePageCount_impl(
    _env: JNIEnv,
    _cls: JClass,
    handle: jlong,
) -> jint {
    if handle == 0 {
        return -1;
    }
    let doc = unsafe { &*(handle as *const Doc) };
    doc.page_count() as jint
}

/// 第 index 页尺寸，打包进 long：高 32 位 = 宽，低 32 位 = 高（都是整数像素）。
/// 0 = 越界或无效。
#[allow(non_snake_case)] // 与 Java_ 符号一一对应，故意保留驼峰
fn nativePageSize_impl(
    _env: JNIEnv,
    _cls: JClass,
    handle: jlong,
    index: jint,
) -> jlong {
    if handle == 0 || index < 0 {
        return 0;
    }
    let doc = unsafe { &*(handle as *const Doc) };
    let i = index as usize;
    if i >= doc.sizes.len() {
        return 0;
    }
    let (w, h) = doc.sizes[i];
    (((w as u32) as jlong) << 32) | ((h as u32) as jlong)
}

/// 一次性取所有页的**长宽比**（高/宽），写入 Java float[]，返回页数；-1 失败。
///
/// <h3>为什么新增这条（1.14.11 / L7）</h3>
/// 原来走 {@link nativeAllPageSizes}：把 f32 尺寸截断成 int 再让 Java 相除。
/// A4 的 595.276×841.89 被截成 595×841，比率 1.41438 变成 1.41345 ——
/// 0.07% 的误差，单页看不出来，但 3000 页的纵向列表累积下来会让
/// 「滚到最后」的总高度与真实排版差出好几页（进度条百分比也会偏）。
///
/// 现在比率在 native 侧用 f32 一次算完、以 float[] 直传，**全链路不下采样**。
/// 旧的 int 版本保留（pageSize 仍在用），但页比例不再走它。
#[no_mangle]
pub extern "system" fn Java_com_rita_pdftool_RustBridge_nativeAllPageRatios(
    env: JNIEnv,
    _cls: JClass,
    handle: jlong,
    out: jni::objects::JFloatArray,
) -> jint {
    match catch_unwind(AssertUnwindSafe(|| -> jint {
        if handle == 0 {
            return -1;
        }
        let doc = unsafe { &*(handle as *const Doc) };
        let mut flat: Vec<f32> = Vec::with_capacity(doc.sizes.len());
        for (w, h) in doc.sizes.iter() {
            // 与 Java 侧同一条兜底：非正尺寸按 A4 比例，避免除零
            flat.push(if *w > 0.01 && *h > 0.01 { h / w } else { 1.414f32 });
        }
        match env.set_float_array_region(&out, 0, &flat) {
            Ok(_) => doc.sizes.len() as jint,
            Err(_) => -1,
        }
    })) {
        Ok(v) => v,
        Err(_) => {
            note_panic();
            -1
        }
    }
}

/// 一次性取所有页尺寸，写入 Java int[]（长度需 >= 2*页数），返回页数；-1 失败。
#[allow(non_snake_case)] // 与 Java_ 符号一一对应，故意保留驼峰
fn nativeAllPageSizes_impl(
    env: JNIEnv,
    _cls: JClass,
    handle: jlong,
    out: jni::objects::JIntArray,
) -> jint {
    if handle == 0 {
        return -1;
    }
    let doc = unsafe { &*(handle as *const Doc) };
    let mut flat: Vec<jint> = Vec::with_capacity(doc.sizes.len() * 2);
    for (w, h) in doc.sizes.iter() {
        flat.push(*w as jint);
        flat.push(*h as jint);
    }
    match env.set_int_array_region(&out, 0, &flat) {
        Ok(_) => doc.sizes.len() as jint,
        Err(_) => -1,
    }
}

/// 渲染第 index 页到 Java 的 Bitmap（必须是 ARGB_8888）。
/// 缩放按 bitmap 实际尺寸自动计算。返回 0 成功；负数为错误码。
#[allow(non_snake_case)] // 与 Java_ 符号一一对应，故意保留驼峰
fn nativeRenderToBitmap_impl(
    env: JNIEnv,
    _cls: JClass,
    handle: jlong,
    index: jint,
    bitmap: JObject,
) -> jint {
    if handle == 0 || index < 0 {
        return -1;
    }

    // JNIEnv 在 jni 0.21 里是 &JNIEnv（包装 &*JNINativeInterface_），
    // jnigraphics 要的是裸的 JNIEnv*，也就是这个引用的地址
    let raw_env = env.get_native_interface() as *mut c_void;
    let bmp_raw = bitmap.as_raw() as JObjectRaw;

    // ---- 位图信息 ----
    let mut info: AndroidBitmapInfo = unsafe { std::mem::zeroed() };
    if unsafe { ab_get_info(raw_env, bmp_raw, &mut info) } != 0 {
        return -2;
    }
    if info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        || info.width == 0
        || info.height == 0
        || (info.stride as usize) < (info.width as usize).saturating_mul(4)
    {
        return -3;
    }

    // ---- 取页 ----
    let doc = unsafe { &mut *(handle as *mut Doc) };
    let i = index as usize;
    if i >= doc.sizes.len() {
        return -4;
    }
    let (pw, ph) = doc.sizes[i];
    if pw <= 0.0 || ph <= 0.0 {
        return -5;
    }

    let sx = info.width as f32 / pw;
    let sy = info.height as f32 / ph;

    // ---- 渲染（复用 doc.cache 与 scratch 缓冲）----
    let dst_w16 = info.width.min(u16::MAX as u32) as u16;
    let dst_h16 = info.height.min(u16::MAX as u32) as u16;
    render_page_into(doc, i, dst_w16, dst_h16, sx as f64, sy as f64);

    // ---- 拷贝进 Bitmap ----
    let mut addr: *mut c_void = std::ptr::null_mut();
    if unsafe { ab_lock_pixels(raw_env, bmp_raw, &mut addr) } != 0 || addr.is_null() {
        return -6;
    }

    let dst_w = info.width as usize;
    let dst_h = info.height as usize;
    let stride = info.stride as usize;
    let pixmap = doc.render_pixmap.as_ref().unwrap();
    unsafe {
        blit::blit_to_bitmap(
            pixmap.data(),
            pixmap.width() as usize,
            pixmap.height() as usize,
            addr,
            dst_w,
            dst_h,
            stride,
        );
        ab_unlock_pixels(raw_env, bmp_raw);
    }
    0
}

/// 渲染缩略图：**等比缩放**后只取页面顶部，填进 Bitmap。
///
/// 与 [`Java_..._nativeRenderToBitmap`] 的区别：
///  - 那个是「拉伸填满」，适合阅读器（位图尺寸已按页面比例算好）
///  - 这个是「等比 + 顶部裁剪」，适合缩略图墙 —— 长条漫画页若整页压进
///    小方块，每条线只剩不到 1 像素，看着就是一片空白
#[allow(non_snake_case)] // 与 Java_ 符号一一对应，故意保留驼峰
fn nativeRenderThumb_impl(
    env: JNIEnv,
    _cls: JClass,
    handle: jlong,
    index: jint,
    bitmap: JObject,
) -> jint {
    if handle == 0 || index < 0 {
        return -1;
    }
    let raw_env = env.get_native_interface() as *mut c_void;
    let bmp_raw = bitmap.as_raw() as JObjectRaw;

    let mut info: AndroidBitmapInfo = unsafe { std::mem::zeroed() };
    if unsafe { ab_get_info(raw_env, bmp_raw, &mut info) } != 0 {
        return -2;
    }
    if info.format != ANDROID_BITMAP_FORMAT_RGBA_8888
        || info.width == 0
        || info.height == 0
        || (info.stride as usize) < (info.width as usize).saturating_mul(4)
    {
        return -3;
    }

    let doc = unsafe { &mut *(handle as *mut Doc) };
    let i = index as usize;
    if i >= doc.sizes.len() {
        return -4;
    }
    let (pw, ph) = doc.sizes[i];
    if pw <= 0.0 || ph <= 0.0 {
        return -5;
    }

    // 等比缩放：以目标宽度为准，这样页面不会被横向压扁
    let s = info.width as f32 / pw;
    let target_w = info.width.min(u16::MAX as u32) as u16;
    let target_h = info.height.min(u16::MAX as u32) as u16;
    render_page_into(doc, i, target_w, target_h, s as f64, s as f64);

    let mut addr: *mut c_void = std::ptr::null_mut();
    if unsafe { ab_lock_pixels(raw_env, bmp_raw, &mut addr) } != 0 || addr.is_null() {
        return -6;
    }

    let dst_w = info.width as usize;
    let dst_h = info.height as usize;
    let stride = info.stride as usize;
    let pixmap = doc.render_pixmap.as_ref().unwrap();
    unsafe {
        blit::blit_to_bitmap(
            pixmap.data(),
            pixmap.width() as usize,
            pixmap.height() as usize,
            addr,
            dst_w,
            dst_h,
            stride,
        );
        ab_unlock_pixels(raw_env, bmp_raw);
    }
    0
}

// ============================================================
//  JNI 边界：catch_unwind 包装（1.14.10，H3）
// ============================================================
//
// ## 为什么每个入口都要包一层
//
// release 档原来是 `panic = "abort"`：native 侧任何一处 panic
// （hayro 内部 unwrap/expect、越界索引、算术溢出）都会直接 abort 进程。
// Java 侧的 `catch (Throwable)` 在另一个世界里，拦不住 native abort ——
// 表现是「打开某本畸形 PDF，阅读器直接消失」，而不是「这一页渲不出来」。
//
// `failedPages` 那套机制只覆盖「native 返回错误码」的情况，panic 走的是
// 另一条路，所以必须在这一层拦住。
//
// 现在：Cargo.toml 改 `panic = "unwind"`，每个入口 catch_unwind，
// panic 统一转成错误码返回，交给 Java 侧已有的失败处理路径。

use std::panic::{catch_unwind, AssertUnwindSafe};

/// 渲染类入口遇到 panic 时返回的错误码。
/// 与 `-1..-6` 那些参数/状态错误区分开，便于 Java 侧日志分辨。
const ERR_PANIC: jint = -7;

/// 把 panic 记进 thread_local，让 `nativeLastError` 能报出「是 panic 不是坏文件」。
fn note_panic() {
    LAST_ERROR.with(|c| c.set(ERR_PANIC_CODE));
}

/// `nativeOpen` 失败原因里的「引擎内部异常」（与 1=要密码 / 2=文件无效 并列）
const ERR_PANIC_CODE: jint = 3;

#[no_mangle]
pub extern "system" fn Java_com_rita_pdftool_RustBridge_nativeLastError(
    env: JNIEnv,
    cls: JClass,
) -> jint {
    match catch_unwind(AssertUnwindSafe(|| nativeLastError_impl(env, cls))) {
        Ok(v) => v,
        Err(_) => ERR_PANIC_CODE,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rita_pdftool_RustBridge_nativeClearLastError(
    env: JNIEnv,
    cls: JClass,
) {
    let _ = catch_unwind(AssertUnwindSafe(|| nativeClearLastError_impl(env, cls)));
}

#[no_mangle]
pub extern "system" fn Java_com_rita_pdftool_RustBridge_nativeVersion(
    env: JNIEnv,
    cls: JClass,
) -> jstring {
    match catch_unwind(AssertUnwindSafe(|| nativeVersion_impl(env, cls))) {
        Ok(v) => v,
        Err(_) => std::ptr::null_mut(),
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rita_pdftool_RustBridge_nativeAdd(
    env: JNIEnv,
    cls: JClass,
    a: jint,
    b: jint,
) -> jint {
    match catch_unwind(AssertUnwindSafe(|| nativeAdd_impl(env, cls, a, b))) {
        Ok(v) => v,
        Err(_) => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rita_pdftool_RustBridge_nativeOpen(
    env: JNIEnv,
    cls: JClass,
    path: JString,
    password: JString,
) -> jlong {
    match catch_unwind(AssertUnwindSafe(|| nativeOpen_impl(env, cls, path, password))) {
        Ok(v) => v,
        Err(_) => {
            // 0 = 打不开。同时把原因记成「引擎内部异常」，
            // 免得 Java 侧把它误报成「要密码」或「文件损坏」。
            note_panic();
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rita_pdftool_RustBridge_nativeClose(
    env: JNIEnv,
    cls: JClass,
    handle: jlong,
) {
    // close 里 panic（比如句柄已失效）不能把进程带走：
    // 宁可泄漏这一份文档，也不能让整个阅读器消失。
    let _ = catch_unwind(AssertUnwindSafe(|| nativeClose_impl(env, cls, handle)));
}

#[no_mangle]
pub extern "system" fn Java_com_rita_pdftool_RustBridge_nativePageCount(
    env: JNIEnv,
    cls: JClass,
    handle: jlong,
) -> jint {
    match catch_unwind(AssertUnwindSafe(|| nativePageCount_impl(env, cls, handle))) {
        Ok(v) => v,
        Err(_) => -1,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rita_pdftool_RustBridge_nativePageSize(
    env: JNIEnv,
    cls: JClass,
    handle: jlong,
    index: jint,
) -> jlong {
    match catch_unwind(AssertUnwindSafe(|| nativePageSize_impl(env, cls, handle, index))) {
        Ok(v) => v,
        Err(_) => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rita_pdftool_RustBridge_nativeAllPageSizes(
    env: JNIEnv,
    cls: JClass,
    handle: jlong,
    out: jni::objects::JIntArray,
) -> jint {
    match catch_unwind(AssertUnwindSafe(|| nativeAllPageSizes_impl(env, cls, handle, out))) {
        Ok(v) => v,
        Err(_) => -1,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rita_pdftool_RustBridge_nativeRenderToBitmap(
    env: JNIEnv,
    cls: JClass,
    handle: jlong,
    index: jint,
    bitmap: JObject,
) -> jint {
    match catch_unwind(AssertUnwindSafe(|| {
        nativeRenderToBitmap_impl(env, cls, handle, index, bitmap)
    })) {
        Ok(v) => v,
        Err(_) => ERR_PANIC,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_rita_pdftool_RustBridge_nativeRenderThumb(
    env: JNIEnv,
    cls: JClass,
    handle: jlong,
    index: jint,
    bitmap: JObject,
) -> jint {
    match catch_unwind(AssertUnwindSafe(|| {
        nativeRenderThumb_impl(env, cls, handle, index, bitmap)
    })) {
        Ok(v) => v,
        Err(_) => ERR_PANIC,
    }
}

// ============================================================
//  panic 拦截自检（1.14.10 / H3）
// ============================================================
//
// 为什么这个要留在发布版里：H3 修的是一类「看不见」的问题——
// native panic 会让进程直接消失，而正常文件永远触发不到它。
// 没有自检的话，这个保护是修好了还是修坏了，谁都验证不了
// （改动 catch_unwind 的包围范围、或 Cargo.toml 把 panic 改回 abort，
// 都不会有任何日常表现）。
//
// 与 `nativeAdd`（2+3 链路自检）同一定位：都属于「引擎能力自检」，
// 由界面上的诊断入口触发，不进任何正常流程。

/// 在 catch_unwind 内部故意 panic，返回是否**被成功拦下**。
///
/// @return 1 = 拦住了（进程还活着，符合预期）；0 = 没拦住（不该出现）
#[no_mangle]
pub extern "system" fn Java_com_rita_pdftool_RustBridge_nativeSelfTestPanic(
    _env: JNIEnv,
    _cls: JClass,
) -> jint {
    let contained = catch_unwind(AssertUnwindSafe(|| -> i32 {
        panic!("pdftool panic containment self-test (expected)");
    }));
    match contained {
        Err(_) => 1,   // 被 catch_unwind 接住 → 正常
        Ok(_) => 0,    // 居然没 panic → 说明优化把 panic 去掉了，异常
    }
}


// ============================================================
//  大纲（书签/目录）解析（1.14.10 / M6）
// ============================================================
//
// ## 为什么自己解析
//
// hayro 0.8 没有公开 outline API（`Pdf` 只暴露 pages/xref/metadata）。
// 而 `XRef::root_id`、`Dict::get::<Object>`（会自动解引用）、
// `Dict::obj_id` 都是公开的，足以按 PDF 规范 §12.3.3 自己读 `/Outlines`。
//
// ⚠️ 注意别被名字骗了：hayro 里的 `outline_cache` 是**字形矢量路径**缓存
// （`FxHashMap<u128, Rc<BezPath>>`），跟文档目录毫无关系。
//
// ## 页索引怎么拿
//
// 目标数组第一项是页对象引用（`12 0 R`）。`Page` 不暴露对象号，
// 所以在 `nativeOpen` 里顺手记一份页对象号表（`Doc::page_obj_nums`），
// 这里直接查表。

mod blit;
mod destination;
mod gif_attachment;
mod gif_core;
mod outline;
mod pdf_shell;
use outline::OUTLINE_MAX_ENTRIES;
use pdf_shell::detect_pdf_start;

/// 解析当前文档的大纲，写进三个 Java 数组。
///
/// @param out_titles 已建好的 String[]（长度 >= 4096）
/// @param out_pages  等长 int[]（页索引 0 基；-1 = 无目标）
/// @param out_depths 等长 int[]（缩进层级）
/// @return 实际写入条目数；0 = 无大纲
#[no_mangle]
pub extern "system" fn Java_com_rita_pdftool_RustBridge_nativeOutline(
    env: JNIEnv,
    _cls: JClass,
    handle: jlong,
    out_titles: jni::objects::JObjectArray,
    out_pages: jni::objects::JIntArray,
    out_depths: jni::objects::JIntArray,
) -> jint {
    match catch_unwind(AssertUnwindSafe(|| -> jint {
        if handle == 0 {
            return 0;
        }
        let doc = unsafe { &mut *(handle as *mut Doc) };
        let pdf = doc.pdf;
        let map = doc.page_obj_map.get_or_insert_with(|| {
            outline::collect_page_obj_nums(pdf)
                .into_iter()
                .enumerate()
                .map(|(idx, obj_num)| (obj_num, idx as i32))
                .collect()
        });
        let items = outline::read_outline_from_pdf(pdf, map);
        if items.is_empty() {
            return 0;
        }
        let n = items.len().min(OUTLINE_MAX_ENTRIES);
        let mut pages: Vec<jint> = Vec::with_capacity(n);
        let mut depths: Vec<jint> = Vec::with_capacity(n);
        for (i, (title, page, depth)) in items.iter().take(n).enumerate() {
            match env.new_string(title.as_str()) {
                Ok(js) => {
                    let ok = env.set_object_array_element(&out_titles, i as jint, &js).is_ok();
                    // 立即释放 JNI 局部引用，避免 Android 7.x（API 24-25）512 条表上限溢出
                    let _ = env.delete_local_ref(js);
                    if !ok {
                        return 0;
                    }
                }
                Err(_) => return 0,
            }
            pages.push(*page);
            depths.push(*depth);
        }
        if env.set_int_array_region(&out_pages, 0, &pages).is_err() {
            return 0;
        }
        if env.set_int_array_region(&out_depths, 0, &depths).is_err() {
            return 0;
        }
        n as jint
    })) {
        Ok(v) => v,
        Err(_) => {
            note_panic();
            0
        }
    }
}

