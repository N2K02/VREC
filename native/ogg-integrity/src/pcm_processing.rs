//! Bounded, synchronous PCM domain engine for the app's own decoded audio.
//! Android owns MediaCodec buffers, recording/consent, lifecycle and playback.
//! No native state handles, files, device access, sample retention or logging.
use jni_sys::{jfloat, jfloatArray, jint, jlong, jlongArray, jobject, JNIEnv};
use std::ptr;

const RATE: u32 = 16_000;
const MAX_BYTES: usize = 1024 * 1024;
const MAX_HELD: usize = 32;
const MAX_OUTPUT: usize = 1_048_576;
const MAX_POSITION: i64 = 1 << 48;

#[derive(Clone, Copy)]
enum Encoding { Short, Float }
impl Encoding {
    fn of(code: jint) -> Option<Self> { match code { 0 => Some(Self::Short), 1 => Some(Self::Float), _ => None } }
    fn width(self) -> usize { match self { Self::Short => 2, Self::Float => 4 } }
    fn sample(self, bytes: &[u8]) -> Option<f32> {
        let x = match self {
            Self::Short => i16::from_le_bytes(bytes.try_into().ok()?) as f32 / 32768.0,
            Self::Float => f32::from_le_bytes(bytes.try_into().ok()?),
        };
        x.is_finite().then_some(x)
    }
}
struct Batch {
    output: Vec<f32>,
    tail: [f32; MAX_HELD],
    held_len: usize,
    held_start: i64,
    next: i64,
}

fn resample(bytes: &[u8], encoding: Encoding, rate: u32, channels: usize,
    held: &[f32], held_start: i64, next_output: i64) -> Option<Batch> {
    if bytes.len() > MAX_BYTES || !(8_000..=192_000).contains(&rate)
        || !(1..=8).contains(&channels) || held.len() > MAX_HELD
        || !(0..=MAX_POSITION).contains(&held_start) || !(0..=MAX_POSITION).contains(&next_output)
        || held.iter().any(|x| !x.is_finite()) { return None; }
    let width = encoding.width();
    let frame_bytes = channels.checked_mul(width)?;
    let frames = bytes.len() / frame_bytes;
    let total = held.len().checked_add(frames)?;
    let mut mono = Vec::new();
    mono.try_reserve_exact(total).ok()?;
    mono.extend_from_slice(held);
    for frame in bytes.chunks_exact(frame_bytes) {
        let mut sum = 0.0f32;
        for sample in frame.chunks_exact(width) {
            sum += encoding.sample(sample)?;
        }
        let value = sum / channels as f32;
        if !value.is_finite() { return None; }
        mono.push(value);
    }
    let mut tail = [0.0; MAX_HELD];
    if rate == RATE {
        return Some(Batch { output: mono, tail, held_len: 0, held_start, next: next_output });
    }
    let available = held_start.checked_add(total as i64)?;
    if available > MAX_POSITION { return None; }
    let step = rate as f64 / RATE as f64;
    let estimate = ((available as f64 / step) - next_output as f64).max(0.0);
    if !estimate.is_finite() || estimate >= MAX_OUTPUT as f64 { return None; }
    let capacity = estimate as usize + 1;
    let mut output = Vec::new();
    output.try_reserve_exact(capacity).ok()?;
    let mut next = next_output;
    let at = |index: i64| -> Option<f32> {
        let relative = index.checked_sub(held_start)?;
        mono.get(usize::try_from(relative).ok()?).copied()
    };
    loop {
        let from = next as f64 * step;
        let to = from + step.max(1.0);
        if to + 1.0 > available as f64 || output.len() == capacity { break; }
        if from < held_start as f64 || !from.is_finite() || !to.is_finite() { return None; }
        let value = if step > 1.0 {
            // Match the existing overlap-weighted arithmetic (no changed filter,
            // no rounded time step, no fused gain or interpolation).
            let mut sum = 0.0f64;
            let mut position = from;
            while position < to {
                let index = position as i64;
                let end = to.min(index as f64 + 1.0);
                if end <= position { return None; }
                sum += at(index)? as f64 * (end - position);
                position = end;
            }
            (sum / (to - from)) as f32
        } else {
            let index = from as i64;
            let part = (from - index as f64) as f32;
            at(index)? * (1.0f32 - part) + at(index.checked_add(1)?)? * part
        };
        if !value.is_finite() { return None; }
        output.push(value);
        next = next.checked_add(1)?;
        if next > MAX_POSITION { return None; }
    }
    let keep_from = ((next as f64 * step) as i64).clamp(held_start, available);
    let retained = mono.get(usize::try_from(keep_from - held_start).ok()?..)?;
    if retained.len() > MAX_HELD { return None; }
    tail[..retained.len()].copy_from_slice(retained);
    Some(Batch { output, tail, held_len: retained.len(), held_start: keep_from, next })
}

