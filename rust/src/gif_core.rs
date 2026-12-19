//! GIF 附件提取纯逻辑（由 gif_attachment.rs 与 tests/gif_attachment_test.rs 共用，无 JNI 依赖）。
use crate::outline::decode_pdf_text;
use hayro::hayro_syntax::object::{Array, Dict, Name, Object, Stream};
use hayro::hayro_syntax::Pdf;
use std::collections::HashSet;
use std::io::Read;

pub(crate) const LIMIT: usize = 16 * 1024 * 1024;
pub(crate) const MAX_FILES: usize = 32;

pub(crate) fn entries_from_pdf<'a>(pdf: &'a Pdf, page: i32) -> Vec<(String, Stream<'a>)> {
    let mut result = Vec::new();
    let xref = pdf.xref();
    if let Some(root) = xref.get::<Dict>(xref.root_id()) {
        if let Some(tree) = root
            .get::<Dict>(b"Names")
            .and_then(|names| names.get::<Dict>(b"EmbeddedFiles"))
        {
            let mut stack = vec![(tree, 0usize)];
            let mut visited = HashSet::new();
            let mut remaining = 256;
            while let Some((node, depth)) = stack.pop() {
                if remaining == 0 || result.len() >= MAX_FILES {
                    break;
                }
                remaining -= 1;
                if let Some(id) = node.obj_id() {
                    if !visited.insert((id.obj_number, id.gen_number)) {
                        continue;
                    }
                }
                if let Some(names) = node.get::<Array>(b"Names") {
                    let mut iter = names.iter::<Object>();
                    for _ in 0..128 {
                        let (Some(key), Some(spec)) = (iter.next(), iter.next()) else {
                            break;
                        };
                        let fallback = match key {
                            Object::String(s) => decode_pdf_text(s.as_bytes()),
                            _ => String::new(),
                        };
                        if let Object::Dict(spec) = spec {
                            add(&mut result, spec, fallback);
                        }
                        if result.len() >= MAX_FILES {
                            break;
                        }
                    }
                }
                if depth < 16 {
                    if let Some(kids) = node.get::<Array>(b"Kids") {
                        let children: Vec<_> = kids.iter::<Dict>().take(64).collect();
                        stack.extend(children.into_iter().rev().map(|child| (child, depth + 1)));
                    }
                }
            }
        }
    }
    if let Some(annots) = usize::try_from(page)
        .ok()
        .and_then(|i| pdf.pages().get(i))
        .and_then(|p| p.raw().get::<Array>(b"Annots"))
    {
        for annot in annots.iter::<Dict>().take(128) {
            if result.len() >= MAX_FILES {
                break;
            }
            if annot
                .get::<Name>(b"Subtype")
                .is_some_and(|name| name.as_ref() == b"FileAttachment")
            {
                if let Some(spec) = annot.get::<Dict>(b"FS") {
                    add(&mut result, spec, String::new());
                }
            }
        }
    }
    result
}

fn add<'a>(result: &mut Vec<(String, Stream<'a>)>, spec: Dict<'a>, fallback: String) {
    let Some(ef) = spec.get::<Dict>(b"EF") else {
        return;
    };
    let Some(stream) = ef.get::<Stream>(b"UF").or_else(|| ef.get::<Stream>(b"F")) else {
        return;
    };
    let name = spec
        .get::<hayro::hayro_syntax::object::String>(b"UF")
        .or_else(|| spec.get::<hayro::hayro_syntax::object::String>(b"F"))
        .map(|s| decode_pdf_text(s.as_bytes()))
        .unwrap_or(fallback);
    let subtype = stream.dict().get::<Name>(b"Subtype");
    let lower = name.to_ascii_lowercase();
    let is_gif = lower.ends_with(".gif")
        || subtype
            .as_ref()
            .is_some_and(|value| value.as_ref() == b"image/gif");
    let is_webp = lower.ends_with(".webp")
        || subtype
            .as_ref()
            .is_some_and(|value| value.as_ref() == b"image/webp");
    if !is_gif && !is_webp {
        return;
    }
    // 静态 WebP 附件不混入动图列表；动图 WebP 才保留
    if is_webp && !is_gif && data(&stream).is_none() {
        return;
    }
    if result
        .iter()
        .any(|(_, seen)| seen.obj_id() == stream.obj_id())
    {
        return;
    }
    let label: String = name.chars().filter(|c| !c.is_control()).take(256).collect();
    result.push((
        if label.is_empty() {
            if is_webp { "WEBP".into() } else { "GIF".into() }
        } else {
            label
        },
        stream,
    ));
}

pub(crate) fn data(stream: &Stream<'_>) -> Option<Vec<u8>> {
    let dict = stream.dict();
    if dict
        .get::<i32>(b"Length")
        .is_some_and(|v| v < 0 || v as usize > LIMIT)
    {
        return None;
    }
    let bytes = stream.raw_data();
    if bytes.len() > LIMIT {
        return None;
    }
    let flate = |n: &Name<'_>| matches!(n.as_ref(), b"FlateDecode" | b"Fl");
    let result = match dict.get::<Object>(b"Filter") {
        None => bytes.into_owned(),
        Some(Object::Name(n)) if flate(&n) => inflate(&bytes)?,
        Some(Object::Array(a)) => {
            let mut filters = a.iter::<Object>();
            match (filters.next(), filters.next()) {
                (Some(Object::Name(n)), None) if flate(&n) => inflate(&bytes)?,
                _ => return None,
            }
        }
        _ => return None,
    };
    is_animated_image(&result).then_some(result)
}

pub(crate) fn is_animated_webp(data: &[u8]) -> bool {
    if data.len() < 30 {
        return false;
    }
    if &data[0..4] != b"RIFF" || &data[8..12] != b"WEBP" || &data[12..16] != b"VP8X" {
        return false;
    }
    let vp8x_size = u32::from_le_bytes([data[16], data[17], data[18], data[19]]) as usize;
    if vp8x_size < 10 || 20usize.checked_add(vp8x_size).is_none_or(|end| end > data.len()) {
        return false;
    }
    if (data[20] & 0x02) == 0 {
        return false;
    }
    let Some(mut pos) = 20usize.checked_add((vp8x_size + 1) & !1) else {
        return false;
    };
    for _ in 0..32 {
        if pos.checked_add(8).is_none_or(|end| end > data.len()) {
            break;
        }
        let fourcc = &data[pos..pos + 4];
        let size =
            u32::from_le_bytes([data[pos + 4], data[pos + 5], data[pos + 6], data[pos + 7]])
                as usize;
        let Some(payload_end) = pos.checked_add(8).and_then(|p| p.checked_add(size)) else {
            return false;
        };
        if payload_end > data.len() {
            return false;
        }
        if (fourcc == b"ANIM" && size >= 6) || (fourcc == b"ANMF" && size >= 16) {
            return true;
        }
        let Some(padded) = size.checked_add(1).map(|s| s & !1) else {
            return false;
        };
        let Some(next) = pos.checked_add(8).and_then(|p| p.checked_add(padded)) else {
            return false;
        };
        pos = next;
    }
    false
}

fn is_animated_image(data: &[u8]) -> bool {
    (data.len() >= 10 && (data.starts_with(b"GIF87a") || data.starts_with(b"GIF89a")))
        || is_animated_webp(data)
}

pub(crate) fn inflate(bytes: &[u8]) -> Option<Vec<u8>> {
    let mut result = Vec::new();
    flate2::read::ZlibDecoder::new(bytes)
        .take((LIMIT + 1) as u64)
        .read_to_end(&mut result)
        .ok()?;
    (result.len() <= LIMIT).then_some(result)
}
