# Project state

**Project:** KSM Android (native Java twin of the desktop app; package `com.ksm.central.v2`)
**Last updated:** 2026-11-08 20:30
**Version:** 1
**Status:** READY
<!-- Status: READY | IN PROGRESS | INTERRUPTED -->
**Docs current through:** A20 (old template; the A7 to A20 notes were folded on 2026-11-07 20:00)
**Code at:** A20 (code untouched by the 2026-11-08 migration; later fixes of 2026-11-08 are already in it, see Known issues)
**Doc lag:** 1
<!-- Doc lag = number of unfolded notes below. 3+ -> DOC mode forced. 6+ -> coding refused unless user types `force`. Spec lag is derived from ECOSYSTEM/SYNC.md. -->
**Audit due:** no

## Goal
*(none set)* Next real work is the owner's first Gradle build and then A21 (real-device acceptance).

## Current phase
Native Android app, phases A0 to A21 (full parity with the desktop). **A0 to A20 are done in code** (398 to 399 JVM tests); **A21** (acceptance on real devices, run by the owner) is next, after the owner's first `gradlew test` / `assembleDebug` / `assembleRelease`.
Java 8 APIs in `core/`, classic Views, minSdk 26, compile/target 34, AGP 8.2.2, Gradle 8.5, version 2.0.0-a20.

## Last completed work
2026-11-08 20:30 (T001): project migrated to the pipeline template inside the KSM_ECOSYSTEM master (old rulebook rules ported to PROJECT_RULES.md, old STATE kept in ROADMAP, SPEC_PYTHON copy dropped: `PY/CODE` is read directly). Code unchanged. Report: `DELIVERABLES/T001_map-and-migration/MIGRATION_REPORT.md`.
Before that: A20 (parity table, release setup) and the phone fixes of 2026-11-08 (trigger phrase odd spaces, `RegexFlags`, rotation handling).

## Resume point
*(none)*

## Unfolded session notes
- SESSION_2026-11-08_2030_T001.md: migration to the pipeline template inside the ecosystem master
<!-- one per line: - SESSION_YYYY-MM-DD_HHMM_T001.md: one-line summary -->

## Next task
T002 (ready): fix compile or build errors from the owner's first Gradle build. Needs the Gradle error text: paste it after the prompt (`scope: android`, `task: T002`). With no error text the session stops and asks for it.
Then the owner's phone checks and A21 (T003, stub). Ecosystem items for this platform: none open (no CHG, spec lag 0).

## Known issues (full list: ROADMAP "Known open issues (migrated from old STATE)")
- Old STATE contradicts itself on the build: it says A8 to A20 Android classes were never built, but also records a first phone run on 2026-11-08 (signs in, Synced). Treat compile as proven only for what the owner ran; confirm with the owner.
- Phone chat 2026-11-08: model wrote the trigger phrase, no validation ran; odd-space tolerance added in `ChatEngine.replyContainsTrigger` (KD-001, Python does not do it); not confirmed as the cause.
- A20 release build (R8 on, signing from `keystore.properties`) never run: a release-only crash means a missing keep rule.
- Many phone checks are still pending (A4-A6, A8-A15; list in ROADMAP). Sync chip covers tasks only; Done/Reopen buttons not built (desktop has none).
- JVM tests cannot catch Android-only API limits (lesson: `UNICODE_CHARACTER_CLASS`); watch the Event/Debug log for ERROR lines after each build.