fn peak(bytes: &[u8], encoding: Encoding) -> Option<f32> {
    if bytes.len() > MAX_BYTES { return None; }
    let width = encoding.width();
    let samples = bytes.len() / width;
    let step = (samples / 256).max(1);
    match encoding {
        Encoding::Short => {
            // PCM16 magnitudes are exactly representable in f32. Reduce
            // in integer space, including -32768, then normalize once.
            let mut result = 0u16;
            for sample in bytes.chunks_exact(2).step_by(step) {
                let value = i16::from_le_bytes([sample[0], sample[1]]);
                result = result.max(value.unsigned_abs());
            }
            Some(result as f32 / 32768.0)
        }
        Encoding::Float => {
            let mut result = 0.0f32;
            for sample in bytes.chunks_exact(width).step_by(step) {
                result = result.max(encoding.sample(sample)?.abs().min(1.0));
            }
            Some(result)
        }
    }
}

/// SAFETY: JVM provides valid JNI environment and synchronous direct buffer.
/// Validate capacity, offset, size and typed array lengths before borrowing
/// exactly the requested region. No address, reference or audio is retained.
/// Kotlin commits state only after non-null result and validated metadata.
#[no_mangle]
pub unsafe extern "system" fn Java_com_vrec_app_transcript_NativePcmProcessing_resampleNative(
    env: *mut JNIEnv, _: jobject, input: jobject, offset: jint, size: jint,
    code: jint, rate: jint, channels: jint, held: jfloatArray, held_start: jlong,
    next: jlong, tail: jfloatArray, state: jlongArray,
) -> jfloatArray {
    let fail = ptr::null_mut();
    if env.is_null() || input.is_null() || held.is_null() || tail.is_null() || state.is_null()
        || offset < 0 || size < 0 || size as usize > MAX_BYTES || rate < 0 || channels < 0 { return fail; }
    let Some(encoding) = Encoding::of(code) else { return fail; };
    let table = unsafe { &(**env).v1_4 };
    let capacity = unsafe { (table.GetDirectBufferCapacity)(env, input) };
    let address = unsafe { (table.GetDirectBufferAddress)(env, input) };
    let held_len = unsafe { (table.GetArrayLength)(env, held) };
    let tail_len = unsafe { (table.GetArrayLength)(env, tail) };
    let state_len = unsafe { (table.GetArrayLength)(env, state) };
    if unsafe { (table.ExceptionCheck)(env) } || capacity < 0 || address.is_null()
        || i64::from(offset) + i64::from(size) > capacity
        || held_len < 0 || held_len as usize > MAX_HELD
        || tail_len != MAX_HELD as jint || state_len != 3 { return fail; }
    let mut held_copy = [0.0f32; MAX_HELD];
    if held_len > 0 {
        unsafe { (table.GetFloatArrayRegion)(env, held, 0, held_len, held_copy.as_mut_ptr()) };
        if unsafe { (table.ExceptionCheck)(env) } { return fail; }
    }
    let bytes = unsafe { std::slice::from_raw_parts(address.cast::<u8>().add(offset as usize), size as usize) };
    let Some(batch) = resample(bytes, encoding, rate as u32, channels as usize,
        &held_copy[..held_len as usize], held_start, next) else { return fail; };
    let count = batch.output.len() as jint;
    let output = unsafe { (table.NewFloatArray)(env, count) };
    if output.is_null() || unsafe { (table.ExceptionCheck)(env) } { return fail; }
    if count > 0 {
        unsafe { (table.SetFloatArrayRegion)(env, output, 0, count, batch.output.as_ptr()) };
        if unsafe { (table.ExceptionCheck)(env) } { return fail; }
    }
    let meta = [batch.held_start, batch.next, batch.held_len as i64];
    // Scratch arrays are caller-owned. Publish state last and only after the
    // output has been made. A failure never commits state in Kotlin.
    if batch.held_len > 0 {
        unsafe { (table.SetFloatArrayRegion)(env, tail, 0, batch.held_len as jint, batch.tail.as_ptr()) };
        if unsafe { (table.ExceptionCheck)(env) } { return fail; }
    }
    unsafe { (table.SetLongArrayRegion)(env, state, 0, 3, meta.as_ptr()) };
    if unsafe { (table.ExceptionCheck)(env) } { return fail; }
    output
}

/// SAFETY: same checked synchronous direct buffer contract as resampleNative.
#[no_mangle]
pub unsafe extern "system" fn Java_com_vrec_app_transcript_NativePcmProcessing_peakNative(
    env: *mut JNIEnv, _: jobject, input: jobject, offset: jint, size: jint, code: jint,
) -> jfloat {
    if env.is_null() || input.is_null() || offset < 0 || size < 0 || size as usize > MAX_BYTES { return -1.0; }
    let Some(encoding) = Encoding::of(code) else { return -1.0; };
    let table = unsafe { &(**env).v1_4 };
    let capacity = unsafe { (table.GetDirectBufferCapacity)(env, input) };
    let address = unsafe { (table.GetDirectBufferAddress)(env, input) };
    if unsafe { (table.ExceptionCheck)(env) } || capacity < 0 || address.is_null()
        || i64::from(offset) + i64::from(size) > capacity { return -1.0; }
    let bytes = unsafe { std::slice::from_raw_parts(address.cast::<u8>().add(offset as usize), size as usize) };
    peak(bytes, encoding).unwrap_or(-1.0)
}

