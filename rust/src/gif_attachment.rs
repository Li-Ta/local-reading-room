//! GIF previews only: do not export files or execute PDF actions/rich media.
use super::{gif_core, note_panic, Doc};
use jni::objects::JClass;
use jni::sys::{jbyteArray, jint, jlong, jobjectArray};
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};

#[no_mangle]
pub extern "system" fn Java_com_rita_pdftool_RustBridge_nativeGifNames(
    mut env: JNIEnv,
    _cls: JClass,
    handle: jlong,
    page: jint,
) -> jobjectArray {
    catch_unwind(AssertUnwindSafe(|| {
        if handle == 0 {
            return None;
        }
        let doc = unsafe { &*(handle as *const Doc) };
        let list = gif_core::entries_from_pdf(doc.pdf, page);
        let array = env
            .new_object_array(
                list.len() as jint,
                "java/lang/String",
                jni::objects::JObject::null(),
            )
            .ok()?;
        for (i, (name, _)) in list.iter().enumerate() {
            let value = env.new_string(name).ok()?;
            env.set_object_array_element(&array, i as jint, &value)
                .ok()?;
            env.delete_local_ref(value).ok()?;
        }
        Some(array.into_raw())
    }))
    .unwrap_or_else(|_| {
        note_panic();
        None
    })
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_rita_pdftool_RustBridge_nativeGifBytes(
    env: JNIEnv,
    _cls: JClass,
    handle: jlong,
    page: jint,
    index: jint,
) -> jbyteArray {
    catch_unwind(AssertUnwindSafe(|| {
        if handle == 0 {
            return None;
        }
        let doc = unsafe { &*(handle as *const Doc) };
        let list = gif_core::entries_from_pdf(doc.pdf, page);
        let (_, stream) = list.get(usize::try_from(index).ok()?)?;
        let bytes = gif_core::data(stream)?;
        env.byte_array_from_slice(&bytes).ok().map(|a| a.into_raw())
    }))
    .unwrap_or_else(|_| {
        note_panic();
        None
    })
    .unwrap_or(std::ptr::null_mut())
}
