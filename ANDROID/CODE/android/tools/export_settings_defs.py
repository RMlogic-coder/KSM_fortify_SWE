"""Writes the desktop's setting definitions to JSON so the Android unit test can compare names, defaults,
kinds, scopes, limits and choices with the Java list (SettingDefs). Run from the Python project:

    python export_settings_defs.py <path to KSM_PROJECT/CODE> <output .json>

Nothing here changes the Python project. Re-run it (and re-run `gradlew test`) after any change to
`settings_store.py`.
"""
import json
import sys
from pathlib import Path


def main() -> int:
    if len(sys.argv) != 3:
        print(__doc__)
        return 2
    code = Path(sys.argv[1]).resolve()
    sys.path.insert(0, str(code))
    from app import settings_store as ss  # noqa: E402

    out = []
    for d in ss.SCHEMA:
        out.append({
            "key": d.key, "label": d.label, "group": d.group, "kind": d.kind, "default": d.default,
            "help": d.help, "restart": d.restart, "choices": list(d.choices),
            "minimum": d.minimum, "maximum": d.maximum, "service": d.service,
            "scope": d.scope, "hidden": d.hidden, "link": d.link, "placeholder": d.placeholder,
        })
    groups = [{"id": g[0], "title": g[1], "description": g[2]} for g in ss.GROUPS]
    Path(sys.argv[2]).write_text(json.dumps({"settings": out, "groups": groups}, indent=1, ensure_ascii=False) + "\n",
                                 encoding="utf-8")
    print(f"wrote {len(out)} settings to {sys.argv[2]}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
