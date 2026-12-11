//! JNI adapter for the desktop manifest parsers. Android owns all HTTP I/O.
use jni::{JNIEnv, objects::{JObject, JString}, sys::{jint, jobjectArray}};
use std::{panic::{catch_unwind, AssertUnwindSafe}, ptr};

#[unsafe(no_mangle)]
pub extern "system" fn Java_io_github_akaisin_musickioku_NativeRangeTransport_parseManifest(
    mut env: JNIEnv, _obj: JObject, format: jint, base: JString, text: JString,
) -> jobjectArray {
    catch_unwind(AssertUnwindSafe(|| {
        let base: String = env.get_string(&base).ok()?.into();
        let text: String = env.get_string(&text).ok()?.into();
        if text.len() > 1024 * 1024 {
            return None;
        }
        let (duration, segments) = match format {
            1 => {
                let parsed = crate::dash_manifest::parse_flac_mpd(&text, Some(&base)).ok()?;
                let mut segments = parsed.segments;
                if let Some(init) = parsed.init_url {
                    segments.insert(0, (0.0, init));
                } else if segments.len() != 1 {
                    return None;
                }
                (parsed.duration_ms, segments)
            }
            2 => {
                let url = url::Url::parse(&base).ok()?;
                let parsed = crate::hls::finished_playlist(&url, &text).ok()?;
                ((parsed.duration * 1000.0).round() as u64, parsed.segments)
            }
            _ => return None,
        };
        if !(1..=8192).contains(&segments.len()) || duration > 43_200_000 {
            return None;
        }
        let array = env.new_object_array((1 + 2 * segments.len()) as i32, "java/lang/String", JObject::null()).ok()?;
        let value = env.new_string(duration.to_string()).ok()?;
        env.set_object_array_element(&array, 0, &value).ok()?;
        env.delete_local_ref(value).ok()?;
        for (index, (start, url)) in segments.into_iter().enumerate() {
            let time = env.new_string(start.to_string()).ok()?;
            let url = env.new_string(url).ok()?;
            env.set_object_array_element(&array, (1 + 2 * index) as i32, &time).ok()?;
            env.set_object_array_element(&array, (2 + 2 * index) as i32, &url).ok()?;
            env.delete_local_ref(time).ok()?;
            env.delete_local_ref(url).ok()?;
        }
        Some(array.into_raw())
    })).ok().flatten().unwrap_or(ptr::null_mut())
}
