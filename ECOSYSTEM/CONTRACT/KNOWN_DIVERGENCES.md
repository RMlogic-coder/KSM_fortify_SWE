# Known divergences (differences on purpose)

Last updated: 2026-11-08 20:30
A difference between platforms is fine when it has a row here. A shared vector case that a platform fails must carry the KD id (`known_divergence`), otherwise the run FAILS.
Status: `open` (owner decision pending), `accepted` (deliberate, stays), `closed` (resolved by a CHG).

| ID | Feature | Differs | What differs | Why | Status |
|---|---|---|---|---|---|
| KD-001 | F008 | py vs android | Android finds the trigger phrase even when the model writes odd spaces (non-breaking space, narrow no-break space, double space, line break between words). Python tests plain `phrase in reply.lower()` and misses them. Vectors `t07`-`t09` in `trigger_phrase.json`; run `python3 ECOSYSTEM/CONTRACT/test_vectors/run_py.py` (verified 2026-11-08: Python gives False on all three). | Android fix after the first phone run; the same miss can happen on the desktop | **open** (owner decides: Python adopts it, or keep) |
| KD-002 | F013 | py vs android | Config listener: Python has a backoff timer and a watchdog; Android has no backoff, a 30 s `kick()` instead | phone lifecycle; documented in Android CHANGELOG (A8) | accepted |
| KD-003 | F013 | py vs android | Seeding of settings skips Android-only settings | Android-only settings have no desktop twin | accepted |
| KD-004 | F011 | py vs android | Scan input: desktop captures the screen; phone takes an image (gallery, camera, share sheet) | a phone cannot capture other apps' screens | accepted |
| KD-005 | F018 | py vs android | Desktop writes with a service account (bypasses rules); Android signs in as the owner and is under the rules | design of the access model | accepted |
