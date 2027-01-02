"""Render one explicitly curated public APK release-note channel, fail closed."""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parents[2]
HEADINGS = ("## Experimental", "## Stable")
BULLET = re.compile(r"- (?:Added|Fixed|Improved|Changed): [^\r\n<>\x00-\x1f]{1,200}\Z")


def render(raw: str, channel: str) -> str:
    if channel not in ("Experimental", "Stable") or len(raw.encode("utf-8")) > 8192:
        raise ValueError("Invalid release notes channel or size")
    sections = {}
    current = None
    for line in raw.splitlines():
        if not line.strip():
            continue
        if line in HEADINGS:
            current = line[3:]
            if current in sections:
                raise ValueError("Duplicate channel")
            sections[current] = []
        elif current and BULLET.fullmatch(line):
            sections[current].append(line)
        else:
            raise ValueError("Only concise categorized release bullets are allowed")
    if set(sections) != {"Experimental", "Stable"}:
        raise ValueError("Both independent release channels are required")
    for lines in sections.values():
        if not 3 <= len(lines) <= 8 or len(set(lines)) != len(lines):
            raise ValueError("Each channel requires three to eight distinct bullets")
    return "\n".join(sections[channel])


if __name__ == "__main__":
    try:
        if len(sys.argv) != 2:
            raise ValueError("Supply one release channel")
        path = ROOT / "RELEASE_NOTES.md"
        if path.stat().st_size > 8192:
            raise ValueError("Release notes exceed 8 KiB")
        print(render(path.read_text(encoding="utf-8"), sys.argv[1]))
    except (ValueError, OSError) as error:
        raise SystemExit(str(error))
