//! Bounded, language-independent ranker. JVM retains Unicode normalization,
//! utterance boundaries, exact Math.log score calculation and original text.
//! Only precomputed scores and local sorted integer word IDs enter Rust.
use jni_sys::{jdoubleArray, jint, jintArray, jobject, JNIEnv};

const MAX_SENTENCES: usize = 4096;
const MAX_TERMS: usize = 65536;
const MAX_SUMMARY: usize = 3;

fn similar(a: &[i32], b: &[i32]) -> bool {
    if a.is_empty() || b.is_empty() { return false; }
    // Strictly greater than 70%; the bounded integer counts cannot overflow.
    let required = a.len().min(b.len()) * 7 / 10 + 1;
    let (mut i, mut j, mut common) = (0, 0, 0);
    while i < a.len() && j < b.len() {
        match a[i].cmp(&b[j]) {
            std::cmp::Ordering::Less => i += 1,
            std::cmp::Ordering::Greater => j += 1,
            std::cmp::Ordering::Equal => {
                common += 1;
                if common == required { return true; }
                i += 1;
                j += 1;
            }
        }
    }
    false
}

pub fn rank(offsets: &[i32], terms: &[i32], scores: &[f64]) -> Option<([i32; MAX_SUMMARY], usize)> {
    let n = scores.len();
    if n > MAX_SENTENCES || terms.len() > MAX_TERMS || offsets.len() != n + 1
        || offsets.first() != Some(&0) || offsets.last().copied()? != terms.len() as i32
        || offsets.windows(2).any(|p| p[0] < 0 || p[0] > p[1] || p[1] as usize > terms.len())
        || terms.iter().any(|&t| t < 0 || t as usize >= MAX_TERMS)
        || scores.iter().any(|&s| !(s == f64::NEG_INFINITY || s.is_finite() && s >= 0.0)) {
        return None;
    }
    for row in offsets.windows(2) {
        if terms[row[0] as usize..row[1] as usize].windows(2).any(|v| v[0] >= v[1]) {
            return None;
        }
    }
    let mut indices = Vec::new();
    indices.try_reserve_exact(n).ok()?;
    indices.extend((0..n).filter(|&i| scores[i].is_finite()));
    indices.sort_unstable_by(|&a,&b| scores[b].total_cmp(&scores[a]).then(a.cmp(&b)));
    let mut picked = [0; MAX_SUMMARY];
    let mut count = 0;
    let row = |i: usize| &terms[offsets[i] as usize..offsets[i+1] as usize];
    for index in indices {
        if !picked[..count].iter().any(|&p| similar(row(p as usize), row(index))) {
            picked[count] = index as i32;
            count += 1;
            if count == MAX_SUMMARY { break; }
        }
    }
    picked[..count].sort_unstable();
    Some((picked, count))
}

fn zeroed<T: Copy>(len: usize, value: T) -> Option<Vec<T>> {
    let mut v = Vec::new();
    v.try_reserve_exact(len).ok()?;
    v.resize(len, value);
    Some(v)
}