#[cfg(test)]
mod tests {
    use super::*;
    fn pcm(values: &[i16]) -> Vec<u8> { values.iter().flat_map(|x| x.to_le_bytes()).collect() }
    fn peak_reference(bytes: &[u8], encoding: Encoding) -> Option<f32> {
        if bytes.len() > MAX_BYTES { return None; }
        let width = encoding.width();
        let samples = bytes.len() / width;
        let step = (samples / 256).max(1);
    let mut result = 0.0f32;
    for sample in bytes.chunks_exact(width).step_by(step) {
        result = result.max(encoding.sample(sample)?.abs().min(1.0));
    }
    Some(result)
    }
    #[test]
    fn integer_pcm_peak_matches_float_reference_exactly() {
        for value in i16::MIN..=i16::MAX {
            let bytes=value.to_le_bytes();
            assert_eq!(peak(&bytes, Encoding::Short).map(f32::to_bits),
                peak_reference(&bytes, Encoding::Short).map(f32::to_bits));
        }
        let mut seed=31u32;
        for n in [0,1,2,3,255,256,257,511,512,513,1024,4097,MAX_BYTES-1,MAX_BYTES] {
            let bytes:Vec<u8>=(0..n).map(|_|{
                seed=seed.wrapping_mul(1664525).wrapping_add(1013904223);
                (seed>>24) as u8
            }).collect();
            assert_eq!(peak(&bytes, Encoding::Short).map(f32::to_bits),
                peak_reference(&bytes, Encoding::Short).map(f32::to_bits));
            assert_eq!(peak(&bytes, Encoding::Float).map(f32::to_bits),
                peak_reference(&bytes, Encoding::Float).map(f32::to_bits));
        }
    }
    #[test]
    fn stereo_exact_and_silence() {
        let b = resample(&pcm(&[32767, -32768, 16384, 16384, 0, 0, 123]), Encoding::Short,
            16000, 2, &[], 0, 0).unwrap();
        assert_eq!(b.output, vec![-1.0/65536.0, 0.5, 0.0]);
        assert_eq!(b.held_len, 0);
        assert_eq!(peak(&pcm(&[-32768, 0]), Encoding::Short), Some(1.0));
    }
    #[test]
    fn split_chunks_match_contiguous_for_all_rates() {
        let raw: Vec<i16> = (0..3000).map(|i| ((i * 173) % 65536 - 32768) as i16).collect();
        for rate in [8000, 11025, 16000, 22050, 44100, 48000, 192000] {
            let full = resample(&pcm(&raw), Encoding::Short, rate, 2, &[], 0, 0).unwrap();
            let mut output = Vec::new();
            let mut tail = [0.; MAX_HELD];
            let (mut length, mut start, mut next) = (0, 0, 0);
            for chunk in raw.chunks(34) {
                let b = resample(&pcm(chunk), Encoding::Short, rate, 2, &tail[..length], start, next).unwrap();
                output.extend(b.output);
                tail = b.tail; length = b.held_len; start = b.held_start; next = b.next;
            }
            assert_eq!(output, full.output, "rate {rate}");
            assert_eq!((length, start, next), (full.held_len, full.held_start, full.next));
        }
    }
    #[test]
    fn malformed_or_unsupported_state_never_panics() {
        assert!(resample(&[], Encoding::Short, 0, 2, &[], 0, 0).is_none());
        assert!(resample(&[], Encoding::Short, 48000, 0, &[], 0, 0).is_none());
        assert!(resample(&[], Encoding::Short, 48000, 2, &[0.; 33], 0, 0).is_none());
        assert!(resample(&[0; 4], Encoding::Short, 48000, 2, &[], i64::MAX, 0).is_none());
        assert!(resample(&f32::NAN.to_le_bytes(), Encoding::Float, 16000, 1, &[], 0, 0).is_none());
        assert!(peak(&f32::INFINITY.to_le_bytes(), Encoding::Float).is_none());
        assert!(peak(&vec![0; MAX_BYTES+1], Encoding::Short).is_none());
    }
}

// A 72-window waveform is a sparse preview. Only report low sampled
// amplitude if every window yielded usable PCM. Never infer a failed call.
#[no_mangle]
pub extern "system" fn Java_com_vrec_app_transcript_NativePcmProcessing_quietPreviewNative(
    _env: *mut JNIEnv, _receiver: jobject, windows: jint, maximum: jfloat,
) -> jint {
    i32::from(quiet_preview(windows, maximum))
}

fn quiet_preview(windows: i32, maximum: f32) -> bool {
    windows == 72 && (0.0..=0.001).contains(&maximum)
}

#[test]
fn quiet_preview_requires_complete_valid_sample_coverage() {
    for n in [-1, 0, 1, 71, 73, i32::MAX] {
        assert!(!quiet_preview(n, 0.0));
    }
    for invalid_or_audible in [-0.1, f32::NAN, f32::INFINITY, 0.0011, 1.0] {
        assert!(!quiet_preview(72, invalid_or_audible));
    }
    assert!(quiet_preview(72, 0.0));
    assert!(quiet_preview(72, 0.001));
}
