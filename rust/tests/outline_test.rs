//! PDF 大纲（书签/目录）生产模块测试：直连 src/outline.rs 与 src/destination.rs，用真实 PDF 验证。
#[path = "../src/destination.rs"]
mod destination;
#[path = "../src/outline.rs"]
mod outline;

use hayro::hayro_syntax::Pdf;
use std::collections::HashMap;

fn build_pdf(objects: &[String]) -> Pdf {
    let mut data = b"%PDF-1.7\n".to_vec();
    let mut offsets = vec![0usize];
    for (i, obj) in objects.iter().enumerate() {
        offsets.push(data.len());
        data.extend(format!("{} 0 obj\n{obj}\nendobj\n", i + 1).as_bytes());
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

fn page_map(pdf: &Pdf) -> HashMap<i32, i32> {
    outline::collect_page_obj_nums(pdf)
        .into_iter()
        .enumerate()
        .map(|(i, n)| (n, i as i32))
        .collect()
}

#[test]
fn walks_nested_outline_in_reading_order() {
    let pdf = build_pdf(&[
        "<< /Type /Catalog /Pages 2 0 R /Outlines 5 0 R >>".into(),
        "<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>".into(),
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] >>".into(),
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] >>".into(),
        "<< /Type /Outlines /First 6 0 R /Last 8 0 R >>".into(),
        "<< /Title (Ch1) /Parent 5 0 R /First 7 0 R /Next 8 0 R /Dest [3 0 R /Fit] >>".into(),
        "<< /Title (Ch1.1) /Parent 6 0 R /Dest [3 0 R /Fit] >>".into(),
        "<< /Title (Ch2) /Parent 5 0 R /Dest [4 0 R /Fit] >>".into(),
    ]);
    let items = outline::read_outline_from_pdf(&pdf, &page_map(&pdf));
    assert_eq!(
        items,
        vec![
            ("Ch1".to_string(), 0, 0),
            ("Ch1.1".to_string(), 0, 1),
            ("Ch2".to_string(), 1, 0),
        ]
    );
}

#[test]
fn deep_subtree_skips_excess_depth_without_truncating_siblings() {
    // 回归测试：子树深度超过 OUTLINE_MAX_DEPTH (32) 时必须 continue，不能 break 截断后面的顶层章节
    let mut objs = vec![
        "<< /Type /Catalog /Pages 2 0 R /Outlines 4 0 R >>".into(),
        "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".into(),
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] >>".into(),
        "<< /Type /Outlines /First 5 0 R >>".into(),
    ];
    // 对象 5..=40 构成深度 0..=35 的链（36 层），对象 5 的 /Next 指向对象 41（"AfterDeep"）
    let after_id = 41;
    for idx in 0..36 {
        let obj_id = 5 + idx;
        let next = if idx == 0 {
            format!("/Next {after_id} 0 R")
        } else {
            String::new()
        };
        let first = if idx < 35 {
            format!("/First {} 0 R", obj_id + 1)
        } else {
            String::new()
        };
        objs.push(format!(
            "<< /Title (D{idx}) /Dest [3 0 R /Fit] {first} {next} >>"
        ));
    }
    objs.push("<< /Title (AfterDeep) /Dest [3 0 R /Fit] >>".into());

    let pdf = build_pdf(&objs);
    let items = outline::read_outline_from_pdf(&pdf, &page_map(&pdf));
    assert!(
        items.iter().all(|(_, _, d)| *d <= outline::OUTLINE_MAX_DEPTH),
        "exceeded max depth"
    );
    assert_eq!(
        items.last().map(|(t, _, d)| (t.as_str(), *d)),
        Some(("AfterDeep", 0)),
        "deep subtree must not truncate later siblings"
    );
}

#[test]
fn stops_on_first_pointing_back_to_ancestor_without_revisiting() {
    // 环路：/First 指回祖先（depth 递增）必须只访问一次，不得重复 32 次
    let pdf = build_pdf(&[
        "<< /Type /Catalog /Pages 2 0 R /Outlines 4 0 R >>".into(),
        "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".into(),
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] >>".into(),
        "<< /Type /Outlines /First 5 0 R >>".into(),
        "<< /Title (Root) /First 6 0 R /Next 7 0 R /Dest [3 0 R /Fit] >>".into(),
        "<< /Title (ChildLoop) /First 5 0 R /Dest [3 0 R /Fit] >>".into(),
        "<< /Title (Sibling) /Dest [3 0 R /Fit] >>".into(),
    ]);
    let items = outline::read_outline_from_pdf(&pdf, &page_map(&pdf));
    let titles: Vec<&str> = items.iter().map(|(t, _, _)| t.as_str()).collect();
    assert_eq!(titles, vec!["Root", "ChildLoop", "Sibling"]);
}

#[test]
fn stops_on_self_next_cycle() {
    let pdf = build_pdf(&[
        "<< /Type /Catalog /Pages 2 0 R /Outlines 4 0 R >>".into(),
        "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".into(),
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] >>".into(),
        "<< /Type /Outlines /First 5 0 R >>".into(),
        "<< /Title (Loop) /Next 5 0 R /Dest [3 0 R /Fit] >>".into(),
    ]);
    let items = outline::read_outline_from_pdf(&pdf, &page_map(&pdf));
    assert_eq!(items.len(), 1);
    assert_eq!(items[0].0, "Loop");
}

#[test]
fn decodes_utf16be_and_missing_outline() {
    // UTF-16BE "第1章" = FE FF 7B 2C 00 31 7A E0
    let decoded = outline::decode_pdf_text(&[0xFE, 0xFF, 0x7B, 0x2C, 0x00, 0x31, 0x7A, 0xE0]);
    assert_eq!(decoded, "第1章");

    let empty = build_pdf(&[
        "<< /Type /Catalog /Pages 2 0 R >>".into(),
        "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".into(),
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] >>".into(),
    ]);
    assert!(outline::read_outline_from_pdf(&empty, &page_map(&empty)).is_empty());
}
