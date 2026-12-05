# CHG-###: short title

ID: CHG-###
Date: YYYY-MM-DD
Origin: py | android | web | ecosystem
Reference: py | android | web
Features: F001, F002
Impact: py=origin; android=logic; web=none

<!-- Impact values per platform: origin (yours) | none (no effect) | internal (refactor, no behavior change, say why) | ui | logic | data | contract.
     List EVERY platform. Write this file in the same session that changed the behavior; never edit it later (add CHG-### starting "Correction:"). -->

## Intent
[One paragraph: why the change was made.]

## Behavior before and after
[What the user or system sees, not code. Before: ... After: ...]

## Contract delta
[Exact Firebase paths and fields, rule changes, prompt text, constants, trigger phrases, setting keys. "none" only if nothing on the wire or in a shared text changed.
If an artifact owned by another platform must change, say which file and exactly what.]

## Test vectors
[Which file in CONTRACT/test_vectors/ holds the cases, and the case ids. Or: "none: <why this cannot be machine-checked>".]

## Edge cases and traps
[What bit the origin platform. Timing, locale, odd input, API limits. One line each.]

## Reference code
[Origin platform, version (its STATE Version), files and symbols, line ranges. Extract a verbatim slice with:
 python3 tools/make_pack_slice.py <spec file> <code root> <out.md>   (spec lines: path:START-END)]

## Compatibility
[Can old clients coexist? What must be published or deployed first (rules before apps)? Anything that breaks if one platform is behind?]

## Platform hints
[One line per impacted platform: where to start (use SYMBOL_MAP.md), size S/M, known traps for that platform. The porting session decides the implementation.]
