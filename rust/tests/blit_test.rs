//! 位图拷贝路径的等价性测试（直连生产模块 src/blit.rs 与真实 PremulRgba8）。
#[path = "../src/blit.rs"]
mod blit;

use hayro::vello_cpu::color::PremulRgba8;
use std::os::raw::c_void;

/// 老实现：逐像素重排 + 补白（作为标准答案对照）
unsafe fn blit_slow(
    src: &[PremulRgba8],
    src_w: usize,
    src_h: usize,
    addr: *mut c_void,
    dst_w: usize,
    dst_h: usize,
    stride: usize,
) {
    let copy_w = src_w.min(dst_w);
    let copy_h = src_h.min(dst_h);
    let base = addr as *mut u8;
    for y in 0..copy_h {
        let src_row = y * src_w;
        let dst_row = base.add(y * stride) as *mut u32;
        for x in 0..copy_w {
            *dst_row.add(x) = blit::pack_argb8888(&src[src_row + x]);
        }
        for x in copy_w..dst_w {
            *dst_row.add(x) = 0xFFFF_FFFF;
        }
    }
    for y in copy_h..dst_h {
        let dst_row = base.add(y * stride) as *mut u32;
        for x in 0..dst_w {
            *dst_row.add(x) = 0xFFFF_FFFF;
        }
    }
}

fn fake_src(w: usize, h: usize) -> Vec<PremulRgba8> {
    let mut v = Vec::with_capacity(w * h);
    for y in 0..h {
        for x in 0..w {
            v.push(PremulRgba8 {
                r: ((x * 17 + y * 3) & 0xFF) as u8,
                g: ((x * 5 + y * 29) & 0xFF) as u8,
                b: ((x * 41 + y * 7) & 0xFF) as u8,
                a: 255,
            });
        }
    }
    v
}

#[test]
fn fast_path_contiguous_matches_slow() {
    let (w, h) = (37, 29);
    let src = fake_src(w, h);
    let stride = w * 4;
    let mut expected = vec![0xAAu8; h * stride];
    let mut actual = vec![0xAAu8; h * stride];
    unsafe {
        blit_slow(&src, w, h, expected.as_mut_ptr() as *mut c_void, w, h, stride);
        blit::blit_to_bitmap(&src, w, h, actual.as_mut_ptr() as *mut c_void, w, h, stride);
    }
    assert_eq!(actual, expected);
}

#[test]
fn fast_path_padded_stride_matches_slow() {
    let (w, h) = (31, 19);
    let src = fake_src(w, h);
    let stride = w * 4 + 16;
    let mut expected = vec![0x55u8; h * stride];
    let mut actual = vec![0x55u8; h * stride];
    unsafe {
        blit_slow(&src, w, h, expected.as_mut_ptr() as *mut c_void, w, h, stride);
        blit::blit_to_bitmap(&src, w, h, actual.as_mut_ptr() as *mut c_void, w, h, stride);
    }
    assert_eq!(actual, expected);
}

#[test]
fn taller_destination_fills_white() {
    let (w, src_h, dst_h) = (16, 10, 15);
    let src = fake_src(w, src_h);
    let stride = w * 4;
    let mut expected = vec![0x11u8; dst_h * stride];
    let mut actual = vec![0x11u8; dst_h * stride];
    unsafe {
        blit_slow(&src, w, src_h, expected.as_mut_ptr() as *mut c_void, w, dst_h, stride);
        blit::blit_to_bitmap(&src, w, src_h, actual.as_mut_ptr() as *mut c_void, w, dst_h, stride);
    }
    assert_eq!(actual, expected);
}

#[test]
fn wider_destination_uses_slow_path_and_fills_white() {
    let (src_w, dst_w, h) = (13, 20, 9);
    let src = fake_src(src_w, h);
    let stride = dst_w * 4 + 8;
    let mut expected = vec![0x22u8; h * stride];
    let mut actual = vec![0x22u8; h * stride];
    unsafe {
        blit_slow(&src, src_w, h, expected.as_mut_ptr() as *mut c_void, dst_w, h, stride);
        blit::blit_to_bitmap(&src, src_w, h, actual.as_mut_ptr() as *mut c_void, dst_w, h, stride);
    }
    assert_eq!(actual, expected);
}

#[test]
fn fast_path_bytes_are_rgba_order() {
    // 锁死 hayro 的 PremulRgba8 内存布局与 Android ARGB_8888 (RGBA) 一致
    let px = [PremulRgba8 { r: 0x11, g: 0x22, b: 0x33, a: 0x44 }];
    let mut out = [0u8; 4];
    unsafe {
        blit::blit_to_bitmap(&px, 1, 1, out.as_mut_ptr() as *mut c_void, 1, 1, 4);
    }
    assert_eq!(out, [0x11, 0x22, 0x33, 0x44]);
}
