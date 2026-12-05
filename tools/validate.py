#!/usr/bin/env python3
"""Check the whole ecosystem is consistent.
Usage: python3 tools/validate.py <root> [--scope py|android|web|ecosystem]
Exit code 1 on any ERROR. Doc lag / spec lag only WARN (they must never block delivering a zip).
Parts: (1) every platform folder with ACTIVE_DOCS (STATE, QUEUE, cards, notes, secrets), (2) ECOSYSTEM control files
(FEATURES ledger, CHANGES records, SYNC matrix, spec lag), (3) the write boundary of --scope (needs the start snapshot)."""
import re, sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import scope as scopemod

argv = sys.argv[1:]
SCOPE = argv[argv.index("--scope") + 1] if "--scope" in argv else None
pos = [a for i, a in enumerate(argv) if not a.startswith("--") and (i == 0 or argv[i - 1] != "--scope")]
root = Path(pos[0] if pos else ".").resolve()

PLATFORMS = {"py": "PY", "android": "ANDROID", "web": "WEB"}
errors, warns = [], []
BEHAVIOR = {"ui", "logic", "data", "contract"}
IMPACT_OK = BEHAVIOR | {"origin", "none", "internal"}


def rd(p):
    return p.read_text(encoding="utf-8")


def field(text, name):
    m = re.search(rf"^\*\*{re.escape(name)}:\*\*[ \t]*(.*?)[ \t]*$", text, re.M)
    return m.group(1) if m else None


def strip_comments(t):
    return re.sub(r"<!--.*?-->", "", t, flags=re.S)


# ====================================================================== platform folders
def norm_paths(v):
    out = []
    for item in (v or "").split(";"):
        item = re.sub(r"\(.*?\)", "", item).strip()
        if item and item.lower() != "none":
            out.append(item)
    return out


def overlap(a, b):
    return a == b or (a.endswith("/") and b.startswith(a)) or (b.endswith("/") and a.startswith(b))


