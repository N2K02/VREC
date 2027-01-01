//! Streaming integrity check for the single, app-generated Opus logical stream.
//! Ogg CRC detects accidental corruption, not authentication: the verified shell
//! transfer digest, durable publication and the Android readability check remain.
use std::io::{self, Read};

const HEADER: usize = 27;
const MAX_PAGE: usize = HEADER + 255 + 255 * 255;
const POLY: u32 = 0x04c11db7;
// Eight-slice CRC: process eight bytes at once with independent table
// lookups. The Ogg polynomial is non-reflected; Java's simple byte-at-a-time
// fallback and the independent fixture generator verify this optimization.
const fn tables() -> [[u32; 256]; 8] {
    let mut t = [[0u32; 256]; 8];
    let mut i = 0;
    while i < 256 {
        let mut r = (i as u32) << 24;
        let mut bit = 0;
        while bit < 8 {
            r = if r & 0x8000_0000 != 0 { (r << 1) ^ POLY } else { r << 1 };
            bit += 1;
        }
        t[0][i] = r;
        i += 1;
    }
    let mut slice = 1;
    while slice < 8 {
        i = 0;
        while i < 256 {
            let r = t[slice - 1][i];
            t[slice][i] = (r << 8) ^ t[0][(r >> 24) as usize];
            i += 1;
        }
        slice += 1;
    }
    t
}
static CRC_TABLE: [[u32; 256]; 8] = tables();

fn crc_update(mut r: u32, bytes: &[u8]) -> u32 {
    let mut blocks = bytes.chunks_exact(8);
    for block in &mut blocks {
        let q = r ^ u32::from_be_bytes([block[0], block[1], block[2], block[3]]);
        r = CRC_TABLE[7][(q >> 24) as usize]
            ^ CRC_TABLE[6][((q >> 16) & 255) as usize]
            ^ CRC_TABLE[5][((q >> 8) & 255) as usize]
            ^ CRC_TABLE[4][(q & 255) as usize]
            ^ CRC_TABLE[3][block[4] as usize]
            ^ CRC_TABLE[2][block[5] as usize]
            ^ CRC_TABLE[1][block[6] as usize]
            ^ CRC_TABLE[0][block[7] as usize];
    }
    for &b in blocks.remainder() {
        r = (r << 8) ^ CRC_TABLE[0][((r >> 24) as u8 ^ b) as usize];
    }
    r
}
fn crc(page: &[u8]) -> u32 {
    let r = crc_update(0, &page[..22]);
    let r = crc_update(r, &[0; 4]);
    crc_update(r, &page[26..])
}
fn le32(slice: &[u8]) -> u32 {
    u32::from_le_bytes([slice[0], slice[1], slice[2], slice[3]])
}
fn full(reader: &mut impl Read, buf: &mut [u8]) -> io::Result<bool> {
    match reader.read_exact(buf) {
        Ok(()) => Ok(true),
        Err(e) if e.kind() == io::ErrorKind::UnexpectedEof => Ok(false),
        Err(e) => Err(e),
    }
}

