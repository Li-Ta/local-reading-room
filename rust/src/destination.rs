//! Local explicit and named PDF destinations, shared with real-PDF host tests.
//! https://opensource.adobe.com/dc-acrobat-sdk-docs/library/pdfmark/pdfmark_Actions.html
use hayro::hayro_syntax::object::dict::keys as dk;
use hayro::hayro_syntax::object::{Array, Dict, Name, ObjRef, Object};
use hayro::hayro_syntax::Pdf;
use std::collections::{HashMap, HashSet};

#[allow(dead_code)]
pub(crate) fn resolve_dest_page(pdf: &Pdf, page_obj_nums: &[i32], node: &Dict) -> i32 {
    resolve_dest_page_with(pdf, node, |obj_number| {
        page_obj_nums
            .iter()
            .position(|number| *number == obj_number)
            .map(|index| index as i32)
    })
}

#[allow(dead_code)]
pub(crate) fn resolve_dest_page_map(
    pdf: &Pdf,
    page_obj_map: &HashMap<i32, i32>,
    node: &Dict,
) -> i32 {
    resolve_dest_page_with(pdf, node, |obj_number| page_obj_map.get(&obj_number).copied())
}

fn resolve_dest_page_with<F: Fn(i32) -> Option<i32>>(pdf: &Pdf, node: &Dict, lookup: F) -> i32 {
    let dest = node.get::<Object>(dk::DEST).or_else(|| {
        let action = node.get::<Dict>(dk::A)?;
        // A remote/file/JavaScript action must never be interpreted as a local page.
        if action
            .get::<Name>(b"S")
            .is_some_and(|kind| kind.as_ref() != b"GoTo")
        {
            return None;
        }
        action.get::<Object>(dk::D)
    });
    let Some(mut dest) = dest else {
        return -1;
    };
    let mut aliases = HashSet::new();
    let mut budget = 20_000usize;
    for _ in 0..32 {
        dest = match dest {
            Object::Array(array) => {
                return page_from_dest_array(&array, &lookup).unwrap_or(-1)
            }
            Object::Dict(dict) => match dict.get::<Object>(dk::D) {
                Some(next) => next,
                None => return -1,
            },
            Object::String(name) => {
                if !aliases.insert(name.as_bytes().to_vec()) {
                    return -1;
                }
                match named_destination(pdf, name.as_bytes(), false, &mut budget) {
                    Some(next) => next,
                    None => return -1,
                }
            }
            Object::Name(name) => {
                if !aliases.insert(name.as_ref().to_vec()) {
                    return -1;
                }
                match named_destination(pdf, name.as_ref(), true, &mut budget) {
                    Some(next) => next,
                    None => return -1,
                }
            }
            _ => return -1,
        };
    }
    -1
}

fn named_destination<'a>(
    pdf: &'a Pdf,
    name: &[u8],
    legacy_first: bool,
    budget: &mut usize,
) -> Option<Object<'a>> {
    let root: Dict = pdf.xref().get(pdf.xref().root_id())?;
    let legacy = || root.get::<Dict>(b"Dests")?.get::<Object>(name);
    if legacy_first {
        if let Some(dest) = legacy() {
            return Some(dest);
        }
    }
    if let Some(tree) = root
        .get::<Dict>(b"Names")
        .and_then(|names| names.get::<Dict>(b"Dests"))
    {
        let mut stack = vec![(tree, 0usize)];
        let mut visited = HashSet::new();
        while let Some((node, depth)) = stack.pop() {
            if *budget == 0 {
                break;
            }
            *budget -= 1;
            if depth > 64 {
                continue;
            }
            if let Some(id) = node.obj_id() {
                if !visited.insert(id) {
                    continue;
                }
            }
            if let Some(names) = node.get::<Array>(b"Names") {
                let mut pairs = names.iter::<Object>();
                while *budget > 0 {
                    let (Some(key), Some(value)) = (pairs.next(), pairs.next()) else {
                        break;
                    };
                    *budget -= 1;
                    if matches!(key, Object::String(ref key) if key.as_bytes() == name) {
                        return Some(value);
                    }
                }
            }
            if let Some(kids) = node.get::<Array>(b"Kids") {
                // Also bound queued children, not just visited nodes (malformed/wide trees).
                let room = budget.saturating_sub(stack.len());
                stack.extend(kids.iter::<Dict>().take(room).map(|kid| (kid, depth + 1)));
            }
        }
    }
    legacy()
}

fn page_from_dest_array<F: Fn(i32) -> Option<i32>>(arr: &Array, lookup: &F) -> Option<i32> {
    // Keep the first element unresolved to preserve the page object identity.
    let first = arr.raw_iter().next()?;
    let ObjRef { obj_number, .. } = first.as_obj_ref()?;
    lookup(obj_number)
}