def check_platform(P, tag):
    err = lambda m: errors.append(f"[{tag}] {m}")
    warn = lambda m: warns.append(f"[{tag}] {m}")
    A = P / "ACTIVE_DOCS"
    required = ["CODE", "DELIVERABLES/INDEX.md", "ARCHIVE/retired_sessions", "ACTIVE_DOCS/STATE.md", "ACTIVE_DOCS/QUEUE.md",
                "ACTIVE_DOCS/PROJECT_MAP.md", "ACTIVE_DOCS/PROJECT_RULES.md", "ACTIVE_DOCS/DECISIONS.md", "ACTIVE_DOCS/README.md",
                "ACTIVE_DOCS/ROADMAP.md", "ACTIVE_DOCS/CHANGELOG.md", "ACTIVE_DOCS/USAGE_LOG.md",
                "ACTIVE_DOCS/sessions/TEMPLATE_SESSION_NOTE.md", "ACTIVE_DOCS/tasks/TEMPLATE_TASK_CARD.md"]
    for r in required:
        if not (P / r).exists():
            err(f"missing: {r}")
    info = {"lag_field": None, "tasks": {}}
    sp = A / "STATE.md"
    if sp.exists():
        st = strip_comments(rd(sp))
        if not re.fullmatch(r"\d+", field(st, "Version") or ""):
            err("STATE.md: missing '**Version:** <number>'")
        status = field(st, "Status") or ""
        if status not in ("READY", "IN PROGRESS", "INTERRUPTED"):
            err(f"STATE.md: Status must be READY, IN PROGRESS or INTERRUPTED (got '{status}')")
        if status != "READY":
            rp = st.split("## Resume point")[-1].split("##")[0]
            if "none." in rp or not rp.strip():
                warn("STATE.md: Status is not READY but Resume point looks empty")
        if (field(st, "Audit due") or "") not in ("yes", "no"):
            err("STATE.md: 'Audit due' must be yes or no")
        for f in ("Docs current through", "Code at"):
            if field(st, f) is None:
                err(f"STATE.md: missing '**{f}:**'")
        if "YYYY-MM-DD" in (field(st, "Last updated") or ""):
            warn("STATE.md: timestamp still a placeholder")
        if len(st.splitlines()) > 60:
            warn(f"STATE.md is {len(st.splitlines())} lines; keep it under ~60")
        sec = re.search(r"## Unfolded session notes\n(.*?)(?=\n## |\Z)", st, re.S)
        listed = set(re.findall(r"SESSION_[\w\-]+\.md", sec.group(1))) if sec else set()
        actual = {p.name for p in (A / "sessions").glob("SESSION_*.md")}
        for n in sorted(actual - listed):
            err(f"note exists but not listed in STATE unfolded list: {n}")
        for n in sorted(listed - actual):
            err(f"STATE lists a note that is not in ACTIVE_DOCS/sessions/: {n}")
        lag_field = field(st, "Doc lag")
        if not re.fullmatch(r"\d+", lag_field or ""):
            err("STATE.md: missing '**Doc lag:** <number>'")
        elif int(lag_field) != len(actual):
            err(f"STATE.md: Doc lag is {lag_field} but {len(actual)} session notes exist")
        if len(actual) >= 6:
            warn(f"DOC LAG {len(actual)}: coding is gated; run a DOC session (user can override with `force`)")
        elif len(actual) >= 3:
            warn(f"DOC LAG {len(actual)}: next session in this scope must be DOC mode")
        for n in sorted(actual):
            if "Contract impact:" not in rd(A / "sessions" / n):
                warn(f"{n}: no 'Contract impact:' line (none or CHG-###)")
    # QUEUE + cards
    qline = re.compile(r"^- \[( |~|x)\] (T\d+) \| W(\d+) \| ([SM]) \| deps: (.*?) \| (.+)$")
    tasks = info["tasks"]
    q = A / "QUEUE.md"
    if q.exists():
        for ln in rd(q).splitlines():
            if not ln.startswith("- ["):
                continue
            m = qline.match(ln)
            if not m:
                err(f"QUEUE.md: malformed line: {ln[:70]}")
                continue
            mark, tid, wave, size, deps, _ = m.groups()
            if tid in tasks:
                err(f"QUEUE.md: duplicate task id {tid}")
            d = [x.strip() for x in deps.split(",") if x.strip() and x.strip().lower() != "none"]
            tasks[tid] = dict(mark=mark, wave=int(wave), deps=d, size=size)
        if sum(1 for t in tasks.values() if t["mark"] == "~") > 1:
            err("QUEUE.md: more than one task in progress")
    need = ["ID", "Detail", "Wave", "Depends", "Size", "Must read", "May search", "Writes", "Interfaces", "Acceptance"]
    stub_need = ["ID", "Detail", "Wave", "Depends", "Size"]
    for tid, t in tasks.items():
        cp = A / "tasks" / f"{tid}.md"
        if not cp.exists():
            err(f"{tid}: missing card ACTIVE_DOCS/tasks/{tid}.md")
            continue
        ct = rd(cp)
        c = {k: (re.search(rf"^{re.escape(k)}:[ \t]*(.*?)[ \t]*$", ct, re.M) or [None, None])[1] for k in need + ["CHG"]}
        t["card"] = c
        detail = c["Detail"]
        if detail not in ("full", "stub"):
            err(f"{tid}: card 'Detail' must be full or stub")
            continue
        for k in (need if detail == "full" else stub_need):
            if not c[k]:
                err(f"{tid}: card missing '{k}:'")
        if c["ID"] and c["ID"] != tid: err(f"{tid}: card ID says {c['ID']}")
        if c["Wave"] and c["Wave"] != str(t["wave"]): err(f"{tid}: wave differs between QUEUE (W{t['wave']}) and card (W{c['Wave']})")
        cd = {x.strip() for x in (c["Depends"] or "").split(",") if x.strip() and x.strip().lower() != "none"}
        if cd != set(t["deps"]): err(f"{tid}: deps differ between QUEUE and card")
        if c["Size"] and c["Size"] != t["size"]: err(f"{tid}: size differs between QUEUE and card")
        if detail == "full":
            t["reads"], t["writes"] = norm_paths(c["Must read"]), norm_paths(c["Writes"])
            if len(t["writes"]) > 5: warn(f"{tid}: {len(t['writes'])} files in Writes; split the task (limit ~5)")
            if t["mark"] != "x":
                for p in t["reads"]:
                    if not (P / p).exists(): warn(f"{tid}: Must read path not found (stale hint?): {p}")
                for p in norm_paths(c["May search"]):
                    if not (P / p).exists(): warn(f"{tid}: May search path not found: {p}")
    for tid, t in tasks.items():
        for d in t["deps"]:
            if d not in tasks: err(f"{tid}: depends on unknown task {d}")
            elif tasks[d]["wave"] >= t["wave"]: err(f"{tid}: wave W{t['wave']} must be greater than dependency {d} (W{tasks[d]['wave']})")
    open_t = {k: v for k, v in tasks.items() if v["mark"] != "x"}
    if open_t:
        low = min(v["wave"] for v in open_t.values())
        for k, v in open_t.items():
            if v["wave"] == low and v.get("card") and v["card"].get("Detail") == "stub":
                err(f"{k}: lowest unfinished wave (W{low}) needs a full card, not a stub")
    by_wave = {}
    for k, v in open_t.items():
        if "writes" in v: by_wave.setdefault(v["wave"], []).append(k)
    for w, ids in by_wave.items():
        for i, a in enumerate(ids):
            for b in ids[i + 1:]:
                ta, tb = open_t[a], open_t[b]
                for x in ta["writes"]:
                    for y in tb["writes"]:
                        if overlap(x, y): err(f"W{w}: {a} and {b} both write {x} / {y}; not independent")
                for x in ta["writes"]:
                    for y in tb["reads"]:
                        if overlap(x, y): err(f"W{w}: {a}/{b} write a file the other must read ({x} / {y}); not independent")
                for x in tb["writes"]:
                    for y in ta["reads"]:
                        if overlap(x, y): err(f"W{w}: {a}/{b} write a file the other must read ({x} / {y}); not independent")
    # secrets (whole ecosystem is scanned once, in main)
    return info


