"""Runs a fixed list of raw inputs through the desktop's `validate_value` for every setting and writes the answers
(ok, value, error, warning) to JSON. The Android unit test `SettingValidatorTest` replays the same inputs through the
Java validator and must get the same answers. Run from the Python project:

    python export_validate_cases.py <path to KSM_PROJECT/CODE> <output .json>
"""
import json
import sys
from pathlib import Path

INPUTS = [
    "", " ", "   spaced   ", "abc", "a b", "0", "1", "5", "10", "12", "12.5", "0.8", "0.80", "-1", "+5", "007",
    "99999", "7680", "7681", "319", "320", "100", "101", "9", "10.5", "1e3",
    "true", "TRUE", "True", "false", "FALSE", "yes", "no", "on", "off", "maybe", "2",
    "debug", "Debug", "INFO", "warning", "ERROR", "WARN", "loud",
    "scifi", "SciFi", "saffron", "slate", "forest", "pink",
    "http://x.example", "https://x.example", "https://a-default-rtdb.firebaseio.com/", "https://a.europe-west1.firebasedatabase.app",
    "HTTPS://UPPER.FIREBASEIO.COM", "ftp://x.example", "example.com",
    "gsk_abcdefghijklmnop", "AIzaSyABCDEFGHIJKLMNOP", "short", "1234567", "12345678", "has space inside",
    "line\nbreak", "tab\tinside", "a/b.json", "a\\b.json", "serviceAccountKey.json",
    "x" * 300, "x" * 301, "Karauli Shankar Mahadev", "llama-3.3-70b-versatile",
]


def main() -> int:
    if len(sys.argv) != 3:
        print(__doc__)
        return 2
    code = Path(sys.argv[1]).resolve()
    sys.path.insert(0, str(code))
    from app import settings_store as ss  # noqa: E402

    cases = []
    for d in ss.SCHEMA:
        for raw in INPUTS:
            v = ss.validate_value(d, raw)
            cases.append({"key": d.key, "raw": raw, "ok": v.ok, "value": v.value, "error": v.error, "warning": v.warning})
    # a missing value (None) behaves like an empty one
    for d in ss.SCHEMA:
        v = ss.validate_value(d, None)
        cases.append({"key": d.key, "raw": None, "ok": v.ok, "value": v.value, "error": v.error, "warning": v.warning})
    masks = [{"raw": r, "masked": ss.mask_secret(r)} for r in ["", "a", "12345678901", "123456789012", "gsk_abcdefghijklmnop"]]
    Path(sys.argv[2]).write_text(json.dumps({"cases": cases, "masks": masks}, indent=0, ensure_ascii=True) + "\n", encoding="utf-8")
    print(f"wrote {len(cases)} cases to {sys.argv[2]}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