/// SAFETY: Java provides non-null typed primitive arrays and a thread-local JNI
/// environment. Validate all sizes before allocation; copy, do not pin arrays.
/// No original words, strings, paths, identifiers or recordings cross FFI.
#[no_mangle]
pub unsafe extern "system" fn Java_com_vrec_app_transcript_NativeInsightRanker_rankNative(
    env: *mut JNIEnv, _: jobject, offsets: jintArray, terms: jintArray,
    scores: jdoubleArray, output: jintArray
) -> jint {
    if env.is_null() || offsets.is_null() || terms.is_null() || scores.is_null() || output.is_null() { return -1; }
    let table = unsafe { &(**env).v1_2 };
    let ol = unsafe { (table.GetArrayLength)(env, offsets) };
    let tl = unsafe { (table.GetArrayLength)(env, terms) };
    let sl = unsafe { (table.GetArrayLength)(env, scores) };
    let out_len = unsafe { (table.GetArrayLength)(env, output) };
    if unsafe { (table.ExceptionCheck)(env) } || sl < 0 || sl as usize > MAX_SENTENCES ||
        ol != sl + 1 || tl < 0 || tl as usize > MAX_TERMS || out_len != MAX_SUMMARY as jint {
        return -1;
    }
    let Some(mut o) = zeroed(ol as usize, 0i32) else { return -1; };
    let Some(mut t) = zeroed(tl as usize, 0i32) else { return -1; };
    let Some(mut s) = zeroed(sl as usize, 0f64) else { return -1; };
    unsafe { (table.GetIntArrayRegion)(env, offsets, 0, ol, o.as_mut_ptr()) };
    if unsafe { (table.ExceptionCheck)(env) } { return -1; }
    if tl > 0 { unsafe { (table.GetIntArrayRegion)(env, terms, 0, tl, t.as_mut_ptr()) }; }
    if unsafe { (table.ExceptionCheck)(env) } { return -1; }
    if sl > 0 { unsafe { (table.GetDoubleArrayRegion)(env, scores, 0, sl, s.as_mut_ptr()) }; }
    if unsafe { (table.ExceptionCheck)(env) } { return -1; }
    let Some((picked,count)) = rank(&o,&t,&s) else { return -1; };
    unsafe { (table.SetIntArrayRegion)(env, output, 0, MAX_SUMMARY as jint, picked.as_ptr()) };
    if unsafe { (table.ExceptionCheck)(env) } { return -1; }
    count as jint
}

#[cfg(test)]
mod tests {
    use super::*;
    fn previous_similar(a: &[i32], b: &[i32]) -> bool {
        if a.is_empty() || b.is_empty() { return false; }
        let (mut i, mut j, mut common) = (0, 0, 0);
        while i < a.len() && j < b.len() {
            match a[i].cmp(&b[j]) {
                std::cmp::Ordering::Less => i += 1,
                std::cmp::Ordering::Greater => j += 1,
                std::cmp::Ordering::Equal => { common += 1; i += 1; j += 1; }
            }
        }
        // Exactly the strict >70% overlap on bounded integer counts.
        common * 10 > a.len().min(b.len()) * 7
    }
    #[test]
    fn early_overlap_matches_full_intersection() {
        let rows: Vec<Vec<i32>> = (0u32..256).map(|mask| {
            (0..8).filter(|&i| mask & (1u32 << i) != 0).collect()
        }).collect();
        for a in &rows {
            for b in &rows {
                assert_eq!(similar(a,b), previous_similar(a,b));
            }
        }
        let a: Vec<i32> = (0..MAX_TERMS as i32).collect();
        for n in [1, 10, 99, 100, 1024, MAX_TERMS] {
            let b = &a[..n];
            assert_eq!(similar(&a,b), previous_similar(&a,b));
            let c: Vec<i32> = (0..n as i32).map(|i| i*2).collect();
            assert_eq!(similar(b,&c), previous_similar(b,&c));
        }
    }
    #[test]
    fn score_ties_and_exact_overlap_boundary() {
        // 70% overlap is accepted; >70% rejected. Higher score first, ties chronological.
        let a: Vec<i32> = (0..10).collect();
        let b: Vec<i32> = (0..7).chain(10..13).collect();
        let c: Vec<i32> = (0..8).chain(20..22).collect();
        assert!(!similar(&a,&b));
        assert!(similar(&a,&c));
        let t: Vec<i32> = a.into_iter().chain(b).chain(c).chain(30..40).collect();
        let (out,count) = rank(&[0,10,20,30,40],&t,&[2.0,2.0,1.0,3.0]).unwrap();
        assert_eq!(&out[..count], &[0,1,3]);
    }
    #[test]
    fn malformed_rejected_and_empty_is_valid() {
        assert_eq!(rank(&[0],&[],&[]), Some(([0;3],0)));
        assert!(rank(&[0,2],&[2,1],&[1.0]).is_none());
        assert!(rank(&[0,2],&[2,2],&[1.0]).is_none());
        assert!(rank(&[0,3],&[0,1],&[1.0]).is_none());
        assert!(rank(&[0,1],&[-1],&[1.0]).is_none());
        assert!(rank(&[0,0],&[],&[f64::NAN]).is_none());
        assert!(rank(&[0,0],&[],&[f64::INFINITY]).is_none());
        assert_eq!(rank(&[0,0],&[],&[f64::NEG_INFINITY]), Some(([0;3],0)));
    }
}