# ====================================================================== ecosystem
def check_ecosystem(infos):
    E = root / "ECOSYSTEM"
    err = lambda m: errors.append(f"[ECOSYSTEM] {m}")
    warn = lambda m: warns.append(f"[ECOSYSTEM] {m}")
    for r in ["START_HERE.md", "PROMPT.txt", "HOW_TO_USE.md", "tools/validate.py", "tools/pack.py", "tools/scope.py",
              "ECOSYSTEM/STATE.md", "ECOSYSTEM/README.md", "ECOSYSTEM/FEATURES.md", "ECOSYSTEM/SYNC.md", "ECOSYSTEM/DECISIONS.md",
              "ECOSYSTEM/SYMBOL_MAP.md", "ECOSYSTEM/USAGE_LOG.md", "ECOSYSTEM/CONTRACT/INDEX.md", "ECOSYSTEM/CONTRACT/KNOWN_DIVERGENCES.md",
              "ECOSYSTEM/CONTRACT/test_vectors/README.md", "ECOSYSTEM/CHANGES/TEMPLATE_CHG.md"]:
        if not (root / r).exists():
            err(f"missing: {r}")
    sp = E / "STATE.md"
    if sp.exists():
        st = strip_comments(rd(sp))
        if not re.fullmatch(r"\d+", field(st, "Version") or ""): err("STATE.md: missing '**Version:** <number>'")
        if (field(st, "Status") or "") not in ("READY", "IN PROGRESS", "INTERRUPTED"):
            err("STATE.md: Status must be READY, IN PROGRESS or INTERRUPTED")
        if field(st, "Next scope") is None: err("STATE.md: missing '**Next scope:**'")
        if len(st.splitlines()) > 60: warn("STATE.md is over 60 lines")
    # ---- FEATURES
    feats = {}
    fp = E / "FEATURES.md"
    cell_ok = re.compile(r"^(L[0-3]|n/a)$")
    if fp.exists():
        for ln in rd(fp).splitlines():
            m = re.match(r"^\|\s*(F\d+)\s*\|(.*)\|\s*$", ln)
            if not m:
                continue
            fid, rest = m.group(1), [c.strip() for c in m.group(2).split("|")]
            if len(rest) != 6:
                err(f"FEATURES.md {fid}: need 7 columns (ID | Feature | Ref | py | android | web | Notes)")
                continue
            title, ref, py, an, web, notes = rest
            if fid in feats: err(f"FEATURES.md: duplicate {fid}")
            if ref not in PLATFORMS: err(f"FEATURES.md {fid}: Ref must be py, android or web (got '{ref}')")
            for name, v in (("py", py), ("android", an), ("web", web)):
                if not cell_ok.match(v): err(f"FEATURES.md {fid}: {name} cell must be L0-L3 or n/a (got '{v}')")
            if ref in PLATFORMS and {"py": py, "android": an, "web": web}[ref] in ("L0", "n/a"):
                warn(f"FEATURES.md {fid}: Ref platform '{ref}' has not implemented it")
            feats[fid] = ref
        if not feats: warn("FEATURES.md: no feature rows")
    # ---- CHANGES
    chgs = {}
    secs = ["Intent", "Behavior before and after", "Contract delta", "Test vectors", "Edge cases and traps", "Reference code", "Compatibility"]
    for cp in sorted((E / "CHANGES").glob("CHG-*.md")):
        if not re.fullmatch(r"CHG-\d{3}\.md", cp.name):
            err(f"CHANGES/{cp.name}: file name must be CHG-###.md")
            continue
        t = rd(cp)
        h = {k: (re.search(rf"^{k}:[ \t]*(.*?)[ \t]*$", t, re.M) or [None, None])[1] for k in ("ID", "Date", "Origin", "Reference", "Features", "Impact")}
        cid = cp.stem
        for k, v in h.items():
            if not v: err(f"{cid}: header missing '{k}:'")
        if h["ID"] and h["ID"] != cid: err(f"{cid}: ID says {h['ID']}")
        if h["Origin"] and h["Origin"] not in PLATFORMS and h["Origin"] != "ecosystem": err(f"{cid}: Origin must be py, android, web or ecosystem")
        if h["Reference"] and h["Reference"] not in PLATFORMS: err(f"{cid}: Reference must be py, android or web")
        impact = {}
        for part in (h["Impact"] or "").split(";"):
            if "=" in part:
                k, v = [x.strip() for x in part.split("=", 1)]
                if k not in PLATFORMS: err(f"{cid}: Impact names unknown platform '{k}'")
                elif v not in IMPACT_OK: err(f"{cid}: Impact {k}={v} is not one of {sorted(IMPACT_OK)}")
                else: impact[k] = v
        for p in PLATFORMS:
            if p not in impact: err(f"{cid}: Impact must list every platform (missing {p})")
        if h["Origin"] in PLATFORMS and impact.get(h["Origin"]) != "origin": err(f"{cid}: Origin platform must have impact 'origin'")
        if sum(1 for v in impact.values() if v == "origin") > 1: err(f"{cid}: only one platform can be 'origin'")
        for f in re.findall(r"F\d+", h["Features"] or ""):
            if f not in feats: err(f"{cid}: feature {f} is not in FEATURES.md")
        for s in secs:
            m = re.search(rf"^## {re.escape(s)}\n(.*?)(?=\n## |\Z)", t, re.S | re.M)
            if not m or not m.group(1).strip() or m.group(1).strip().startswith("["):
                err(f"{cid}: section '## {s}' missing or still a placeholder")
        chgs[cid] = impact
        beh = [p for p, v in impact.items() if v in BEHAVIOR]
        if beh and re.search(r"^## Test vectors\n\s*none", t, re.M | re.I):
            warn(f"{cid}: behavior changes for {beh} but 'Test vectors' says none (explain why in the section)")
    # ---- SYNC
    sync = {}
    sy = E / "SYNC.md"
    cellre = re.compile(r"^(origin|todo|n/a|planned@T\d+|done@T\d+|skip:.+)$")
    if sy.exists():
        for ln in rd(sy).splitlines():
            m = re.match(r"^\|\s*(CHG-\d{3})\s*\|(.*)\|\s*$", ln)
            if not m: continue
            cells = [c.strip() for c in m.group(2).split("|")]
            if len(cells) != 3: err(f"SYNC.md {m.group(1)}: need columns CHG | py | android | web"); continue
            if m.group(1) in sync: err(f"SYNC.md: duplicate row {m.group(1)}")
            sync[m.group(1)] = dict(zip(PLATFORMS, cells))
    for cid, impact in chgs.items():
        row = sync.get(cid)
        if not row: err(f"{cid}: no row in SYNC.md"); continue
        for p, v in impact.items():
            c = row[p]
            if not cellre.match(c): err(f"SYNC.md {cid} {p}: bad cell '{c}' (origin, todo, planned@T###, done@T###, n/a, skip:reason)"); continue
            if v == "origin" and c != "origin": err(f"SYNC.md {cid} {p}: must be 'origin'")
            elif v in ("none", "internal") and c != "n/a": err(f"SYNC.md {cid} {p}: impact is {v}, cell must be n/a")
            elif v in BEHAVIOR and c in ("n/a", "origin"): err(f"SYNC.md {cid} {p}: impact is {v}, cell must be todo, planned, done or skip")
            m2 = re.match(r"^(planned|done)@(T\d+)$", c)
            if m2:
                info = infos.get(p)
                if info is None: err(f"SYNC.md {cid} {p}: platform has no project, cannot be {m2.group(1)}"); continue
                t = info["tasks"].get(m2.group(2))
                if not t: err(f"SYNC.md {cid} {p}: task {m2.group(2)} is not in {PLATFORMS[p]} QUEUE")
                elif m2.group(1) == "done" and t["mark"] != "x": err(f"SYNC.md {cid} {p}: {m2.group(2)} is not done in the QUEUE")
                elif m2.group(1) == "planned" and t["mark"] == "x": err(f"SYNC.md {cid} {p}: {m2.group(2)} is already done; mark the cell done@")
                elif (t.get("card") or {}).get("CHG") and cid not in (t["card"]["CHG"] or ""): err(f"SYNC.md {cid} {p}: card {m2.group(2)} names a different CHG")
                elif not (t.get("card") or {}).get("CHG"): warn(f"SYNC.md {cid} {p}: card {m2.group(2)} has no 'CHG:' line")
    for cid in sync:
        if cid not in chgs: err(f"SYNC.md: row {cid} has no CHANGES/{cid}.md")
    lags = {}
    for p in PLATFORMS:
        lags[p] = sum(1 for r in sync.values() if r[p] == "todo")
        if lags[p] >= 6: warn(f"SPEC LAG {lags[p]} for {p}: coding is gated there; run SYNC (user can override with `force`)")
        elif lags[p] >= 3: warn(f"SPEC LAG {lags[p]} for {p}: next session in that scope must be SYNC mode")
    print("spec lag (unplanned changes per platform, derived from SYNC.md):", ", ".join(f"{k}={v}" for k, v in lags.items()))


