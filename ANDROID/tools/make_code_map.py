#!/usr/bin/env python3
"""Rebuilds ACTIVE_DOCS/CODE_MAP.md from the first Javadoc sentence of every class. Run from the project root at the end of a coding session."""
import os, re
base = 'CODE/android/app/src/main/java/com/ksm/central/v2'
out = ['# Code map (Android)', '', '**Last updated:** (set by the session)', '',
       'Read THIS instead of opening Java files. One line per class: size in bytes, then its own first Javadoc sentence (auto-extracted by `tools/make_code_map.py`; rerun it at the end of a coding session). Open a file only if the phase needs it (see the phase file and STATE.md).', '',
       'Package rule: `core/` = pure Java 8 APIs, no Android imports, JVM tested (`sh CODE/android/tools/run_jvm_tests.sh`). `cloud/`, `data/`, `ui/`, `util/` = Android classes, only the owner\'s Gradle build checks them. Python twin = the desktop module the class copies (Python wins).', '']
for pkg in ['core', 'cloud', 'data', 'ui', 'util', '']:
    d = os.path.join(base, pkg)
    files = sorted(f for f in os.listdir(d) if f.endswith('.java') and os.path.isfile(os.path.join(d, f)))
    if not files:
        continue
    out.append(f'## {pkg or "(root)"}/')
    for f in files:
        s = open(os.path.join(d, f), encoding='utf-8').read()
        m = re.search(r'/\*\*(.*?)\*/\s*(?:@\w+[^\n]*\n\s*)*(?:public\s+)?(?:final\s+|abstract\s+)*(?:class|interface|enum)\s', s, re.S)
        desc = ''
        if m:
            t = re.sub(r'\n\s*\*\s?', ' ', m.group(1)); t = re.sub(r'<[^>]+>|\{@\w+\s+([^}]*)\}', r'\1', t); t = re.sub(r'\s+', ' ', t).strip()
            desc = re.split(r'(?<=[.!?])\s', t)[0][:170]
        out.append(f'- `{f}` ({len(s.encode())}): {desc or "(no Javadoc)"}')
    out.append('')
out += ['## Tests', 'Test classes (`src/test/java/.../core/`) are named after the class they test. Golden files from Python are in `src/test/resources/*.json`, made by `tools/make_*_fixtures.py`. Do NOT read them; run them.', '',
        '## Resources', 'Layouts, drawables, themes in `app/src/main/res/`. Read only the one a phase touches (`fragment_matrix.xml` for Matrix work).', '']
open('ACTIVE_DOCS/CODE_MAP.md', 'w').write('\n'.join(out))
print('code map written')
