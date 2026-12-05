// PDF 外壳识别的边界测试（1.14.11 / L4）。
//!
// ## 为什么这样测
//!
// `detect_pdf_start` / `find_last_startxref` 是**纯字节运算**，但它们藏着一个
// 「看起来不可能发生、实际会静默出错」的坑：`find_last_startxref` 用
// `saturating_mul/add` 解析数字（畸形文件里有超长数字串），饱和后能到
// `usize::MAX`；随后 `detect_pdf_start` 里若用未饱和加法算 `v + x`，
// release 档会**静默回绕**，检查一个完全无关的位置。
//!
// 这类错误在真机上表现为「这本 PDF 打不开」，看不出根因——所以必须单独测。
//!
// ## 怎么保证测的是生产代码
//!
// 用 `include!` 把 `rust/src/pdf_shell.rs` 整个引进来，**与生产路径同一个文件**。
// 没有第二份复制品，改坏生产代码这里立刻红。

include!("../src/pdf_shell.rs");

// ============================================================
//  find_last_startxref
// ============================================================

#[test]
fn finds_startxref_at_normal_tail() {
    let data = b"%PDF-1.4\n...body...\nxref\n...\ntrailer\n<<>>\nstartxref\n1234\n%%EOF\n";
    assert_eq!(find_last_startxref(data), Some(1234));
}

#[test]
fn finds_last_startxref_when_multiple_present() {
    // 增量更新会留下多个 startxref，必须取**最后一个**
    let data = b"%PDF-1.4\nstartxref\n100\n%%EOF\nstartxref\n200\n%%EOF\n";
    assert_eq!(find_last_startxref(data), Some(200),
               "增量更新后应取最后一个 startxref 的偏移");
}

#[test]
fn tolerates_exotic_whitespace_after_keyword() {
    // 规范允许 CR/LF/空格/制表符混合
    let data = b"%PDF-1.4\nstartxref\r\n\t  99\n%%EOF\n";
    assert_eq!(find_last_startxref(data), Some(99));
}

#[test]
fn returns_none_without_keyword() {
    assert_eq!(find_last_startxref(b"%PDF-1.4\nno keyword here\n"), None);
}

#[test]
fn returns_none_when_number_missing() {
    // 有关键字但后面直接是 %%
    assert_eq!(find_last_startxref(b"%PDF-1.4\nstartxref\n%%EOF"), None);
}

#[test]
fn huge_number_saturates_instead_of_overflowing() {
    // 100 位数字：usize 装不下，必须饱和到 usize::MAX 而不是回绕
    let mut data = Vec::from(&b"%PDF-1.4\nstartxref\n"[..]);
    data.extend(std::iter::repeat(b'9').take(100));
    data.extend_from_slice(b"\n%%EOF\n");
    let got = find_last_startxref(&data).expect("应当解析出一个数");
    assert_eq!(got, usize::MAX, "超长数字必须饱和，不能回绕成小数值");
}

#[test]
fn only_scans_last_4kb() {
    // 头部区域里的 startxref 不该被找到（只扫尾部）
    let mut data = Vec::from(&b"%PDF-1.4\nstartxref\n7\n"[..]);
    data.extend(std::iter::repeat(b'x').take(8000));
    assert_eq!(find_last_startxref(&data), None,
               "只扫尾部 4KB，头部的关键字不算");
}

#[test]
fn empty_and_tiny_inputs_are_safe() {
    assert_eq!(find_last_startxref(b""), None);
    assert_eq!(find_last_startxref(b"start"), None);
    assert_eq!(find_last_startxref(b"startxref"), None);
}

// ============================================================
//  detect_pdf_start
// ============================================================

/// 构造一个「前面有 x 字节垃圾」的 PDF，且 startxref 已正确位移
fn shelled_pdf(prefix: &[u8]) -> Vec<u8> {
    // 先造一份正常 PDF，算出它自己的 startxref 偏移，再把偏移加上 prefix.len()
    let mut inner = Vec::new();
    inner.extend_from_slice(b"%PDF-1.4\n");
    inner.extend_from_slice(b"1 0 obj\n<< /Type /Catalog >>\nendobj\n");
    let xref_at = inner.len();
    inner.extend_from_slice(b"xref\n0 2\n0000000000 65535 f \n0000000009 00000 n \n");
    inner.extend_from_slice(b"trailer\n<< /Size 2 /Root 1 0 R >>\n");

    let mut out = Vec::from(prefix);
    out.extend_from_slice(&inner);
    // ⚠️ 真实的坏文件长这样：startxref 记的是**加前缀之前**的偏移（xref_at），
    // 而 xref 实际落在 prefix.len() + xref_at。
    // detect_pdf_start 正是靠「v 对不上、v+x 对得上」反推出前缀长度 x。
    out.extend_from_slice(format!("startxref\n{}\n%%EOF\n", xref_at).as_bytes());
    out
}

