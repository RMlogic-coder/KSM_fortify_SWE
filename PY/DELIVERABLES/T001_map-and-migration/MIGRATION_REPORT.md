# KSM migration report (old template -> pipeline template v001), 2026-11-08

## Result
Whole project moved. CODE/ is byte-for-byte identical to the zip you gave (checked by checksum). No code, test or Firebase file changed. Tests were not run (nothing to re-test); your 2026-11-02 baseline is recorded in PROJECT_MAP.

## Where each old thing went
| Old | New |
|---|---|
| `RULEBOOK_DEVELOPER_GUIDE.md` sections 1-5 (procedure) | `START_HERE.md` (modes WORK/DOC/PLAN/DETAIL/AUDIT/RESUME) |
| Rulebook section 7 (KSM rules: trigger phrase, WebAPI, secrets, tests isolation, data file) | `ACTIVE_DOCS/PROJECT_RULES.md` "Code rules" (data-file rule kept with a labeled correction) |
| Rulebook section 5 (CHANGELOG: current + previous phase only, etc.) | `PROJECT_RULES.md` "Documentation rules" |
| Rulebook section 6 (three-file hand-over) | **Replaced** by one zip per session (DECISIONS D010). Needs your OK |
| `STARTER_PROMPTS.md` A, B, C, D, E | One-line prompt. A -> boot report, B -> WORK, C -> DOC, D -> PLAN, E -> AUDIT. B2 (manual checks) -> ROADMAP "Owner manual checks" |
| `STATE.md` current phase / last work / next work | New `STATE.md` (short) + ROADMAP "Next options" (old wording) |
| `STATE.md` "Facts to rely on" (schema 2, do not run migrate_v2, do not publish rules, clean unzip) | `PROJECT_RULES.md` "Standing guardrails"; test baseline -> `PROJECT_MAP.md` |
| `STATE.md` Known open issues (full) | ROADMAP "Known open issues (migrated from old STATE)", summary in STATE |
| Tier B README / ROADMAP / CHANGELOG | `ACTIVE_DOCS/` unchanged except: README 4 pointers fixed, migration notes added, 2 sections appended to ROADMAP |
| Tier A template | `ACTIVE_DOCS/sessions/TEMPLATE_SESSION_NOTE.md` (adds "Reads added", "Scope escapes") |
| (new) | PROJECT_MAP, QUEUE + task cards, DECISIONS (D001-D010 seeded from your docs), USAGE_LOG, DELIVERABLES, `tools/validate.py`, `tools/pack.py` |
| PASSIVE_DOCS | Not in your zip, so nothing to carry. `ARCHIVE/` is empty and ready |

## Differences you should know
1. **Hand-over rule changed** (D010): old rule = three files per hand-over; new = one zip. Say if you want the old rule back.
2. **Phase 4 is still in full in CHANGELOG** (old rule says move it out). Left for a DOC session, not done silently.
3. **`CODE/README.md` is outdated** (7 tabs, 145 tests, local task file). Not edited; flagged in PROJECT_MAP.
4. The 7 retired Phase 6 notes the old STATE says you should move are not in this zip; nothing needs them.
5. No Phase 5/6 audit has been run in the new pipeline. Use `mode: audit` when you want one.
6. Doc lag is 1 (this migration's session note). A DOC session folds it in later.

## Quality of the map
Built from your docs and a scan of every module's public API, not a line-by-line read. Big modules (prompt_store, settings_store, web_api, cloud_sync, data_store, app.js) are API-level. Cards written by PLAN will add function-level hints.

## Next
Attach `KSM_PROJECT_v001.zip`, paste the one-line prompt, add `goal: ...` (options in STATE "Next task").
