# E001: ecosystem build report (2026-11-08)

Last updated: 2026-11-08 20:30

## What was built
- One master zip `KSM_ECOSYSTEM_v###.zip`: `ECOSYSTEM/` (master), `PY/`, `ANDROID/`, `WEB/` (placeholder), `tools/`.
- Scope-aware `START_HERE.md` (scopes py / android / web / ecosystem; modes WORK, DETAIL, DOC, AUDIT, PLAN, RESUME + new SYNC and ECOSYSTEM), core rule "every session ends with one zip", write boundary, contract gate, CHG procedure.
- Ledger (`FEATURES.md`, 18 features, reference platform per feature), change records (`CHANGES/TEMPLATE_CHG.md`), sync matrix (`SYNC.md`), contract index, known divergences (KD-001..005), shared test vectors (format + `trigger_phrase.json` + Python runner), symbol map.
- Tools: `validate.py` (platform checks + ledger/CHG/SYNC consistency + secrets + `--scope` boundary), `scope.py` (snapshot/verify), `pack.py`, `make_pack_slice.py`.
- ANDROID migrated to the pipeline template (report in `ANDROID/DELIVERABLES/T001_map-and-migration/`); PY moved under the master with contract-owner rules.

## Answers applied to the open questions (owner said: "find the best recommended answer and apply")
| Question | Applied | Where |
|---|---|---|
| Single master zip or separate zips | single master zip with `scope:` | ED001 |
| Source of truth | feature + contract; per-feature reference platform that can move | ED002, README |
| Test vectors now or later | now: format, first set, Python runner | ED009 |
| Hand-over rule (Python D010) | accepted for all platforms: one zip per session, delivered even when failed | ED006 |
| Web | placeholder only | ED008 |
| Order | Android migrated first, then ecosystem | this session |
| Extra: where contract artifacts live | stay where they are, indexed; move only by decision | ED011 |
| Extra: duplicate Python copy in Android | removed, `PY/CODE` read directly | ED007 |

## Not done (on purpose)
- No app code changed. No Python tests, no Gradle, no JUnit run: the only runs were `validate.py`, `scope.py` and `run_py.py`.
- FEATURES levels are estimates; no L3 was assigned by this session.
- No Android runner for the shared vectors (JUnit reading `trigger_phrase.json`); no CHG-001 (KD-001 needs the owner's decision).
- WEB not started.

## Next (pending)
1. Owner: decide KD-001; confirm or correct FEATURES levels; run the Gradle build.
2. `scope: android` `task: T002` with any Gradle error text; later T003 (A21).
3. `scope: py`: DOC at lag 3 (now 2); optional `mode: audit` of Phase 5/6 claims; Phase 4 out of CHANGELOG.
4. `scope: ecosystem`: move Android golden fixtures into shared vectors with a Python runner; write the Android vector runner (a task for ANDROID); set up WEB when the owner decides.
5. First real exercise of the loop: the next behavior change on any platform writes CHG-001 and the other platform sees `todo`.
