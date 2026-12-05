//! PDF 大纲与文本解码（由 lib.rs 与 tests/outline_test.rs 共用，纯 Rust 无 JNI 依赖）。
use crate::destination;
use hayro::hayro_syntax::object::dict::keys as dk;
use hayro::hayro_syntax::object::{Dict, Object};
use hayro::hayro_syntax::Pdf;
use std::collections::{HashMap, HashSet};

/// 遍历预算：畸形 PDF 的 /Next 链可能极长，必须封顶
pub(crate) const OUTLINE_MAX_ENTRIES: usize = 4000;
/// 嵌套上限：正常文档不超过十几层
pub(crate) const OUTLINE_MAX_DEPTH: i32 = 32;

/// 解码 PDF 文本串：UTF-16BE（带 BOM）或 PDFDocEncoding（Latin-1 近似）。
pub(crate) fn decode_pdf_text(bytes: &[u8]) -> String {
    if bytes.len() >= 2 && bytes[0] == 0xFE && bytes[1] == 0xFF {
        let mut units: Vec<u16> = Vec::with_capacity((bytes.len() - 2) / 2);
        let mut i = 2;
        while i + 1 < bytes.len() {
            units.push(u16::from_be_bytes([bytes[i], bytes[i + 1]]));
            i += 2;
        }
        return String::from_utf16_lossy(&units);
    }
    bytes.iter().map(|b| *b as char).collect()
}

/// 按阅读顺序遍历 PDF `/Outlines`，返回 `(title, page_index, depth)`。
pub(crate) fn read_outline_from_pdf(
    pdf: &Pdf,
    page_obj_map: &HashMap<i32, i32>,
) -> Vec<(String, i32, i32)> {
    let mut out: Vec<(String, i32, i32)> = Vec::new();
    let mut visited: HashSet<(i32, i32)> = HashSet::new();
    let mut stack: Vec<(Dict<'_>, i32)> = Vec::new();

    let Some(first) = first_outline_node(pdf) else {
        return out;
    };
    stack.push((first, 0));

    while let Some((node, depth)) = stack.pop() {
        if out.len() >= OUTLINE_MAX_ENTRIES {
            break;
        }
        // 超深子树跳过而非 break，避免截断后面的同级与顶层章节
        if depth > OUTLINE_MAX_DEPTH {
            continue;
        }
        // 防环按对象标识 (obj_number, gen_number) 去重，不绑 depth
        if let Some(id) = node.obj_id() {
            if !visited.insert((id.obj_number, id.gen_number)) {
                continue;
            }
        }

        let title = node
            .get::<Object>(dk::TITLE)
            .and_then(|o| match o {
                Object::String(s) => Some(decode_pdf_text(s.as_bytes())),
                _ => None,
            })
            .unwrap_or_else(|| "(无标题)".to_string());
        let page = destination::resolve_dest_page_map(pdf, page_obj_map, &node);
        out.push((title, page, depth));

        // 栈是 LIFO：先压 Next 再压 First，出栈顺序才是「先子后兄」
        if let Some(next) = node.get::<Object>(dk::NEXT) {
            if let Object::Dict(d) = next {
                stack.push((d, depth));
            }
        }
        if let Some(child) = node.get::<Object>(dk::FIRST) {
            if let Object::Dict(d) = child {
                stack.push((d, depth + 1));
            }
        }
    }
    out
}

fn first_outline_node<'a>(pdf: &'a Pdf) -> Option<Dict<'a>> {
    let xref = pdf.xref();
    let root: Dict = xref.get(xref.root_id())?;
    let outlines = match root.get::<Object>(dk::OUTLINES)? {
        Object::Dict(d) => d,
        _ => return None,
    };
    match outlines.get::<Object>(dk::FIRST)? {
        Object::Dict(d) => Some(d),
        _ => None,
    }
}

pub(crate) fn collect_page_obj_nums(pdf: &Pdf) -> Vec<i32> {
    let mut out: Vec<i32> = Vec::new();
    let xref = pdf.xref();
    let Some(root) = xref.get::<Dict>(xref.root_id()) else {
        return out;
    };
    let Some(Object::Dict(pages)) = root.get::<Object>(dk::PAGES) else {
        return out;
    };
    walk_page_tree(&pages, &mut out, 0);
    out
}

fn walk_page_tree(node: &Dict, out: &mut Vec<i32>, depth: i32) {
    if depth > 64 || out.len() > 200_000 {
        return;
    }
    if let Some(Object::Name(n)) = node.get::<Object>(dk::TYPE) {
        if n.as_ref() == b"Page" {
            if let Some(id) = node.obj_id() {
                out.push(id.obj_number);
            }
            return;
        }
    }
    if let Some(Object::Array(kids)) = node.get::<Object>(dk::KIDS) {
        for item in kids.iter::<Object>() {
            if let Object::Dict(child) = item {
                walk_page_tree(&child, out, depth + 1);
            }
        }
    }
}
