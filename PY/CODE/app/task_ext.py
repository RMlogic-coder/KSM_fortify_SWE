"""
task_ext.py
-----------
Phase 7 (T003): the generic reader/writer rules for the task extension slots (`tasks/<id>/ext/<module>/...`).
Contract: `firebase/DATA_LAYOUT.md` "Extension slots" (client rules R1 to R9) and `ECOSYSTEM/CHANGES/CHG-001.md`.

No I/O and no Firebase imports: pure functions, so the same logic is easy to test and to port.

Reader (tolerant): `ext_of`, `module_of`, `stored_version`, `review_is_current`.
  R1 unknown modules and fields are ignored, R2 a module with a higher `v` than the caller implements is ignored whole,
  R4 a missing, malformed or version-less module means "missing" (defaults), R8 a stored review is current only when
  `review/math.done_ms` equals the task's `done_at`.
Writer: `ext_paths` turns a dict of changed paths into the flat multi-path keys for ONE update (R3), validating names and
  values (R6: text up to 20000 characters, no arrays, no null stored inside a value; a top-level `None` deletes that path).
  `clean_ext` does the same for the whole `ext` block of a NEW task.
"""

from __future__ import annotations

import copy
import re
from typing import Any, Callable, Optional

MODULE_RE = re.compile(r"^[a-z][a-z0-9_]{0,29}$")        # same as the rules file
PART_RE = re.compile(r"^[A-Za-z0-9_-]{1,60}$")           # one path part inside a module
MAX_VALUE_CHARS = 20000                                  # R6
MAX_DEPTH = 8
EXT_PATH_RE = re.compile(r"^ext/[a-z][a-z0-9_]{0,29}/.+")
EXT_VERSION_RE = re.compile(r"^ext/([a-z][a-z0-9_]{0,29})/v$")


class ExtError(ValueError):
    """A module name, path or value that the contract does not allow. The text is safe to show to the owner."""


# ----------------------------------------------------------------------------
# Reader
# ----------------------------------------------------------------------------

def _whole(v: Any) -> Optional[int]:
    """`v` as a whole number of 1 or more, else None (bool, text, 1.5 and 0 are not valid versions)."""
    if isinstance(v, bool):
        return None
    if isinstance(v, int):
        return v if v >= 1 else None
    if isinstance(v, float) and v == v and v not in (float("inf"), float("-inf")) and v.is_integer():
        return int(v) if v >= 1 else None
    return None


whole_version = _whole      # public name for other modules


def ext_of(rec: Any) -> dict:
    """A safe copy of `rec["ext"]`; `{}` when the record or the block is missing or not a dict."""
    try:
        block = rec.get("ext") if isinstance(rec, dict) else None
        return copy.deepcopy(block) if isinstance(block, dict) else {}
    except Exception:  # noqa: BLE001 - a strange stored value must never reach the screen as an error
        return {}


def stored_version(rec: Any, name: str) -> Optional[int]:
    """The stored `v` of a module, or None when the module is missing, malformed or has no valid `v` (whatever its size)."""
    if not isinstance(name, str) or not MODULE_RE.match(name):
        return None
    block = rec.get("ext") if isinstance(rec, dict) else None
    mod = block.get(name) if isinstance(block, dict) else None
    return _whole(mod.get("v")) if isinstance(mod, dict) else None


def module_of(rec: Any, name: str, known_version: int) -> Optional[dict]:
    """The module `name` of a stored task as a copy, or None (R1, R2, R4): missing, a bad module name, not a dict, no valid `v`,
    or `v` higher than `known_version` (written by a newer client: ignored whole). A LOWER `v` is returned as it is."""
    v = stored_version(rec, name)
    if v is None or v > known_version:
        return None
    return copy.deepcopy(rec["ext"][name])


def review_is_current(rec: Any) -> bool:
    """R8: the stored `review/math` result counts only when its `done_ms` equals the task's `done_at` (a reopen and a new
    completion on another client leaves a stale review behind)."""
    math = module_of(rec, "review", 1)
    math = math.get("math") if isinstance(math, dict) else None
    if not isinstance(math, dict) or not isinstance(rec, dict):
        return False
    done_ms, done_at = math.get("done_ms"), rec.get("done_at")
    if isinstance(done_ms, bool) or isinstance(done_at, bool):
        return False
    return isinstance(done_ms, (int, float)) and isinstance(done_at, (int, float)) and int(done_ms) == int(done_at)


