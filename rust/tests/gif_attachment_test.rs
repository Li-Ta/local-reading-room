//! PDF GIF 附件解析与解压上限测试（直连 src/gif_core.rs）。
#[allow(dead_code)]
#[path = "../src/destination.rs"]
mod destination;
#[allow(dead_code)]
#[path = "../src/outline.rs"]
mod outline;
#[path = "../src/gif_core.rs"]
mod gif_core;

use flate2::write::ZlibEncoder;
use flate2::Compression;
use hayro::hayro_syntax::Pdf;
use std::io::Write;

const SAMPLE_GIF: &[u8] = b"GIF89a\x01\x00\x01\x00\x00\x00\x00;";
const SAMPLE_ANIM_WEBP: &[u8] = &[
    b'R', b'I', b'F', b'F', 36, 0, 0, 0, b'W', b'E', b'B', b'P',
    b'V', b'P', b'8', b'X', 10, 0, 0, 0,
    0x02, 0, 0, 0, // Animation bit
    0x09, 0, 0, // width-1
    0x09, 0, 0, // height-1
    b'A', b'N', b'I', b'M', 6, 0, 0, 0,
    0, 0, 0, 0, 0, 0,
];
const SAMPLE_STATIC_WEBP: &[u8] = &[
    b'R', b'I', b'F', b'F', 22, 0, 0, 0, b'W', b'E', b'B', b'P',
    b'V', b'P', b'8', b'X', 10, 0, 0, 0,
    0x10, 0, 0, 0, // Alpha only, not animated
    0x09, 0, 0,
    0x09, 0, 0,
];

fn build_pdf_bytes(objects: &[Vec<u8>]) -> Pdf {
    let mut data = b"%PDF-1.7\n".to_vec();
    let mut offsets = vec![0usize];
    for (i, obj) in objects.iter().enumerate() {
        offsets.push(data.len());
        data.extend(format!("{} 0 obj\n", i + 1).as_bytes());
        data.extend(obj);
        data.extend(b"\nendobj\n");
    }
    let xref = data.len();
    data.extend(format!("xref\n0 {}\n0000000000 65535 f \n", offsets.len()).as_bytes());
    for offset in &offsets[1..] {
        data.extend(format!("{offset:010} 00000 n \n").as_bytes());
    }
    data.extend(
        format!(
            "trailer\n<< /Size {} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n",
            offsets.len()
        )
        .as_bytes(),
    );
    Pdf::new(data).expect("fixture pdf")
}

fn stream_obj(extra_dict: &str, payload: &[u8]) -> Vec<u8> {
    let mut out = format!("<< /Length {} {extra_dict} >>\nstream\n", payload.len()).into_bytes();
    out.extend(payload);
    out.extend(b"\nendstream");
    out
}

fn zlib_compress(input: &[u8]) -> Vec<u8> {
    let mut enc = ZlibEncoder::new(Vec::new(), Compression::best());
    enc.write_all(input).unwrap();
    enc.finish().unwrap()
}

#[test]
fn reads_embedded_and_flate_gif_and_dedups() {
    let flated = zlib_compress(SAMPLE_GIF);
    let pdf = build_pdf_bytes(&[
        b"<< /Type /Catalog /Pages 2 0 R /Names << /EmbeddedFiles << /Names [(a.gif) 4 0 R (dup.gif) 4 0 R (note.txt) 6 0 R] >> >> >>".to_vec(),
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec(),
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Annots [<< /Subtype /FileAttachment /FS 7 0 R >>] >>".to_vec(),
        b"<< /Type /Filespec /UF (anim.gif) /EF << /UF 5 0 R >> >>".to_vec(),
        stream_obj("/Filter /FlateDecode", &flated),
        b"<< /Type /Filespec /UF (note.txt) /EF << /UF 8 0 R >> >>".to_vec(),
        b"<< /Type /Filespec /UF (page.gif) /EF << /UF 9 0 R >> >>".to_vec(),
        stream_obj("", b"not a gif"),
        stream_obj("", SAMPLE_GIF),
    ]);

    let entries = gif_core::entries_from_pdf(&pdf, 0);
    let names: Vec<&str> = entries.iter().map(|(n, _)| n.as_str()).collect();
    assert_eq!(names, vec!["anim.gif", "page.gif"]);
    assert_eq!(gif_core::data(&entries[0].1).as_deref(), Some(SAMPLE_GIF));
    assert_eq!(gif_core::data(&entries[1].1).as_deref(), Some(SAMPLE_GIF));
}

#[test]
fn rejects_non_gif_header_and_flate_bomb() {
    // 1. 伪装成 .gif 但头不是 GIF87a/GIF89a
    let pdf = build_pdf_bytes(&[
        b"<< /Type /Catalog /Pages 2 0 R /Names << /EmbeddedFiles << /Names [(fake.gif) 4 0 R] >> >> >>".to_vec(),
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec(),
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] >>".to_vec(),
        b"<< /Type /Filespec /UF (fake.gif) /EF << /UF 5 0 R >> >>".to_vec(),
        stream_obj("", b"PNG\x89\x50\x4E\x47\x0D\x0A\x1A\x0A"),
    ]);
    let entries = gif_core::entries_from_pdf(&pdf, 0);
    assert_eq!(entries.len(), 1);
    assert_eq!(gif_core::data(&entries[0].1), None);

    // 2. 超过 16 MiB 解压上限的 Flate 炸弹必须被拒绝
    let mut bomb = vec![0u8; gif_core::LIMIT + 1024];
    bomb[..6].copy_from_slice(b"GIF89a");
    let compressed = zlib_compress(&bomb);
    assert!(compressed.len() < 64 * 1024);
    assert_eq!(gif_core::inflate(&compressed), None);
}

#[test]
fn reads_animated_webp_attachment_and_skips_static_webp() {
    let flated_anim = zlib_compress(SAMPLE_ANIM_WEBP);
    let pdf = build_pdf_bytes(&[
        b"<< /Type /Catalog /Pages 2 0 R /Names << /EmbeddedFiles << /Names [(motion.webp) 4 0 R (still.webp) 6 0 R] >> >> >>".to_vec(),
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec(),
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] >>".to_vec(),
        b"<< /Type /Filespec /UF (motion.webp) /EF << /UF 5 0 R >> >>".to_vec(),
        stream_obj("/Filter /FlateDecode /Subtype /image#2Fwebp", &flated_anim),
        b"<< /Type /Filespec /UF (still.webp) /EF << /UF 7 0 R >> >>".to_vec(),
        stream_obj("/Subtype /image#2Fwebp", SAMPLE_STATIC_WEBP),
    ]);

    let entries = gif_core::entries_from_pdf(&pdf, 0);
    let names: Vec<&str> = entries.iter().map(|(n, _)| n.as_str()).collect();
    assert_eq!(names, vec!["motion.webp"]);
    assert_eq!(gif_core::data(&entries[0].1).as_deref(), Some(SAMPLE_ANIM_WEBP));
    assert!(gif_core::is_animated_webp(SAMPLE_ANIM_WEBP));
    assert!(!gif_core::is_animated_webp(SAMPLE_STATIC_WEBP));
    assert!(!gif_core::is_animated_webp(&SAMPLE_ANIM_WEBP[..30]));
}
