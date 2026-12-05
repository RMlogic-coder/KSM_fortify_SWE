KSM ANDROID PROJECT: one zip, one line.

OWNER: unzip is NOT needed. Attach THIS zip to a new chat and paste the one-line prompt below. Nothing else.

ONE-LINE PROMPT (copy):
Read README_FIRST.txt, then RULEBOOK_DEVELOPER_GUIDE.md and ACTIVE_DOCS/STATE.md, then do the next phase exactly as STATE.md says (Python code in SPEC_PYTHON is the specification) and give me the updated project zip.

For other jobs (documentation fold, fix a build error, split a phase, audit) use the prompts in STARTER_PROMPTS.md.

AI: follow the rulebook. This zip holds CODE/android (the app), SPEC_PYTHON (desktop code, read-only), ACTIVE_DOCS (STATE.md first), PACKS (Python slices per phase), tools. At the end return ONE updated zip made with `python tools/make_upload_zip.py KSM_ANDROID_after_<PHASE>.zip` (it includes SPEC_PYTHON; never PASSIVE_DOCS).
OWNER keeps PASSIVE_DOCS on the PC only (old notes and guides). It is not in this zip.
