# Android migration report (old template -> pipeline template inside KSM_ECOSYSTEM), 2026-11-08

## Result
Whole project moved. `CODE/android/` copied byte for byte (no code, test or Gradle file changed). Tests were NOT run (nothing to re-test): last known baseline is 398 to 399 JVM tests OK from the old STATE.

## Where each old thing went
| Old | New |
|---|---|
| `RULEBOOK_DEVELOPER_GUIDE.md` sections 1-5 (procedure) | master `START_HERE.md` (modes WORK, DOC, PLAN, DETAIL, AUDIT, RESUME, plus SYNC for this ecosystem) |
| Rulebook section 7 (Android rules, token rules, test run) | `ACTIVE_DOCS/PROJECT_RULES.md` (with new verification levels L1/L2/compiled/L3) |
| Rulebook section 6 (one zip, `make_upload_zip.py`, `README_FIRST.txt`, PASSIVE_DOCS) | master one-zip rule (`tools/pack.py`); old files in `ARCHIVE/outdated_do_not_use/` |
| `STARTER_PROMPTS.md` 0, A-E | one-line prompt; B -> WORK, C -> DOC, D -> PLAN, E -> task T002 |
| `STATE.md` | new short STATE; old "Known open issues" and "Next planned work" kept in full in ROADMAP; "Setup facts" in PROJECT_RULES |
| Tier B README / ROADMAP / CHANGELOG | `ACTIVE_DOCS/` (migration note added, `SPEC_PYTHON` -> `PY/CODE`, PASSIVE_DOCS pointers say "owner's PC") |
| Tier B CODE_MAP | `ACTIVE_DOCS/CODE_MAP.md` (generator path updated) + short `PROJECT_MAP.md` |
| PARITY_TABLE, PARITY_MAP, SPEC_SCHEMA2_AND_DECISIONS, `phases/Axx.md` | `ACTIVE_DOCS/reference/` |
| D1-D8 locked decisions | `DECISIONS.md` D001-D008 |
| `SPEC_PYTHON/` | removed: identical to `PY/CODE` (only the owner's personal `data/` differed); ED007 |
| `PACKS/` (A07-A20 specs and Python packs) | `ARCHIVE/retired_packs/` (never read; regenerate slices with `tools/make_pack_slice.py`) |
| `tools/make_python_pack.py` | master `tools/make_pack_slice.py` (any language) |
| `tools/make_code_map.py` | `ANDROID/tools/make_code_map.py` |
| (new) | QUEUE + cards T001-T003, USAGE_LOG (legacy), DELIVERABLES, FEATURES/SYNC/CHG hooks |

## Differences you should know
1. The old STATE contradicts itself about whether the Android classes were ever built (see STATE "Known issues"); only you can settle it.
2. No Python copy lives in this project any more; Android sessions read `PY/CODE` through named, read-only slices.
3. PASSIVE_DOCS were never in the zip; the notes pointing to them now say "owner's PC".
4. `CODE/android/README.md` is outdated (says phase A6); not edited.
5. Doc lag is 1 (this migration's session note).
6. The A0 to A6 changelog full text is not in any zip (owner's PC only).

## Next
Owner builds with Gradle; `scope: android` `task: T002` with the error text. Details of the whole ecosystem: `ECOSYSTEM/PLANS/E001_ecosystem_build.md` (master root).
