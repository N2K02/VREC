//! Structural preflight of a VREC backup sidecar before Android's recursive
//! JSON parser. Keep the existing format/JSON semantics and crypto untouched.
//! Local metadata is borrowed for this call only: no allocation or retention.
use jni_sys::{jbyteArray,jint,jobject,JNIEnv,JNI_ABORT};
const MAX_BYTES: usize = 256*1024;
const VALID: jint = 0;
const TOO_DEEP: jint = 1;
const MALFORMED: jint = 2;

// Scan quoted runs eight bytes at a time; non-ASCII bytes are opaque, as in
// the previous Kotlin preflight. A candidate block is inspected bytewise.
fn special_at(bytes:&[u8])->usize {
    const LO:u64=0x0101_0101_0101_0101;
    const HI:u64=0x8080_8080_8080_8080;
    fn has_zero(x:u64)->bool { x.wrapping_sub(LO)&!x&HI!=0 }
    let mut chunks=bytes.chunks_exact(8);
    for (i,block) in chunks.by_ref().enumerate(){
        let word=u64::from_ne_bytes([block[0],block[1],block[2],block[3],block[4],block[5],block[6],block[7]]);
        if has_zero(word^(u64::from(b'"')*LO))||has_zero(word^(u64::from(b'\\')*LO)) {
            if let Some(j)=block.iter().position(|&v|v==b'"'||v==b'\\'){return i*8+j;}
        }
    }
    let tail=chunks.remainder();
    bytes.len()-tail.len()+tail.iter().position(|&v|v==b'"'||v==b'\\').unwrap_or(tail.len())
}

fn envelope(bytes: &[u8]) -> jint {
    if bytes.len()>MAX_BYTES {return MALFORMED;}
    let mut nesting=0usize;
    let mut i=0usize;
    while i<bytes.len() {
        let value=bytes[i];
        i+=1;
        match value {
            b'"'=>{
                loop {
                    i+=special_at(&bytes[i..]);
                    match bytes.get(i) {
                        Some(b'"')=>{i+=1; break;}
                        Some(b'\\') if i+1<bytes.len()=>{i+=2;}
                        _=>return MALFORMED,
                    }
                }
            }
            b'{'|b'['=>{
                nesting+=1;
                if nesting>32 {return TOO_DEEP;}
            }
            b'}'|b']'=>{
                if nesting==0 {return MALFORMED;}
                nesting-=1;
            }
            b','|b':'|b'+'|b'-'|b'.'|b'0'..=b'9'|
            b'e'|b'E'|b't'|b'r'|b'u'|b'f'|b'a'|b'l'|b's'|b'n'|
            b' '|b'\t'|b'\r'|b'\n'=>{},
            _=>return MALFORMED,
        }
    }
    if nesting!=0 {MALFORMED} else {VALID}
}

/// SAFETY: JNI supplies the thread-local environment and typed byte array. The
/// borrowed array elements may be copied by the JVM; release them unmodified
/// immediately, with JNI_ABORT. No JNI calls or blocking work during the scan.
#[no_mangle]
pub unsafe extern "system" fn Java_com_vrec_app_backup_NativeBackupMetadata_envelopeNative(
    env: *mut JNIEnv, _: jobject, bytes:jbyteArray, length:jint
)->jint {
    if env.is_null()||bytes.is_null()||length<0||length as usize>MAX_BYTES {return MALFORMED;}
    let table=unsafe{ &(**env).v1_2 };
    let actual=unsafe{(table.GetArrayLength)(env,bytes)};
    if unsafe{(table.ExceptionCheck)(env)}||actual<length||actual as usize>MAX_BYTES+1 {
        return -1;
    }
    if length==0 {return VALID;}
    let data=unsafe{(table.GetByteArrayElements)(env,bytes,std::ptr::null_mut())};
    if data.is_null(){return -1;}
    let result=envelope(unsafe{std::slice::from_raw_parts(data.cast::<u8>(),length as usize)});
    unsafe{(table.ReleaseByteArrayElements)(env,bytes,data,JNI_ABORT)};
    result
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn escaped_strings_and_unicode_are_opaque() {
        assert_eq!(envelope(br#"{"s":"[{}] \" quote \\ still quoted", "n": -1.0e+2}"#),VALID);
        assert_eq!(envelope("{\"s\":\"汉字😀\"}".as_bytes()),VALID);
        assert_eq!(envelope(b"{\"s\":\"\xff\"}"),VALID);
    }
    #[test]
    fn strict_bounds_and_invalid_tokens() {
        let mut d=vec![b'[';32]; d.extend([b']';32]);
        assert_eq!(envelope(&d),VALID);
        assert_eq!(envelope(&[b'[';33]),TOO_DEEP);
        assert_eq!(envelope(&[b' ';MAX_BYTES]),VALID);
        assert_eq!(envelope(&vec![b' ';MAX_BYTES+1]),MALFORMED);
        for x in [b"}".as_slice(),b"{/*x*/}",b"{'x':1}",b"{\"x",b"{\\",b"\0"]{
            assert_eq!(envelope(x),MALFORMED);
        }
        // A balanced lexical envelope is deliberately not a full JSON parser.
        assert_eq!(envelope(b"{]"),VALID);
    }
}