# ====================================================================== secrets (whole tree, once)
def check_secrets():
    pats = [re.compile(r"(?i)\b(api[_-]?key|secret|passw(or)?d|token)\b\s*[:=]\s*['\"]?[A-Za-z0-9_\-/+]{12,}"),
            re.compile(r"AKIA[0-9A-Z]{16}"), re.compile(r"sk-[A-Za-z0-9\-_]{20,}"), re.compile(r"gsk_[A-Za-z0-9]{20,}"),
            re.compile(r"AIza[0-9A-Za-z_\-]{30,}"), re.compile(r"-----BEGIN [A-Z ]*PRIVATE KEY-----")]
    skip = {".git", "node_modules", "__pycache__", "ARCHIVE", "build", ".gradle"}
    allow = set()
    for plat in PLATFORMS.values():
        ap = root / plat / "validate_allow.txt"
        if ap.exists():
            for ln in rd(ap).splitlines():
                ln = ln.split("#", 1)[0].strip()
                if ln: allow.add(f"{plat}/{ln}")
    for p in root.rglob("*"):
        rel = p.relative_to(root)
        if not p.is_file() or skip & set(rel.parts) or p.stat().st_size > 1_000_000 or rel.as_posix() in allow or p.name == "validate_allow.txt":
            continue
        try: t = p.read_text(encoding="utf-8")
        except Exception: continue
        if any(x.search(t) for x in pats):
            errors.append(f"possible secret in: {rel} (if it is an obviously FAKE test value, list it in <PLATFORM>/validate_allow.txt)")


def main():
    infos = {}
    for key, name in PLATFORMS.items():
        P = root / name
        if (P / "ACTIVE_DOCS").exists():
            infos[key] = check_platform(P, name)
        elif key == "web" and not P.exists():
            warns.append("WEB folder missing (placeholder expected)")
    check_ecosystem(infos)
    check_secrets()
    if SCOPE:
        v, note = scopemod.verify(root, SCOPE)
        errors.extend(v)
        if note: warns.append(note)
    for w in warns: print("WARN :", w)
    for e in errors: print("ERROR:", e)
    print("validate:", "FAILED" if errors else "OK", f"({len(errors)} errors, {len(warns)} warnings)")
    sys.exit(1 if errors else 0)


main()