/// Return false on malformed or truncated input (including complete-page
/// truncation). Android's muxer may finish a valid stream without an EOS flag,
/// so completeness is the exact packet count, not EOS alone. If an EOS flag is
/// present, reject further pages. This is not a general multi-stream demuxer.
pub fn validate(mut reader: impl Read, expected_audio: u64) -> io::Result<bool> {
    let expected = match expected_audio.checked_add(2) {
        Some(n) if expected_audio > 0 && n <= i64::MAX as u64 => n,
        _ => return Ok(false),
    };
    let mut buf = vec![0u8; MAX_PAGE];
    let mut serial = None;
    let mut sequence = 0u32;
    let mut continued = false;
    let mut eos = false;
    let mut packets = 0u64;
    loop {
        let n = loop {
            match reader.read(&mut buf[..1]) {
                Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
                result => break result?,
            }
        };
        if n == 0 {
            return Ok(serial.is_some() && !continued && packets == expected);
        }
        if eos || !full(&mut reader, &mut buf[1..HEADER])? {
            return Ok(false);
        }
        let flags = buf[5];
        if &buf[..4] != b"OggS" || buf[4] != 0 || flags & !7 != 0
            || (flags & 1 != 0) != continued || le32(&buf[18..22]) != sequence {
            return Ok(false);
        }
        let page_serial = le32(&buf[14..18]);
        match serial {
            None if flags & 2 != 0 => serial = Some(page_serial),
            Some(s) if s == page_serial && flags & 2 == 0 => (),
            _ => return Ok(false),
        }
        let segments = buf[26] as usize;
        let lacing_end = HEADER + segments;
        if !full(&mut reader, &mut buf[HEADER..lacing_end])? {
            return Ok(false);
        }
        let body_len: usize = buf[HEADER..lacing_end].iter().map(|&x| x as usize).sum();
        let end = lacing_end + body_len;
        if !full(&mut reader, &mut buf[lacing_end..end])? || crc(&buf[..end]) != le32(&buf[22..26]) {
            return Ok(false);
        }
        let mut pos = lacing_end;
        for i in HEADER..lacing_end {
            let len = buf[i] as usize;
            // The muxer only receives nonempty audio packets. A zero
            // lacing value may finish a 255-multiple packet, but cannot
            // start and finish a new empty packet.
            if !continued && len == 0 {
                return Ok(false);
            }
            if !continued && packets < 2 {
                let magic = if packets == 0 { b"OpusHead" } else { b"OpusTags" };
                if len < magic.len() || &buf[pos..pos + magic.len()] != magic {
                    return Ok(false);
                }
            }
            pos += len;
            continued = len == 255;
            if !continued {
                if packets == expected {
                    return Ok(false);
                }
                packets += 1;
            }
        }
        eos = flags & 4 != 0;
        if eos && (continued || packets != expected) {
            return Ok(false);
        }
        sequence = sequence.wrapping_add(1);
    }
}