#[test]
fn clean_pdf_is_not_shifted() {
    let data = shelled_pdf(b"");
    assert_eq!(detect_pdf_start(&data), 0, "正常 PDF 不该被剥壳");
}

#[test]
fn already_adjusted_startxref_is_left_alone() {
    // 前缀存在，但 startxref 已经跟着位移改过了 → 偏移自洽，
    // 此时不该剥壳（x=0）：文件本身能被正常解析，剥了反而错位。
    let prefix = b"SHELL\r\n";
    let mut inner = Vec::new();
    inner.extend_from_slice(b"%PDF-1.4\n");
    inner.extend_from_slice(b"xref\n0 1\n0000000000 65535 f \n");
    inner.extend_from_slice(b"trailer\n<< /Size 1 >>\n");
    let xref_at = inner
        .windows(4)
        .position(|w| w == b"xref")
        .expect("fixture 里应有 xref");

    let mut data = Vec::from(prefix);
    data.extend_from_slice(&inner);
    let adjusted = xref_at + prefix.len();
    data.extend_from_slice(format!("startxref\n{}\n%%EOF\n", adjusted).as_bytes());

    assert_eq!(detect_pdf_start(&data), 0,
               "偏移已自洽时保持原样，不要剥壳");
}

#[test]
fn detects_shifted_shell() {
    let prefix = b"MAIL-HEADER: from someone\r\n\r\n";
    let data = shelled_pdf(prefix);
    assert_eq!(detect_pdf_start(&data), prefix.len(),
               "偏移自洽且整体后移时，应识别出前缀长度");
}

#[test]
fn no_marker_returns_zero() {
    assert_eq!(detect_pdf_start(b"not a pdf at all"), 0);
    assert_eq!(detect_pdf_start(b""), 0);
}

#[test]
fn marker_too_far_returns_zero() {
    // %PDF- 在第 5000 字节（超出 4KB 头部扫描范围）→ 按「不是 PDF」处理
    let mut data = Vec::from(&b"x"[..]);
    data.extend(std::iter::repeat(b'x').take(5000));
    data.extend_from_slice(b"%PDF-1.4\n");
    assert_eq!(detect_pdf_start(&data), 0);
}

#[test]
fn saturated_startxref_does_not_overflow() {
    // 🔴 回归点：startxref 饱和到 usize::MAX 时，v + x 必须走 checked_add
    // 的失败分支返回 0，而不是回绕后去检查一个随机位置。
    let mut data = Vec::from(&b"shell-bytes\r\n"[..]);
    data.extend_from_slice(b"%PDF-1.4\n1 0 obj\n<<>>\nendobj\n");
    data.extend_from_slice(b"startxref\n");
    data.extend(std::iter::repeat(b'9').take(60));
    data.extend_from_slice(b"\n%%EOF\n");
    // 不 panic、不越界即可（返回 0 = 不剥壳，交给 hayro 自己 fallback）
    assert_eq!(detect_pdf_start(&data), 0,
               "饱和的 startxref 不能导致回绕式溢出");
}

#[test]
fn inconsistent_startxref_returns_zero() {
    // 有外壳，但 startxref 数字既对不上「原偏移」也对不上「位移后偏移」
    let mut data = Vec::from(&b"junk!!\r\n"[..]);
    data.extend_from_slice(b"%PDF-1.4\n1 0 obj\n<<>>\nendobj\n");
    data.extend_from_slice(b"xref\n0 1\n0000000000 65535 f \n");
    data.extend_from_slice(b"trailer\n<< /Size 1 >>\nstartxref\n999999\n%%EOF\n");
    assert_eq!(detect_pdf_start(&data), 0,
               "两种解释都对不上时，原样返回别乱动");
}

// ============================================================
//  looks_like_xref_at
// ============================================================

#[test]
fn recognises_classic_xref_table() {
    assert!(looks_like_xref_at(b"xref\n0 2\n", 0));
}

#[test]
fn recognises_xref_stream_object() {
    assert!(looks_like_xref_at(b"12 0 obj\n<< /Type /XRef >>\n", 0));
    assert!(!looks_like_xref_at(b"not xref at all", 0));
}

#[test]
fn out_of_range_offset_is_false() {
    assert!(!looks_like_xref_at(b"xref\n", 100), "越界偏移必须安全返回 false");
    assert!(!looks_like_xref_at(b"", 0));
}