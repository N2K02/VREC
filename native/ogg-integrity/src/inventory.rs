//! Bounded numeric metadata inventory. No names, paths, call content,
//! permissions, filesystem access or deletion operations cross this module.
use jni_sys::{jint, jintArray, jlong, jlongArray, jobject, JNIEnv};

const MAX_ROWS: usize = 16_384;
const FIELDS: usize = 2;
const DAY_MS: i64 = 86_400_000;

fn zeroed<T: Copy>(len: usize, value: T) -> Option<Vec<T>> {
    let mut out = Vec::new();
    out.try_reserve_exact(len).ok()?;
    out.resize(len, value);
    Some(out)
}

fn summary(keys: &[i64]) -> Option<[i64; 3]> {
    if keys.len() % FIELDS != 0 || keys.len() / FIELDS > MAX_ROWS {
        return None;
    }
    let mut duration = 0i64;
    let mut bytes = 0i64;
    let mut unknown = 0i64;
    for row in keys.chunks_exact(FIELDS) {
        duration = duration.saturating_add(row[0].max(0));
        bytes = bytes.saturating_add(row[1].max(0));
        if row[0] <= 0 {
            unknown = 1;
        }
    }
    Some([duration, bytes, unknown])
}

/// Advisory only; Kotlin checks the same current eligibility and fresh file
/// identity before any authorized move. Preserve JVM signed-long behavior,
/// including deliberately unusual synthetic clock extrema and exact cutoff.
fn retention(keys: &[i64], days: i32, now: i64, out: &mut [i32]) -> Option<usize> {
    if keys.len() % FIELDS != 0
        || keys.len() / FIELDS > MAX_ROWS
        || out.len() != keys.len() / FIELDS
        || ![0, 30, 90, 180, 365].contains(&days)
    {
        return None;
    }
    let cutoff = now.wrapping_sub(i64::from(days) * DAY_MS);
    let mut used = 0;
    for (id, row) in keys.chunks_exact(FIELDS).enumerate() {
        if row[1] != 0 && row[1] != 1 {
            return None;
        }
        if days != 0 && row[1] == 0 && row[0] > 0 && row[0] < cutoff {
            out[used] = id as i32;
            used += 1;
        }
    }
    Some(used)
}

/// SAFETY: synchronous owned JNI call; only bounded primitive-array region
/// copies, never pinned Java memory, no references escape. Output shape is
/// validated before touching it; all heap reservations are fallible.
#[no_mangle]
pub unsafe extern "system" fn Java_com_vrec_app_recording_NativeRecordingInventory_summarizeNative(
    env: *mut JNIEnv,
    _: jobject,
    keys: jlongArray,
    output: jlongArray,
) -> jint {
    if env.is_null() || keys.is_null() || output.is_null() {
        return -1;
    }
    let table = unsafe { &(**env).v1_2 };
    let len = unsafe { (table.GetArrayLength)(env, keys) };
    let out_len = unsafe { (table.GetArrayLength)(env, output) };
    if unsafe { (table.ExceptionCheck)(env) }
        || len < 0
        || len as usize > MAX_ROWS * FIELDS
        || len as usize % FIELDS != 0
        || out_len != 3
    {
        return -1;
    }
    let Some(mut input) = zeroed(len as usize, 0i64) else {
        return -1;
    };
    if len > 0 {
        unsafe { (table.GetLongArrayRegion)(env, keys, 0, len, input.as_mut_ptr()) };
    }
    if unsafe { (table.ExceptionCheck)(env) } {
        return -1;
    }
    let Some(totals) = summary(&input) else {
        return -1;
    };
    unsafe { (table.SetLongArrayRegion)(env, output, 0, 3, totals.as_ptr()) };
    if unsafe { (table.ExceptionCheck)(env) } { -1 } else { 3 }
}

