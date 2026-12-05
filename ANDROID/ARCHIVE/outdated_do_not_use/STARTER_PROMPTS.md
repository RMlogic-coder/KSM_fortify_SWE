# Starter prompts (attach the ONE project zip, then paste one prompt)

## 0. The normal prompt (one line: the next phase)
Read README_FIRST.txt, then RULEBOOK_DEVELOPER_GUIDE.md and ACTIVE_DOCS/STATE.md, then do the next phase exactly as STATE.md says (Python code in SPEC_PYTHON is the specification) and give me the updated project zip.

## A. First-time orientation (any session)
Read RULEBOOK_DEVELOPER_GUIDE.md, then ACTIVE_DOCS/STATE.md. Do not read anything else yet.
Tell me in 5 lines: current phase, next planned work, whether this is a Type 1 or Type 2 session.

## B. Type 1: Android coding session (one named phase; the long form of prompt 0)
I am the owner of the KSM project. This is a TYPE 1 coding session for the native Android app, phase [A##: name].
Follow RULEBOOK section 3 (Type 1) and section 7. Read only STATE.md and the files it lists for this phase
(ACTIVE_DOCS/TIER_B_structural/phases/A##.md, CODE_MAP.md, PACKS/A##_PYTHON_PACK.md, plus only the Java files the phase touches). The desktop code is in SPEC_PYTHON (read-only).
Do only this phase. Python code in SPEC_PYTHON is the specification; where it differs from the phase file, follow Python and tell me.
core/ uses Java 8 APIs only. Run the tests with tools/run_jvm_tests.sh. At the end give me: changed files, JVM test result,
what I must check on my phone, one Tier A note, STATE.md updated (that is the handoff), CODE_MAP rebuilt, and the next
phase's Python pack spec + pack. Give me the updated project zip made with tools/make_upload_zip.py.
If you run low on room, stop at a clean point and write STATE.md for what is done.

## C. Type 2: Documentation session
Follow RULEBOOK section 3, Type 2. Fold the un-folded Tier A notes listed in STATE.md into CHANGELOG/ROADMAP/README as
consolidated prose, give me the list of notes to move to PASSIVE_DOCS/retired_session_notes/, update STATE.md. Do not touch code.

## D. Scope or split a phase
Follow RULEBOOK section 4, steps 1 to 3. Phase: [A##]. Count the Python lines it must read and estimate the Java lines.
If over the size target, split it in ROADMAP.md and phases/. Do not write code.

## E. Fix a build error (small)
Type 1, no new feature. Here is the Gradle message: [paste]. Read STATE.md, CODE_MAP.md, and only the file named in the error.
Fix it, add the line to the current Tier A note, and update STATE.md if needed.

## F. Audit before trusting "done"
Verify the claims in CHANGELOG for [phase] against the actual code (not comments). List each gap as a correction note
(RULEBOOK section 4, step 6). Do not rewrite the original claim.
