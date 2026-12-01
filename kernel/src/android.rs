use crate::audio::LosslessFrames;
use jni::{
    objects::{JByteArray, JByteBuffer, JObject},
    sys::{jboolean, jint, jlong},
    JNIEnv,
};
use std::{
    panic::{catch_unwind, AssertUnwindSafe},
    slice,
};

#[no_mangle]
extern "system" fn Java_app_blocks_NativeDownload_plan(
    env: JNIEnv<'_>,
    _: JObject<'_>,
    status: jint,
    range: JByteArray<'_>,
    length: jlong,
    offset: jlong,
    total: jlong,
) -> jni::sys::jlongArray {
    catch_unwind(AssertUnwindSafe(|| {
        if env.get_array_length(&range).ok()? > 128 {
            return None;
        }
        let range = env.convert_byte_array(&range).ok()?;
        let plan = crate::transfer::response_plan(
            u16::try_from(status).ok()?,
            std::str::from_utf8(&range).ok()?,
            u64::try_from(length).ok(),
            u64::try_from(offset).ok()?,
            u64::try_from(total).ok(),
        )?;
        let values = [
            plan.offset as jlong,
            plan.body_bytes.map(|v| v as jlong).unwrap_or(-1),
            plan.total_bytes.map(|v| v as jlong).unwrap_or(-1),
        ];
        let result = env.new_long_array(values.len() as jint).ok()?;
        env.set_long_array_region(&result, 0, &values).ok()?;
        Some(result.into_raw())
    }))
    .ok()
    .flatten()
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
extern "system" fn Java_app_blocks_NativeFlac_open(
    env: JNIEnv<'_>,
    _: JObject<'_>,
    configuration: JByteArray<'_>,
    apple_lossless: jboolean,
) -> jlong {
    catch_unwind(AssertUnwindSafe(|| {
        let len = env.get_array_length(&configuration).ok()?;
        if (apple_lossless != 0 && !matches!(len, 24 | 48)) || (apple_lossless == 0 && len != 34) {
            return None;
        }
        let bytes = env.convert_byte_array(&configuration).ok()?;
        let decoder = if apple_lossless != 0 {
            LosslessFrames::alac(&bytes)
        } else {
            LosslessFrames::new(&bytes)
        }
        .ok()?;
        Some(Box::into_raw(Box::new(decoder)) as jlong)
    }))
    .ok()
    .flatten()
    .unwrap_or(0)
}

#[no_mangle]
extern "system" fn Java_app_blocks_NativeFlac_decodeFrame(
    env: JNIEnv<'_>,
    _: JObject<'_>,
    handle: jlong,
    input: JByteBuffer<'_>,
    offset: jint,
    length: jint,
    output: JByteBuffer<'_>,
    reset: jboolean,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| {
        let offset = usize::try_from(offset).ok()?;
        let length = usize::try_from(length).ok()?;
        if handle == 0
            || !(1..=16 * 1024 * 1024).contains(&length)
            || offset.checked_add(length)? > env.get_direct_buffer_capacity(&input).ok()?
        {
            return None;
        }
        let input = env.get_direct_buffer_address(&input).ok()?;
        let capacity = env.get_direct_buffer_capacity(&output).ok()?;
        let output = env.get_direct_buffer_address(&output).ok()?;
        let start = (input as usize).checked_add(offset)?;
        let output_start = output as usize;
        if !(1..=8 * 1024 * 1024).contains(&capacity)
            || (start < output_start.checked_add(capacity)?
                && output_start < start.checked_add(length)?)
        {
            return None;
        }

        // Media3 lends distinct direct buffers on its decoder thread. release() joins
        // that thread before reclaiming the handle, and these slices never escape this call.
        let decoder = unsafe { &mut *(handle as *mut LosslessFrames) };
        if reset != 0 {
            decoder.reset();
        }
        let encoded = unsafe { slice::from_raw_parts(input.add(offset), length) };
        let decoded = unsafe { slice::from_raw_parts_mut(output, capacity) };
        jint::try_from(decoder.decode(encoded, decoded).ok()?).ok()
    }))
    .ok()
    .flatten()
    .unwrap_or(-1)
}

#[no_mangle]
extern "system" fn Java_app_blocks_NativeFlac_close(_: JNIEnv<'_>, _: JObject<'_>, handle: jlong) {
    if handle != 0 {
        // The Kotlin decoder owns the pointer allocated by open() and closes it once.
        unsafe { drop(Box::from_raw(handle as *mut LosslessFrames)) };
    }
}

