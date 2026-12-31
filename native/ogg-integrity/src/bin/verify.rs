// Host-only parity/benchmark CLI; not packaged in the Android APK.
use std::{env, fs::File, io::BufReader, time::Instant};
fn main() -> std::io::Result<()> {
    let args: Vec<_> = env::args().collect();
    let expected: u64 = args[2].parse().expect("packet count");
    let repeats: usize = args[3].parse().expect("repeat count");
    let check = || vrec_ogg_integrity::validate(BufReader::with_capacity(64 * 1024, File::open(&args[1])?), expected);
    let warm = check()?;
    for _ in 0..3 { assert_eq!(check()?, warm); }
    let start = Instant::now();
    for _ in 0..repeats {
        assert_eq!(check()?, warm);
    }
    println!("{} {:.3}", if warm { 1 } else { 0 }, start.elapsed().as_secs_f64() * 1000. / repeats as f64);
    Ok(())
}
