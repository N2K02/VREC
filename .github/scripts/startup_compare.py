"""Summarize matched, three-run cold-start evidence from one emulator."""
import argparse
import json
import pathlib
import statistics


def summarize(samples):
    if len(samples) != 3 or any(s.get("launch_state") != "COLD" for s in samples):
        raise ValueError("Three actual cold launches are required")
    times = [s.get("total_ms") for s in samples]
    ram = [s.get("pss_kib_after_5s") for s in samples]
    if not all(type(n) is int and n > 0 for n in times + ram):
        raise ValueError("Missing positive measured startup or PSS")
    return {"cold_ms": times, "median_cold_ms": statistics.median(times),
            "pss_kib_after_5s": ram, "median_pss_kib": statistics.median(ram)}


def self_test():
    samples = [
        {"launch_state": "COLD", "total_ms": 500, "pss_kib_after_5s": 2000},
        {"launch_state": "COLD", "total_ms": 300, "pss_kib_after_5s": 2200},
        {"launch_state": "COLD", "total_ms": 400, "pss_kib_after_5s": 1000},
    ]
    assert summarize(samples)["median_cold_ms"] == 400
    assert summarize(samples)["median_pss_kib"] == 2000
    bad = (samples[:2], [{**samples[0], "launch_state": "WARM"}] + samples[1:],
           [{**samples[0], "total_ms": None}] + samples[1:],
           [{**samples[0], "pss_kib_after_5s": 0}] + samples[1:])
    for case in bad:
        try:
            summarize(case)
        except ValueError:
            pass
        else:
            raise AssertionError("Incomplete measurement accepted")
    print("Startup comparison regression checks passed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("directory", type=pathlib.Path, nargs="?")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        self_test()
    else:
        result = {
            prefix: summarize([
                json.loads((args.directory / f"{prefix}-cold-{n}.json").read_text()) for n in (1, 2, 3)
            ]) for prefix in ("baseline", "candidate")
        }
        (args.directory / "startup-comparison.json").write_text(json.dumps(result, indent=2) + "\n")
        print("Startup comparison (same emulator, not phone APK or energy):", json.dumps(result))
