#!/usr/bin/env python3
"""Validate, then zip the whole ecosystem as <ROOTNAME>_v<NNN>.zip next to the folder.
Usage: python3 tools/pack.py <root> [--scope py|android|web|ecosystem]
The version comes from ECOSYSTEM/STATE.md. Build output, keys and keystores never go in."""
import re, subprocess, sys, zipfile
from pathlib import Path

args = [a for a in sys.argv[1:]]
root = Path(args[0] if args and not args[0].startswith("--") else ".").resolve()
extra = args[args.index("--scope"):args.index("--scope") + 2] if "--scope" in args else []
if subprocess.run([sys.executable, str(root / "tools/validate.py"), str(root)] + extra).returncode:
    sys.exit("pack aborted: fix validation errors first")
ver = int(re.search(r"^\*\*Version:\*\*\s*(\d+)", (root / "ECOSYSTEM/STATE.md").read_text(encoding="utf-8"), re.M).group(1))
out = root.parent / f"{root.name}_v{ver:03d}.zip"
SKIP_DIRS = {".git", "node_modules", "__pycache__", ".gradle", "build", ".idea", "PASSIVE_DOCS"}
SKIP_NAMES = {"google-services.json", "local.properties", ".env", "serviceAccountKey.json"}
SKIP_SUFFIX = {".jks", ".keystore", ".apk", ".aab", ".zip"}
n = 0
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
    for p in sorted(root.rglob("*")):
        rel = p.relative_to(root)
        if p.is_file() and not (SKIP_DIRS & set(rel.parts)) and p.name not in SKIP_NAMES and p.suffix not in SKIP_SUFFIX:
            z.write(p, Path(root.name) / rel); n += 1
print(f"packed: {out} ({n} files, {out.stat().st_size // 1024} KB)")
