"""Compare compiled Rust and the production Java fallback on made-up pages.

Timings are host observations, not Android energy or old-vs-new import speed.
The larger synthetic stream models dozens of megabytes of pages with multiple
packets per page. No actual recordings or audio are used.
"""
import argparse
import pathlib
import os
import sys
import time
import random
import struct
import shutil
import subprocess
import tempfile

POLY = 0x04C11DB7


def crc_table():
    result = []
    for b in range(256):
        crc = b << 24
        for _ in range(8):
            crc = ((crc << 1) ^ (POLY if crc & 0x80000000 else 0)) & 0xFFFFFFFF
        result.append(crc)
    return result


TABLE = crc_table()


def page(seq, flags, lacing, body, serial=17):
    assert sum(lacing) == len(body) and len(lacing) <= 255
    header = bytearray(b"OggS\x00" + bytes([flags]) + b"\x00" * 8
                       + struct.pack("<II", serial, seq) + b"\x00" * 4 + bytes([len(lacing)]))
    frame = header + bytes(lacing) + body
    crc = 0
    for b in frame:
        crc = ((crc << 8) & 0xFFFFFFFF) ^ TABLE[(crc >> 24) ^ b]
    frame[22:26] = struct.pack("<I", crc)
    return frame


def stream():
    head = page(0, 2, [19], b"OpusHead" + b"\x00" * 11)
    tags = page(1, 0, [8], b"OpusTags")
    audio = page(2, 0, [255], bytes(range(255)))
    tail = page(3, 5, [2, 3], b"abcde")
    return head, tags, audio, tail


def run(command, fixture, packets, repeats):
    result = subprocess.run(command + [str(fixture), str(packets), str(repeats)],
                            check=True, text=True, capture_output=True, timeout=120)
    valid, wall = result.stdout.strip().split()
    return int(valid), float(wall)


def benchmark(command, fixture, packets, repeats):
    # wait4 reports this child's exact process resource usage (not the
    # cumulative maximum across unrelated children). Includes startup and the
    # identical warmup + measured scans. JVM RSS is not Android app PSS.
    with tempfile.TemporaryFile(mode="w+") as out:
        child = subprocess.Popen(command + [str(fixture), str(packets), str(repeats)], stdout=out)
        deadline = time.monotonic() + 120
        while True:
            pid, status, usage = os.wait4(child.pid, os.WNOHANG)
            if pid:
                child.returncode = os.waitstatus_to_exitcode(status)
                break
            if time.monotonic() >= deadline:
                child.kill()
                child.wait()
                raise TimeoutError("host benchmark")
            time.sleep(0.01)
        if child.returncode:
            raise RuntimeError(f"host benchmark failed: {child.returncode}")
        out.seek(0)
        accepted, wall = out.read().strip().split()
    peak_kib = usage.ru_maxrss // 1024 if sys.platform == "darwin" else usage.ru_maxrss
    return int(accepted), float(wall), usage.ru_utime + usage.ru_stime, peak_kib


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--rust", required=True)
    p.add_argument("--classes", required=True)
    args = p.parse_args()
    commands = [[args.rust], ["java", "-cp", args.classes, "OggBenchmark"]]
    head, tags, audio, tail = stream()
    valid = head + tags + audio + tail
    # Includes checksums that have been correctly recomputed around bad structure.
    cases = [
        ("valid", valid, 2, 1),
        ("no-eos", head + tags + audio + page(3, 1, [2, 3], b"abcde"), 2, 1),
        ("empty", b"", 2, 0),
        ("extra-byte", valid + b"x", 2, 0),
        ("lost-page", head + tags + audio, 2, 0),
        ("wrong-count", valid, 3, 0),
        ("zero-count", valid, 0, 0),
        ("last-byte-lost", valid[:-1], 2, 0),
        ("bad-seq", head + tags + audio + page(4, 5, [2, 3], b"abcde"), 2, 0),
        ("bad-serial", head + tags + audio + page(3, 5, [2, 3], b"abcde", serial=18), 2, 0),
        ("bad-continuation", head + tags + audio + page(3, 4, [2, 3], b"abcde"), 2, 0),
        ("wrong-magic", page(0, 2, [19], b"BogusHdr" + b"\x00" * 11)+tags+audio+tail, 2, 0),
        ("unterminated", head+tags+page(2, 4, [255], bytes(255)), 1, 0),
        ("empty-packet", head+tags+page(2, 4, [0], b""), 1, 0),
        ("maximum-page", head+tags+page(2, 0, [255] * 255, bytes(65025))+page(3, 5, [0], b""), 1, 1),
    ]
    rng = random.Random(4301)
    for i in range(12):
        bad = bytearray(valid)
        bad[rng.randrange(len(bad))] ^= 1 << rng.randrange(8)
        cases.append((f"bit-flip-{i}", bad, 2, 0))
    with tempfile.TemporaryDirectory() as temp:
        path = pathlib.Path(temp) / "fixture.ogg"
        for name, content, count, expected in cases:
            path.write_bytes(content)
            assert [run(c, path, count, 1)[0] for c in commands] == [expected, expected], name
        print(f"Host parity passed: {len(cases)} fixtures")
        # Independently produced real Ogg pages, using only synthetic silence,
        # when an Opus encoder/prober is already installed on the test host.
        if shutil.which("ffmpeg") and shutil.which("ffprobe"):
            subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i",
                            "anullsrc=r=48000:cl=mono", "-t", "2", "-c:a", "libopus", str(path)],
                           check=True, timeout=30)
            probe = subprocess.check_output(["ffprobe", "-v", "error", "-count_packets",
                                             "-select_streams", "a:0", "-show_entries", "stream=nb_read_packets",
                                             "-of", "default=nw=1:nk=1", str(path)], text=True, timeout=30)
            audio_packets = int(probe.strip())
            assert audio_packets > 0
            assert [run(c, path, audio_packets, 1)[0] for c in commands] == [1, 1]
            assert [run(c, path, audio_packets + 1, 1)[0] for c in commands] == [0, 0]
            print(f"Independent encoder/prober silence fixture passed ({audio_packets} packets)")
        else:
            print("Independent encoder/prober fixture skipped; Android muxer remains covered by emulator CI")
        count = 0
        with path.open("wb") as out:
            out.write(head)
            out.write(tags)
            for seq in range(2, 402):
                # 254 packets of 250 bytes each per page; 25.4 MB payload.
                out.write(page(seq, 4 if seq == 401 else 0, [250] * 254, bytes([seq & 255]) * 63500))
                count += 254
        print(f"Host benchmark synthetic {path.stat().st_size} bytes / {count} audio packets")
        for label, cmd in zip(("Rust", "Java"), commands):
            accepted, wall, cpu, peak_kib = benchmark(cmd, path, count, 5)
            assert accepted
            print(f"{label}: {wall:.3f} ms/scan warm wall time; whole-process CPU={cpu:.3f} s, peak RSS={peak_kib} KiB (startup + 4 warmups + 5 measured scans; not Android PSS or energy)")


if __name__ == "__main__":
    main()
