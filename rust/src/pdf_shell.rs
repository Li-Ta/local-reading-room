// PDF 外壳（前缀垃圾字节 / 错误 startxref）的识别逻辑（1.14.11 / L4）。
//
// <h3>为什么单独成文件</h3>
// 这三个函数是**纯字节运算**，不碰 JNI、不碰渲染。抽出来之后：
//   1. `lib.rs` 用 `mod pdf_shell;` 引进来跑生产路径；
//   2. `tests/pdf_shell_test.rs` 用 `include!` 引入**同一个文件**跑测试。
//
// 这样测试覆盖的就是生产代码本身，而不是「照抄一份同构实现」——
// 后者改坏生产代码测试不会红（本项目在 RenderQueue 上踩过这个坑，见 L3）。
//
// <h3>这些函数防的是什么</h3>
// 有些 PDF 是「下载器/邮件系统在真 PDF 前面塞了一段外壳字节」，
// 或者尾部 `startxref` 记的偏移没跟着位移一起改。这类文件用严格解析器会直接拒收，
// 但内容其实是完整的——识别出位移后把前缀剥掉就能正常读。

pub fn find_last_startxref(data: &[u8]) -> Option<usize> {
    // 只扫尾部：规范要求 startxref 在文件最后 1024 字节内，留 4KB 余量
    let tail_start = data.len().saturating_sub(4096);
    let tail = &data[tail_start..];
    let p = tail.windows(9).rposition(|w| w == b"startxref")?;

    let mut i = p + 9;
    while i < tail.len() && tail[i].is_ascii_whitespace() {
        i += 1;
    }
    let mut v: usize = 0;
    let mut any = false;
    while i < tail.len() && tail[i].is_ascii_digit() {
        // saturating：畸形文件里可能有超长的数字串
        v = v.saturating_mul(10).saturating_add((tail[i] - b'0') as usize);
        i += 1;
        any = true;
    }
    if any { Some(v) } else { None }
}

/// 该偏移处是不是一个 xref 的开头。
///
/// 两种合法形态：经典 xref 表（字面量 `xref`）或 xref 流对象（`<num> <gen> obj`）。
pub fn looks_like_xref_at(data: &[u8], off: usize) -> bool {
    if off >= data.len() {
        return false;
    }
    let s = &data[off..data.len().min(off + 32)];
    if s.starts_with(b"xref") {
        return true;
    }

    // 容忍 "12 0 obj"
    let mut i = 0;
    while i < s.len() && s[i].is_ascii_digit() {
        i += 1;
    }
    if i == 0 {
        return false;
    }
    let mut j = i;
    while j < s.len() && (s[j] as char).is_ascii_whitespace() {
        j += 1;
    }
    let mut k = j;
    while k < s.len() && s[k].is_ascii_digit() {
        k += 1;
    }
    if k == j {
        return false;
    }
    let mut m = k;
    while m < s.len() && (s[m] as char).is_ascii_whitespace() {
        m += 1;
    }
    s[m..].starts_with(b"obj")
}

/// 判断要不要剥壳，返回真正的 PDF 起始偏移（0 = 原样即可）。
///
/// 判据（两步都要满足才动手，避免误伤正常文件）：
///   1. `%PDF-` 出现在尾部偏移**之后**（说明内容被推后了）
///   2. `startxref` 指向的位置在**原文件里不是** xref，但**加上偏移后是**
pub fn detect_pdf_start(data: &[u8]) -> usize {
    // 头部扫描范围：外壳通常很短，4KB 足够
    let head_limit = data.len().min(4096);
    let x = match data[..head_limit].windows(5).position(|w| w == b"%PDF-") {
        Some(p) => p,
        None => return 0,
    };
    if x == 0 {
        return 0; // 正常 PDF
    }

    let v = match find_last_startxref(data) {
        Some(v) => v,
        None => return 0,
    };

    if looks_like_xref_at(data, v) {
        return 0; // 偏移自洽 → 原样用，别动
    }
    // ⚠️ `v` 是用 saturating_* 解析出来的，畸形文件里可能已经饱和到 usize::MAX，
    // 这里的 `v + x` 是**未饱和加法**：release 档会静默回绕（debug 档 panic）。
    // 回绕后检查的是 `%PDF-` 前一个字节附近像不像 xref，语义上几乎必然为 false，
    // 所以后果只是「不剥壳」（打不开），不会越界——但溢出本身要消掉。
    let shifted = match v.checked_add(x) {
        Some(s) => s,
        None => return 0,          // 溢出 → 偏移不可信，原样返回别乱动
    };
    if looks_like_xref_at(data, shifted) {
        return x; // 内容被整体推后 x 字节 → 剥壳
    }
    0 // 两种都对不上，交给 hayro 自己去 fallback
}