/// SAFETY: same bounded JNI-region ownership contract as summarizeNative.
/// Nothing from this function constitutes authority to delete a file.
#[no_mangle]
pub unsafe extern "system" fn Java_com_vrec_app_recording_NativeRecordingInventory_retentionNative(
    env: *mut JNIEnv,
    _: jobject,
    keys: jlongArray,
    days: jint,
    now: jlong,
    output: jintArray,
) -> jint {
    if env.is_null() || keys.is_null() || output.is_null() {
        return -1;
    }
    let table = unsafe { &(**env).v1_2 };
    let len = unsafe { (table.GetArrayLength)(env, keys) };
    let out_len = unsafe { (table.GetArrayLength)(env, output) };
    if unsafe { (table.ExceptionCheck)(env) }
        || len < 0
        || len as usize > MAX_ROWS * FIELDS
        || len as usize % FIELDS != 0
        || out_len != len / FIELDS as jint
    {
        return -1;
    }
    let Some(mut input) = zeroed(len as usize, 0i64) else {
        return -1;
    };
    let Some(mut result) = zeroed(out_len as usize, 0i32) else {
        return -1;
    };
    if len > 0 {
        unsafe { (table.GetLongArrayRegion)(env, keys, 0, len, input.as_mut_ptr()) };
    }
    if unsafe { (table.ExceptionCheck)(env) } {
        return -1;
    }
    let Some(used) = retention(&input, days, now, &mut result) else {
        return -1;
    };
    if used > 0 {
        unsafe { (table.SetIntArrayRegion)(env, output, 0, used as jint, result.as_ptr()) };
    }
    if unsafe { (table.ExceptionCheck)(env) } { -1 } else { used as jint }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn totals_saturate_and_ignore_negative_values() {
        assert_eq!(summary(&[]), Some([0, 0, 0]));
        assert_eq!(summary(&[19, 100, 1, 2]), Some([20, 102, 0]));
        assert_eq!(summary(&[i64::MAX, 13, i64::MIN, i64::MAX, 4, 3]), Some([i64::MAX, i64::MAX, 1]));
        assert_eq!(summary(&[0, -5, -1, 23]), Some([0, 23, 1]));
        assert_eq!(summary(&[0]), None);
        assert_eq!(summary(&vec![0; (MAX_ROWS + 1) * FIELDS]), None);
    }
    #[test]
    fn exact_opt_in_favorites_and_cutoff() {
        let now = 500 * DAY_MS;
        let cutoff = now - 30 * DAY_MS;
        let keys = [cutoff - 1, 0, cutoff, 0, cutoff - 1, 1, 0, 0, -1, 0, cutoff + 1, 0];
        let mut out = [0; 6];
        assert_eq!(retention(&keys, 30, now, &mut out), Some(1));
        assert_eq!(out[0], 0);
        assert_eq!(retention(&keys, 0, now, &mut out), Some(0));
        assert_eq!(retention(&keys, 7, now, &mut out), None);
        assert_eq!(retention(&[1, 2], 30, now, &mut [0]), None);
        assert_eq!(retention(&[1, 0], 30, now, &mut []), None);
        assert_eq!(retention(&[], 30, now, &mut []), Some(0));
    }
    #[test]
    fn complete_maximum_rows_and_wrapping_clock_parity() {
        let keys: Vec<i64> = (0..MAX_ROWS).flat_map(|i| [1 + i as i64, (i % 3 == 0) as i64]).collect();
        let mut out = vec![0; MAX_ROWS];
        for now in [i64::MIN, -1, 0, 500 * DAY_MS, i64::MAX] {
            for days in [0, 30, 90, 180, 365] {
                let threshold = now.wrapping_sub(i64::from(days) * DAY_MS);
                let expected: Vec<i32> = keys.chunks_exact(2).enumerate()
                    .filter(|(_, row)| days != 0 && row[1] == 0 && row[0] > 0 && row[0] < threshold)
                    .map(|(id, _)| id as i32).collect();
                let used = retention(&keys, days, now, &mut out).unwrap();
                assert_eq!(&out[..used], expected);
            }
        }
        assert_eq!(retention(&vec![0; (MAX_ROWS + 1) * 2], 30, 0, &mut vec![0; MAX_ROWS + 1]), None);
    }
}
