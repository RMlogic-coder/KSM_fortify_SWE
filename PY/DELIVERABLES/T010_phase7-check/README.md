# T010: Phase 7 check (no feature code)

Last updated: 2026-11-09

Run in the sandbox on a fresh unzip (levels reached are L2 at most):
| Check | Result |
|---|---|
| `cd PY/CODE && python -m pytest -q` (after `pip install -r requirements.txt --break-system-packages --ignore-installed PyJWT`, plus `pip install pytest`) | 991 passed, 0 failed |
| `cd PY/CODE/tests/ui && npm install && npm test` | 80 passed, 0 failed |
| `cd PY/CODE/firebase/rules_tests && npm run test:sim` | 134 of 134 scenarios agree, 0 failed |
| `npm test` (real emulator) | NOT run: Java exists but the emulator jar download (storage.googleapis.com) is blocked in the sandbox |
| `python3 ECOSYSTEM/CONTRACT/test_vectors/run_py.py` | `task_ext_read`, `completion_efficiency`, `compat_matrix` all PASS; 3 KNOWN (t07, t08, t09, all KD-001, trigger phrase spaces); "py vectors: OK" |
| `python3 tools/validate.py . --scope py` | see session note |

You now have: `OWNER_CHECKLIST.md` (25 numbered real-world steps with expected results: rules, Matrix and DONE screens, timer safety, old Android, preparation for T013).
FEATURES: py raised to L2 for F019, F020, F021, F022, F025 (suites proved them); F023 and F024 stay L2; nothing is L3 (no owner confirmation in this session).
No file under `PY/CODE/` changed. Contract impact: none (docs and checklists).