#[no_mangle]
extern "system" fn Java_app_blocks_NativeFlac_inspect(
    mut env: JNIEnv<'_>,
    _: JObject<'_>,
    fd: jint,
) -> jni::sys::jobjectArray {
    catch_unwind(AssertUnwindSafe(|| {
        if fd < 0 {
            return None;
        }
        // Open a separate file description so inspection owns its seek offset.
        // The calling Android adapter keeps the granted descriptor open during this call.
        let source = std::fs::File::open(format!("/proc/self/fd/{fd}")).ok()?;
        if !source.metadata().ok()?.is_file() {
            return None;
        }
        let info = crate::audio::inspect(Box::new(source)).ok()?;
        let values = [
            Some(info.codec.to_string()),
            info.sample_rate.map(|v| v.to_string()),
            info.bits_per_sample.map(|v| v.to_string()),
            info.channels.map(|v| v.to_string()),
            info.lyrics,
            info.replay_gain
                .adjustment_db(false, 0.0)
                .map(|v| v.to_string()),
            info.replay_gain
                .album_db
                .and_then(|_| info.replay_gain.adjustment_db(true, 0.0))
                .map(|v| v.to_string()),
            (!info.cue_boundaries_us.is_empty()).then(|| {
                info.cue_boundaries_us
                    .iter()
                    .map(i64::to_string)
                    .collect::<Vec<_>>()
                    .join(",")
            }),
        ];
        let result = env
            .new_object_array(values.len() as jint, "java/lang/String", JObject::null())
            .ok()?;
        for (index, value) in values.into_iter().enumerate() {
            if let Some(value) = value {
                let text = env.new_string(value).ok()?;
                env.set_object_array_element(&result, index as jint, text)
                    .ok()?;
            }
        }
        Some(result.into_raw())
    }))
    .ok()
    .flatten()
    .unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
extern "system" fn Java_app_blocks_NativeFlac_verifyPackage(
    env: JNIEnv<'_>,
    _: JObject<'_>,
    key: JByteArray<'_>,
    records: JByteArray<'_>,
    signature: JByteArray<'_>,
) -> jboolean {
    let valid = catch_unwind(AssertUnwindSafe(|| {
        if env.get_array_length(&key).ok()? != 32
            || env.get_array_length(&signature).ok()? != 64
            || env.get_array_length(&records).ok()? > 150_000
        {
            return None;
        }
        let key = env.convert_byte_array(&key).ok()?;
        let records = env.convert_byte_array(&records).ok()?;
        let signature = env.convert_byte_array(&signature).ok()?;
        Some(crate::package::verify_key(&key, &records, &signature))
    }))
    .ok()
    .flatten()
    .unwrap_or(false);
    jboolean::from(valid)
}

#[no_mangle]
extern "system" fn Java_app_blocks_NativeBlockRuntime_supportsOfflineLyrics(
    _: JNIEnv<'_>,
    _: JObject<'_>,
) -> jboolean {
    jboolean::from(cfg!(all(
        feature = "offline-modules",
        any(target_arch = "aarch64", target_arch = "x86_64")
    )))
}

#[cfg(all(
    feature = "offline-modules",
    any(target_arch = "aarch64", target_arch = "x86_64")
))]
#[no_mangle]
extern "system" fn Java_app_blocks_NativeBlockRuntime_lyrics(
    mut env: JNIEnv<'_>,
    _: JObject<'_>,
    component: JByteArray<'_>,
    endpoint: jni::objects::JString<'_>,
    title: jni::objects::JString<'_>,
    artist: jni::objects::JString<'_>,
    album: jni::objects::JString<'_>,
    duration_ms: jlong,
) -> jni::sys::jbyteArray {
    use crate::module_host::{lyrics, Track, MAX_COMPONENT};
    catch_unwind(AssertUnwindSafe(|| {
        if usize::try_from(env.get_array_length(&component).ok()?).ok()? > MAX_COMPONENT {
            return None;
        }
        let component = env.convert_byte_array(&component).ok()?;
        let endpoint: String = env.get_string(&endpoint).ok()?.into();
        let title: String = env.get_string(&title).ok()?.into();
        let artist: String = env.get_string(&artist).ok()?.into();
        let album: String = env.get_string(&album).ok()?.into();
        let duration_ms = u64::try_from(duration_ms).ok().filter(|&value| value > 0);
        let result = lyrics(
            &component,
            &endpoint,
            Track {
                title: &title,
                artist: &artist,
                album: &album,
                duration_ms,
            },
        )
        .ok()??;
        let json = serde_json::to_vec(&result).ok()?;
        Some(env.byte_array_from_slice(&json).ok()?.into_raw())
    }))
    .ok()
    .flatten()
    .unwrap_or(std::ptr::null_mut())
}
