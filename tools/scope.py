#!/usr/bin/env python3
"""Write-boundary check for the master zip.

  python3 tools/scope.py snapshot <root>            right after unzipping (stores hashes OUTSIDE the project folder)
  python3 tools/scope.py verify <root> <scope>      at CLOSE: every changed file must be inside the allowed area of <scope>

Scopes: py | android | web | ecosystem.  A platform scope may write only its own folder plus the shared control files
(ECOSYSTEM/STATE.md, FEATURES.md, SYNC.md, DECISIONS.md, USAGE_LOG.md, CHANGES/, CONTRACT/).  The ecosystem scope may write all of
ECOSYSTEM/, tools/ and the root guide files.  It never writes platform folders (platform work happens in a platform scope).
"""
import hashlib, json, sys
from pathlib import Path

SKIP = {".git", "node_modules", "__pycache__", ".gradle", "build", ".idea"}
PLATFORMS = {"py": "PY", "android": "ANDROID", "web": "WEB"}
SHARED = ["ECOSYSTEM/STATE.md", "ECOSYSTEM/FEATURES.md", "ECOSYSTEM/SYNC.md", "ECOSYSTEM/DECISIONS.md",
          "ECOSYSTEM/USAGE_LOG.md", "ECOSYSTEM/CHANGES/", "ECOSYSTEM/CONTRACT/"]
ECO = ["ECOSYSTEM/", "tools/", "START_HERE.md", "HOW_TO_USE.md", "PROMPT.txt"]


def snap_path(root):
    return root.parent / f".scope_{root.name}.json"


def hashes(root):
    out = {}
    for p in sorted(root.rglob("*")):
        if p.is_file() and not (SKIP & set(p.relative_to(root).parts)) and p.suffix != ".zip":
            out[p.relative_to(root).as_posix()] = hashlib.sha1(p.read_bytes()).hexdigest()
    return out


def allowed(scope):
    if scope == "ecosystem":
        return ECO
    return [PLATFORMS[scope] + "/"] + SHARED


def verify(root, scope):
    """Returns (list of violations, note). note is set when no snapshot exists."""
    sp = snap_path(root)
    if scope not in ("py", "android", "web", "ecosystem"):
        return [f"unknown scope '{scope}' (use py, android, web or ecosystem)"], None
    if not sp.exists():
        return [], "no scope snapshot found (run `python3 tools/scope.py snapshot .` right after unzipping); boundary NOT checked"
    before, now = json.loads(sp.read_text()), hashes(root)
    changed = sorted({k for k in set(before) | set(now) if before.get(k) != now.get(k)})
    ok = allowed(scope)
    bad = [c for c in changed if not any(c == a or (a.endswith("/") and c.startswith(a)) for a in ok)]
    return [f"scope '{scope}' changed a file outside its area: {c}" for c in bad], None


if __name__ == "__main__":
    if len(sys.argv) >= 3 and sys.argv[1] == "snapshot":
        r = Path(sys.argv[2]).resolve()
        snap_path(r).write_text(json.dumps(hashes(r)))
        print(f"snapshot: {len(hashes(r))} files -> {snap_path(r)}")
    elif len(sys.argv) >= 4 and sys.argv[1] == "verify":
        v, note = verify(Path(sys.argv[2]).resolve(), sys.argv[3])
        print(note or ("scope OK" if not v else "\n".join(v)))
        sys.exit(1 if v else 0)
    else:
        sys.exit(__doc__)
