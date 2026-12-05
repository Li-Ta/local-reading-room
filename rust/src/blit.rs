//! 位图拷贝与 ARGB_8888 打包（由 lib.rs 与 tests/blit_test.rs 共用，确保单测覆盖生产实现）。
use hayro::vello_cpu::color::PremulRgba8;
use std::os::raw::c_void;

#[inline]
pub(crate) fn pack_argb8888(px: &PremulRgba8) -> u32 {
    (px.r as u32)
        | ((px.g as u32) << 8)
        | ((px.b as u32) << 16)
        | ((px.a as u32) << 24)
}

/// 把 pixmap 拷进 Android 位图，剩余区域填白。
///
/// # Safety
/// `addr` 必须指向至少 `dst_h * stride` 字节的可写内存，且 `stride >= dst_w * 4`。
pub(crate) unsafe fn blit_to_bitmap(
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

    if copy_w == src_w && copy_w == dst_w {
        let row_bytes = copy_w * 4;
        let src_bytes = src.as_ptr() as *const u8;
        if stride == row_bytes {
            std::ptr::copy_nonoverlapping(src_bytes, base, row_bytes * copy_h);
        } else {
            for y in 0..copy_h {
                std::ptr::copy_nonoverlapping(
                    src_bytes.add(y * row_bytes),
                    base.add(y * stride),
                    row_bytes,
                );
            }
        }
        for y in copy_h..dst_h {
            let dst_row = base.add(y * stride) as *mut u32;
            for x in 0..dst_w {
                *dst_row.add(x) = 0xFFFF_FFFF;
            }
        }
        return;
    }

    for y in 0..copy_h {
        let src_row = y * src_w;
        let dst_row = base.add(y * stride) as *mut u32;
        for x in 0..copy_w {
            *dst_row.add(x) = pack_argb8888(&src[src_row + x]);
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