/// JNI only receives the number of an already-open regular file descriptor
/// kept alive by a ParcelFileDescriptor.use block on the calling thread. No Java
/// arrays/pointers or paths cross this interface and the native code never
/// closes the caller's descriptor. A clone is opened once per file, never per page.
#[cfg(target_os = "android")]
#[no_mangle]
pub extern "system" fn Java_com_vrec_app_recording_NativeOggVerifier_verifyFd(
    _env: *mut std::ffi::c_void, _receiver: *mut std::ffi::c_void, fd: i32, expected_audio: i64,
) -> i32 {
    use std::fs::File;
    use std::io::BufReader;
    use std::os::fd::BorrowedFd;
    if fd < 0 || expected_audio <= 0 {
        return 0;
    }
    // SAFETY: the Android wrapper holds this open read-only FD for the entire
    // synchronous call. It has its own file offset and no other reader.
    let borrowed = unsafe { BorrowedFd::borrow_raw(fd) };
    let owned = match borrowed.try_clone_to_owned() {
        Ok(fd) => fd,
        Err(_) => return -1,
    };
    let file = File::from(owned);
    match validate(BufReader::with_capacity(64 * 1024, file), expected_audio as u64) {
        Ok(true) => 1,
        Ok(false) => 0,
        Err(_) => -1,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn page(seq: u32, flags: u8, serial: u32, lacing: &[u8], body: &[u8]) -> Vec<u8> {
        assert_eq!(lacing.iter().map(|&x| x as usize).sum::<usize>(), body.len());
        let mut p = vec![0; HEADER];
        p[..4].copy_from_slice(b"OggS");
        p[5] = flags;
        p[14..18].copy_from_slice(&serial.to_le_bytes());
        p[18..22].copy_from_slice(&seq.to_le_bytes());
        p[26] = lacing.len() as u8;
        p.extend_from_slice(lacing);
        p.extend_from_slice(body);
        let sum = crc(&p);
        p[22..26].copy_from_slice(&sum.to_le_bytes());
        p
    }
    fn fixture(eos: bool) -> Vec<u8> {
        let mut f = page(0, 2, 7, &[19], b"OpusHead01234567890");
        f.extend(page(1, 0, 7, &[8], b"OpusTags"));
        f.extend(page(2, 0, 7, &[255], &[17; 255]));
        f.extend(page(3, 1 | if eos { 4 } else { 0 }, 7, &[3, 2], b"abcde"));
        f
    }
    #[test]
    fn sliced_crc_matches_independent_bitwise_reference() {
        let bitwise = |bytes: &[u8]| {
            let mut r = 0u32;
            for &b in bytes {
                r ^= (b as u32) << 24;
                for _ in 0..8 {
                    r = if r & 0x8000_0000 != 0 { (r << 1) ^ POLY } else { r << 1 };
                }
            }
            r
        };
        let mut seed = 1234567u32;
        let data: Vec<u8> = (0..MAX_PAGE).map(|_| {
            seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
            (seed >> 24) as u8
        }).collect();
        for length in (0..257).chain([MAX_PAGE]) {
            let bytes = &data[..length];
            assert_eq!(crc_update(0, bytes), bitwise(bytes));
            for split in 0..length.min(13) {
                assert_eq!(crc_update(crc_update(0, &bytes[..split]), &bytes[split..]), bitwise(bytes));
            }
        }
    }
    #[test]
    fn exact_count_and_optional_eos() {
        for eos in [false, true] {
            let f = fixture(eos);
            assert_eq!(validate(f.as_slice(), 2).unwrap(), true);
            assert_eq!(validate(f.as_slice(), 1).unwrap(), false);
            assert_eq!(validate(f.as_slice(), 3).unwrap(), false);
            assert_eq!(validate(f.as_slice(), 0).unwrap(), false);
            assert_eq!(validate(f.as_slice(), u64::MAX).unwrap(), false);
        }
    }
    #[test]
    fn every_prefix_and_single_bit_corruption_rejected() {
        let f = fixture(false);
        for n in 0..f.len() {
            assert!(!validate(&f[..n], 2).unwrap(), "accepted truncation at {n}");
        }
        for i in 0..f.len() {
            let mut bad = f.clone();
            bad[i] ^= 0x80;
            assert!(!validate(bad.as_slice(), 2).unwrap(), "accepted mutation at {i}");
        }
    }
    #[test]
    fn recomputed_crc_does_not_bypass_structure() {
        let header = page(0, 2, 7, &[8], b"OpusHead");
        let tags = page(1, 0, 7, &[8], b"OpusTags");
        let cases = [
            page(3, 4, 7, &[1], b"a"), // missing sequence
            page(2, 4, 8, &[1], b"a"), // other serial
            page(2, 5, 7, &[1], b"a"), // spurious continuation
            page(2, 6, 7, &[1], b"a"), // repeated BOS
            page(2, 4, 7, &[255], &[0; 255]), // no complete packet
            page(2, 4, 7, &[0], b""), // empty audio packet
        ];
        for bad in cases {
            let mut f = header.clone();
            f.extend_from_slice(&tags);
            f.extend_from_slice(&bad);
            assert!(!validate(f.as_slice(), 1).unwrap());
        }
        let mut f = fixture(true);
        f.extend(page(4, 0, 7, &[1], b"a"));
        assert!(!validate(f.as_slice(), 2).unwrap());
    }
    #[test]
    fn maximum_page_and_bounded_short_reads() {
        let mut f = page(0, 2, 7, &[8], b"OpusHead");
        f.extend(page(1, 0, 7, &[8], b"OpusTags"));
        f.extend(page(2, 0, 7, &[255; 255], &[3; 255 * 255]));
        f.extend(page(3, 5, 7, &[0], b""));
        struct Chunked<'a>(&'a [u8]);
        impl Read for Chunked<'_> {
            fn read(&mut self, dst: &mut [u8]) -> io::Result<usize> {
                let n = self.0.len().min(dst.len()).min(13);
                dst[..n].copy_from_slice(&self.0[..n]);
                self.0 = &self.0[n..];
                Ok(n)
            }
        }
        assert!(validate(Chunked(&f), 1).unwrap());
    }
}

mod insight_rank;
mod backup_metadata;
mod library_index;
mod inventory;
mod pcm_processing;
