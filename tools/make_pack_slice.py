#!/usr/bin/env python3
"""Builds a Python upload pack: only the needed line ranges of the desktop project, copied VERBATIM (nothing retyped).

Usage (from the ecosystem root):  python3 tools/make_pack_slice.py <spec file> <code root> <out.md>   e.g. ... spec.txt PY/CODE out.md
Works for any language. Spec file: one entry per line, `relative/path.ext:START-END` (1-based, inclusive) or `relative/path.py` for the whole file.
Lines starting with # are comments. The pack never replaces the real file: if a block looks cut off, upload the whole file.
"""
import sys
from pathlib import Path

def main(spec_path, code_root, out_path):
    root = Path(code_root)
    out = ["# Code pack (verbatim slices)", "",
           f"Built from `{spec_path}`. Python code is the specification; slices are exact, line numbers are of the real file.", ""]
    for raw in Path(spec_path).read_text(encoding="utf-8").splitlines():
        raw = raw.strip()
        if not raw or raw.startswith("#"):
            continue
        name, _, rng = raw.partition(":")
        lines = (root / name).read_text(encoding="utf-8").splitlines()
        a, b = (1, len(lines)) if not rng else [int(x) for x in rng.split("-")]
        out += [f"## {name} lines {a}-{b}", "```" + Path(name).suffix.lstrip(".")] + lines[a - 1:b] + ["```", ""]
    Path(out_path).write_text("\n".join(out), encoding="utf-8")
    print(f"wrote {out_path}: {len(out)} lines")

if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    main(*sys.argv[1:])