# ----------------------------------------------------------------------------
# Writer
# ----------------------------------------------------------------------------

def _check_value(value: Any, where: str, text_filter: Optional[Callable[[str], str]], depth: int = 0) -> Any:
    """A value that may be stored (R6), returned cleaned. Raises ExtError."""
    if depth > MAX_DEPTH:
        raise ExtError(f"{where}: the value is nested too deeply.")
    if isinstance(value, bool) or isinstance(value, int):
        return value
    if isinstance(value, float):
        if value != value or value in (float("inf"), float("-inf")):
            raise ExtError(f"{where}: that number cannot be stored.")
        return value
    if isinstance(value, str):
        if len(value) > MAX_VALUE_CHARS:
            raise ExtError(f"{where}: the text is longer than {MAX_VALUE_CHARS} characters.")
        return text_filter(value) if text_filter else value
    if isinstance(value, dict):
        if not value:
            raise ExtError(f"{where}: an empty value cannot be stored.")
        out = {}
        for k, v in value.items():
            if not isinstance(k, str) or not PART_RE.match(k):
                raise ExtError(f"{where}: '{str(k)[:30]}' is not an allowed key.")
            if v is None:
                raise ExtError(f"{where}/{k}: null cannot be stored inside a value.")
            out[k] = _check_value(v, f"{where}/{k}", text_filter, depth + 1)
        return out
    raise ExtError(f"{where}: lists and other types are not allowed (use a keyed map).")


def _check_version(version: Any) -> int:
    v = _whole(version) if not isinstance(version, float) else None
    if v is None:
        raise ExtError("The module version must be a whole number of 1 or more.")
    return v


def ext_paths(module: Any, version: Any, fields: Any, text_filter: Optional[Callable[[str], str]] = None) -> dict:
    """Turns `{"sessions/s1": {...}, "estimate_min": 90, "note": None}` into the flat keys of ONE multi-path update:
    `{"ext/<module>/v": version, "ext/<module>/sessions/s1": {...}, "ext/<module>/estimate_min": 90, "ext/<module>/note": None}`.
    `None` deletes that path. Raises ExtError for a bad module name, a bad path part, a path touching `v`, an empty
    change, or a value the contract does not allow (text over 20000 characters, lists, null inside a value)."""
    if not isinstance(module, str) or not MODULE_RE.match(module):
        raise ExtError("That module name is not allowed.")
    ver = _check_version(version)
    if not isinstance(fields, dict) or not fields:
        raise ExtError("Nothing to change in the module.")
    out: dict = {f"ext/{module}/v": ver}
    for path, value in fields.items():
        parts = str(path).split("/") if isinstance(path, str) else []
        if not parts or any(not PART_RE.match(p) for p in parts):
            raise ExtError(f"'{str(path)[:40]}' is not an allowed path.")
        if parts[0] == "v":
            raise ExtError("The module version is set by the call, not as a field.")
        out[f"ext/{module}/{'/'.join(parts)}"] = None if value is None else _check_value(value, str(path), text_filter)
    return out


def clean_ext(ext: Any, text_filter: Optional[Callable[[str], str]] = None) -> dict:
    """The whole `ext` block of a NEW task, validated: `{module: {"v": n, ...}}`. Raises ExtError."""
    if not isinstance(ext, dict) or not ext:
        raise ExtError("The extension data must be a non-empty dict of modules.")
    out = {}
    for name, mod in ext.items():
        if not isinstance(name, str) or not MODULE_RE.match(name):
            raise ExtError("That module name is not allowed.")
        if not isinstance(mod, dict) or _check_version(mod.get("v")) is None:
            raise ExtError(f"Module '{name}' needs a version `v`.")
        out[name] = _check_value(mod, name, text_filter)
    return out


def is_ext_key(key: Any) -> bool:
    """True for a multi-path key that stays inside a module (`ext/<module>/<path>`), the only new keys `set` and `done` may carry."""
    if not isinstance(key, str) or not EXT_PATH_RE.match(key):
        return False
    return all(PART_RE.match(p) for p in key.split("/")[2:])
