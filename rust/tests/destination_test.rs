#[path = "../src/destination.rs"]
mod destination;
use hayro::hayro_syntax::{object::Dict, Pdf};

fn fixture(dest: &str, catalog_extra: &str, extra: &[&str]) -> Pdf {
    let mut objects = vec![
        format!("<< /Type /Catalog /Pages 2 0 R {catalog_extra} >>"),
        "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".into(),
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Resources << >> >>".into(),
        format!("<< /Title (Chapter) {dest} >>"),
    ];
    objects.extend(extra.iter().map(|s| s.to_string()));
    let mut data = b"%PDF-1.7\n".to_vec();
    let mut offsets = vec![0];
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
    Pdf::new(data).unwrap()
}
fn target(pdf: &Pdf) -> i32 {
    let item: Dict = pdf
        .xref()
        .get(
            hayro::hayro_syntax::object::ObjRef {
                obj_number: 4,
                gen_number: 0,
            }
            .into(),
        )
        .unwrap();
    destination::resolve_dest_page(pdf, &[3], &item)
}
#[test]
fn explicit_array() {
    assert_eq!(target(&fixture("/Dest [3 0 R /Fit]", "", &[])), 0);
}
#[test]
fn string_name_tree() {
    assert_eq!(
        target(&fixture(
            "/Dest (chapter)",
            "/Names << /Dests << /Names [(chapter) [3 0 R /Fit]] >> >>",
            &[]
        )),
        0
    );
}
#[test]
fn legacy_name_dictionary() {
    assert_eq!(
        target(&fixture(
            "/Dest /chapter",
            "/Dests << /chapter [3 0 R /Fit] >>",
            &[]
        )),
        0
    );
}
#[test]
fn destination_dictionary_and_kids() {
    assert_eq!(
        target(&fixture(
            "/Dest (chapter)",
            "/Names << /Dests 5 0 R >>",
            &[
                "<< /Kids [6 0 R] >>",
                "<< /Names [(other) [99 0 R /Fit] (chapter) << /D [3 0 R /Fit] >>] >>"
            ]
        )),
        0
    );
}
#[test]
fn local_action_name() {
    assert_eq!(
        target(&fixture(
            "/A << /S /GoTo /D (chapter) >>",
            "/Names << /Dests << /Names [(chapter) [3 0 R /Fit]] >> >>",
            &[]
        )),
        0
    );
}
#[test]
fn remote_action_is_not_local() {
    assert_eq!(
        target(&fixture(
            "/A << /S /GoToR /D [3 0 R /Fit] /F (elsewhere.pdf) >>",
            "",
            &[]
        )),
        -1
    );
}
#[test]
fn missing_destination() {
    assert_eq!(
        target(&fixture(
            "/Dest (missing)",
            "/Names << /Dests << /Names [(chapter) [3 0 R /Fit]] >> >>",
            &[]
        )),
        -1
    );
}
#[test]
fn cyclic_name_tree() {
    assert_eq!(
        target(&fixture(
            "/Dest (missing)",
            "/Names << /Dests 5 0 R >>",
            &["<< /Kids [5 0 R] >>"]
        )),
        -1
    );
}
#[test]
fn cyclic_destination_alias() {
    assert_eq!(
        target(&fixture(
            "/Dest (a)",
            "/Names << /Dests << /Names [(a) << /D (b) >> (b) << /D (a) >>] >> >>",
            &[]
        )),
        -1
    );
}
