"""Makes everything Android phase A7 needs from the REAL desktop code (never retyped):

  <android>/app/src/main/assets/prompt_templates.json   the shipped prompt blocks, layouts and constants (the app reads it)
  <android>/app/src/test/resources/prompt_templates.json   an identical copy for the JVM tests
  <android>/app/src/test/resources/prompts/golden_<role>.txt   the four default prompts, placeholders filled, byte for byte
  <android>/app/src/test/resources/prompt_cases.json    cases for every Java rule, each answer given by the Python function

Run from anywhere:
    python make_prompt_fixtures.py <path to KSM_PROJECT/CODE> <path to the android folder>

Touches no network, no real settings folder, no real data. Also checks, as the desktop test does, that the default
prompts still equal the Phase 4 fixtures word for word (stops with an error if not).
"""
import copy
import json
import os
import sys
import tempfile
from pathlib import Path

CODE = Path(sys.argv[1]).resolve()
ANDROID = Path(sys.argv[2]).resolve()
os.environ["KSM_CONFIG_DIR"] = tempfile.mkdtemp(prefix="ksm-fixture-config-")
os.environ["KSM_DISABLE_KEYRING"] = "1"
sys.path.insert(0, str(CODE))

from app import config, prompt_store as ps, prompt_templates as pt  # noqa: E402

ASSETS = ANDROID / "app" / "src" / "main" / "assets"
RES = ANDROID / "app" / "src" / "test" / "resources"
ASSETS.mkdir(parents=True, exist_ok=True)
(RES / "prompts").mkdir(parents=True, exist_ok=True)

OLD_FILE = {"chat": "general_helper.txt", "task_extraction": "task_translation_prompt.txt",
            "audit": "strategy_audit.txt", "screen_scan": "screen_analyzer.txt"}


def write(path: Path, text: str) -> None:
    with open(path, "w", encoding="utf-8", newline="") as f:
        f.write(text)


# ---------------------------------------------------------------- 1. the shipped templates
roles = {}
for role in pt.ROLES:
    blocks = pt.load_shipped(role)          # the desktop's own parser: a damaged file stops here
    roles[role] = {
        "layout": [{"id": e[0], "kind": pt.INSERT if e[0] == pt.INSERT else e[1]} for e in pt.LAYOUTS[role]],
        "blocks": {b.id: {"locked": b.locked, "tight": b.tight, "text": b.text} for b in blocks},
    }
templates = {
    "template_version": pt.TEMPLATE_VERSION,
    "trigger_phrase": pt.TASK_TRIGGER_PHRASE,
    "filled_tokens": list(pt.FILLED_TOKENS),
    "left_as_written_tokens": list(pt.LEFT_AS_WRITTEN_TOKENS),
    "extraction_label_patterns": list(pt.EXTRACTION_LABEL_PATTERNS),
    "duplicate_marker": pt.DUPLICATE_MARKER,
    "roles": roles,
}
asset_text = json.dumps(templates, indent=1, ensure_ascii=False) + "\n"
write(ASSETS / "prompt_templates.json", asset_text)
write(RES / "prompt_templates.json", asset_text)     # same bytes for the JVM tests (run_jvm_tests.sh checks they stay identical)

# ---------------------------------------------------------------- 2. the four default prompts (byte for byte)
default_ctx = {"user_name": config.USER_NAME, "assistant_name": config.ASSISTANT_NAME, "user_profile": config.USER_PROFILE}
for role in pt.ROLES:
    text = pt.fill(pt.shipped_text(role))
    old = (CODE / "tests" / "fixtures" / "phase4_prompts" / OLD_FILE[role]).read_text(encoding="utf-8")
    old_filled = (old.replace("{USER_NAME}", config.USER_NAME).replace("{ASSISTANT_NAME}", config.ASSISTANT_NAME)
                  .replace("{USER_PROFILE}", config.USER_PROFILE))
    assert text == old_filled.strip("\n"), f"{role}: the default prompt no longer equals the Phase 4 fixture"
    write(RES / "prompts" / f"golden_{role}.txt", text)

# ---------------------------------------------------------------- 3. cases
CTX_ALT = {"user_name": "Asha", "assistant_name": "Bot", "user_profile": "a nurse {USER_NAME}"}


def with_ctx(ctx, fn):
    """Runs fn with config set to ctx (the desktop reads config at call time)."""
    old = (config.USER_NAME, config.ASSISTANT_NAME, config.USER_PROFILE)
    config.USER_NAME, config.ASSISTANT_NAME, config.USER_PROFILE = ctx["user_name"], ctx["assistant_name"], ctx["user_profile"]
    try:
        return fn()
    finally:
        config.USER_NAME, config.ASSISTANT_NAME, config.USER_PROFILE = old


def enc(x):
    """Python tuples to JSON lists."""
    return json.loads(json.dumps(x))


cases = {"default_context": default_ctx, "alt_context": CTX_ALT}

# --- assemble + fill
assemble_cases = []
extras_sets = [[], [[20, "SECOND EXTRA"], [10, "FIRST EXTRA"], [5, "   "]], [[1, "ONE\n\n"], [1, "TIE"], [0.5, "HALF"], [-3, "\nNEG"]]]
overrides_sets = [{}, {"behaviour": "BE SHORT", "trigger_rule": "HACKED", "identity": "I am {ASSISTANT_NAME}\nfor {USER_NAME}"},
                  {"mission": "M", "tone": "\n\nT\n\n", "dedup_rules": "D", "role": "R", "job": "J", "rules": "Never password"}]
disabled_sets = [[], ["scale", "trigger_rule", "confirmation", "dedup_rules", "tone", "mission", "rules", "analysis"], ["dedup_rules"]]
for role in pt.ROLES:
    shipped = pt.load_shipped(role)
    for ex in extras_sets:
        for ov in overrides_sets:
            for dis in disabled_sets:
                for ctx in ((default_ctx, CTX_ALT) if ov is overrides_sets[1] else (default_ctx,)):
                    text = with_ctx(ctx, lambda: pt.fill(pt.assemble(role, shipped, ov, dis, [tuple(e) for e in ex])))
                    assemble_cases.append({"role": role, "extras": ex, "overrides": ov, "disabled": dis, "ctx": ctx,
                                           "expected": text})
cases["assemble"] = assemble_cases

# --- fill
fill_texts = ["{ASSISTANT_NAME} helps {USER_NAME}, {USER_PROFILE}; say {TRIGGER_PHRASE}. {FULL_SESSION_CONTEXT} {OTHER}",
              "{USER_PROFILE} {USER_PROFILE}", "", "{user_name} {{USER_NAME}} {USER_NAME", "{TRIGGER_PHRASE}"]
cases["fill"] = [{"text": t, "ctx": c, "expected": with_ctx(c, lambda: pt.fill(t))} for t in fill_texts for c in (default_ctx, CTX_ALT)]

# --- wire
good = {r: pt.fill(pt.shipped_text(r)) for r in pt.ROLES}
wire_inputs = [("chat", "nothing here"), ("chat", "ok TASK ADDTION INITIATED ok"), ("chat", good["chat"]),
               ("task_extraction", "just words"), ("task_extraction", good["task_extraction"]),
               ("task_extraction", good["task_extraction"].replace("DUPLICATE_DETECTED", "x")),
               ("task_extraction", good["task_extraction"].replace("task :-", "task-")),
               ("task_extraction", "duplicate_detected TASK:- IMPORTANCE :- urgency:- Expected Completion Date :- expected completion time:-"),
               ("task_extraction", "task :-"), ("audit", ""), ("screen_scan", ""), ("bogus", "x")]
cases["wire"] = [{"role": r, "text": t, "expected": pt.wire_problems(r, t)} for r, t in wire_inputs]

# --- check_text (including non-text input)
long_ok = "a" * ps.MAX_BLOCK_CHARS
astral_ok = "\U0001F600" * ps.MAX_BLOCK_CHARS            # 4000 characters in Python (8000 UTF-16 units in Java)
astral_long = "\U0001F600" * (ps.MAX_BLOCK_CHARS + 1)
check_inputs = [
    ("chat", "plain text"), ("chat", ""), ("chat", "Say Task Addtion Initiated now"), ("chat", "use {TRIGGER_PHRASE}"),
    ("task_extraction", "has DUPLICATE_DETECTED inside"), ("task_extraction", "has duplicate_detected inside"),
    ("task_extraction", "task :- x"), ("task_extraction", "TASK:- x"), ("task_extraction", "Importance :- 3"),
    ("task_extraction", "urgency:-"), ("task_extraction", "expected completion date :- today"),
    ("task_extraction", "expected completion time:-"), ("task_extraction", "task :-"),
    ("task_extraction", "task :- and DUPLICATE_DETECTED and task addtion initiated"),
    ("chat", "DUPLICATE_DETECTED and task :- are fine in chat"), ("audit", "task :- fine in audit"),
    ("chat", long_ok), ("chat", long_ok + "a"), ("chat", astral_ok), ("chat", astral_long),
    ("chat", "key gsk_" + "a" * 20), ("chat", "key gsk_" + "a" * 19), ("chat", "AIza" + "B" * 30), ("chat", "AIza" + "B" * 29),
    ("chat", "AIza" + "B_-" * 10),
    ("chat", "hi {FOO} {USER_NAME} {bar} {BAZ_1} {_} {X} {1A} {FOO}"), ("chat", "{FULL_SESSION_CONTEXT} {TRIGGER_PHRASE}"),
    ("chat", "{_1} {a_B} {A_b}"), ("screen_scan", "{ZED} {ALPHA}"),
    ("chat", None), ("chat", 5), ("chat", ["a"]), ("chat", True), ("chat", {"a": 1}),
]
check_cases = []
for role, text in check_inputs:
    errs, warns = ps.check_text(role, text)
    check_cases.append({"role": role, "text": text, "errors": errs, "warnings": warns})
cases["check_text"] = check_cases

# --- estimate_tokens
est_inputs = ["", "a", "abcd", "abcde", "\U0001F600", "\U0001F600" * 4, "x" * 6001, "é" * 7]
cases["estimate_tokens"] = [{"text": t, "expected": ps.estimate_tokens(t)} for t in est_inputs]

# --- block_kind / layout ids
kind_ids = ["identity", "behaviour", "trigger_rule", "confirmation", "scale", "extra", "x-abc", "x-", "x-abc\n", "x-" + "a" * 57,
            "x-" + "a" * 58, "x-a b", "data_description", "mission", "role", "output_format", "bogus", "", "input_context", "dedup_reply"]
cases["block_kind"] = [{"role": r, "id": i, "expected": ps.block_kind(r, i)} for r in pt.ROLES for i in kind_ids]
cases["layout_ids"] = {r: {"all": ps.layout_ids(r), "editable": ps.editable_layout_ids(r), "locked": sorted(ps.locked_layout_ids(r))}
                       for r in pt.ROLES}
cases["locked_block_ids"] = sorted(pt.LOCKED_BLOCK_IDS)

# --- stores for apply_changes / build_now / insert_blocks (no network, no files)
store = ps.PromptStore(cloud=None, cache_path=Path(tempfile.mkdtemp()) / "none.json", switch=lambda: False,
                       configured=lambda: False, keep=lambda: 30, clock=lambda: 0, author="fixture")


def node_for(role, blocks, name="Test"):
    return {"name": name, "description": "", "role": role, "builtin": False, "template_version": 1, "version": 3,
            "updated_at": 0, "updated_by": "", "blocks": blocks}


def blk(text, enabled=True, **kw):
    d = {"text": text, "enabled": enabled}
    d.update(kw)
    return d


apply_cases = []


def add_apply(label, role, blocks, changes):
    node = node_for(role, copy.deepcopy(blocks))
    out_blocks, errors, warnings = store._apply_changes(node, copy.deepcopy(changes))
    apply_cases.append({"name": label, "role": role, "blocks": blocks, "changes": changes,
                        "expected": {"blocks": out_blocks, "errors": errors, "warnings": warnings}})


add_apply("empty change", "chat", {}, {})
add_apply("text change", "chat", {}, {"behaviour": {"text": "BE SHORT"}})
add_apply("locked refused", "chat", {}, {"trigger_rule": {"text": "x"}, "confirmation": {"enabled": False}})
add_apply("unknown block", "chat", {}, {"nope": {"text": "x"}, "x-": {"text": "y"}})
add_apply("not a dict", "chat", {}, {"behaviour": "text", "scale": 5, "identity": ["a"]})
add_apply("remove custom", "chat", {"x-abc": blk("T", title="C", order=2)}, {"x-abc": None})
add_apply("remove layout refused", "chat", {"behaviour": blk("B")}, {"behaviour": None, "extra": None})
add_apply("trigger phrase in text", "chat", {}, {"behaviour": {"text": "say task addtion initiated"}})
add_apply("extraction label", "task_extraction", {}, {"dedup_rules": {"text": "task :- x"}, "analysis": {"text": "DUPLICATE_DETECTED"}})
add_apply("too long", "chat", {}, {"scale": {"text": "a" * 4001}})
add_apply("astral not too long", "chat", {}, {"scale": {"text": "\U0001F600" * 4000}})
add_apply("secret shape", "chat", {}, {"scale": {"text": "gsk_" + "z" * 24}})
add_apply("unknown placeholder warns", "chat", {}, {"scale": {"text": "x {ZED} {USER_NAME}"}, "behaviour": {"text": "{AA} {AA}"}})
add_apply("text not a string", "chat", {}, {"scale": {"text": 5}, "behaviour": {"text": None}})
add_apply("switch off shipped block", "chat", {}, {"scale": {"enabled": False}})
add_apply("switch off already stored", "chat", {"scale": blk("mine")}, {"scale": {"enabled": False}})
add_apply("enabled not bool", "chat", {}, {"scale": {"enabled": "no"}, "behaviour": {"enabled": 1}})
add_apply("switch on", "chat", {"scale": blk("mine", False)}, {"scale": {"enabled": True}})
add_apply("custom new with title and order", "chat", {}, {"x-new": {"text": "C", "title": "My block", "order": 5}})
add_apply("custom title too long", "chat", {}, {"x-new": {"text": "C", "title": "t" * 101}})
add_apply("custom title astral limit", "chat", {}, {"x-new": {"text": "C", "title": "\U0001F600" * 100}})
add_apply("custom title not text", "chat", {}, {"x-new": {"text": "C", "title": 5}})
add_apply("order not a number", "chat", {}, {"x-new": {"text": "C", "order": "1"}, "extra": {"text": "E", "order": True}})
add_apply("order float", "chat", {}, {"extra": {"text": "E", "order": 1.5}, "x-n": {"order": 2}})
add_apply("order ignored for layout", "chat", {}, {"scale": {"text": "S", "order": 9, "title": "ignored"}})
add_apply("extra new", "chat", {}, {"extra": {"text": "more"}})
add_apply("custom without text", "chat", {}, {"x-new": {"title": "T"}})
add_apply("layout enabled without stored text and no text", "audit", {}, {"mission": {"enabled": True}})
add_apply("total too large", "chat", {"x-a": blk("a" * 4000, title="a"), "x-b": blk("b" * 4000, title="b"),
                                       "x-c": blk("c" * 4000, title="c"), "x-d": blk("d" * 4000, title="d"),
                                       "x-e": blk("e" * 4000, title="e")}, {"extra": {"text": "e"}})
add_apply("mixed", "task_extraction", {"x-a": blk("A", title="A", order=1)},
          {"x-a": {"text": "A2"}, "identity": {"text": "I"}, "output_format": {"text": "x"}, "x-b": {"text": "B", "order": 0}, "zz": None})
cases["apply_changes"] = apply_cases

build_cases = []


def add_build(label, role, blocks, from_cloud=False, store_warnings=(), pid="p1", node=True):
    store._from_cloud = from_cloud
    store._warnings = list(store_warnings)
    n = node_for(role, copy.deepcopy(blocks)) if node else None
    got = store._build_now(role, n, pid)
    expected = got.as_dict()
    for ctx in (default_ctx,):
        build_cases.append({"name": label, "role": role, "node": None if n is None else {"blocks": blocks},
                            "prompt_id": pid, "from_cloud": from_cloud, "store_warnings": list(store_warnings),
                            "ctx": ctx, "expected": expected})
    # the same case with the alternative placeholders
    store._from_cloud = from_cloud
    store._warnings = list(store_warnings)
    alt = with_ctx(CTX_ALT, lambda: store._build_now(role, None if n is None else node_for(role, copy.deepcopy(blocks)), pid))
    build_cases.append({"name": label + " (alt context)", "role": role, "node": None if n is None else {"blocks": blocks},
                        "prompt_id": pid, "from_cloud": from_cloud, "store_warnings": list(store_warnings),
                        "ctx": CTX_ALT, "expected": alt.as_dict()})


for r in pt.ROLES:
    add_build(f"{r}: no node", r, {}, node=False)
    add_build(f"{r}: empty node", r, {})
add_build("chat: override identity from firebase", "chat", {"identity": blk("I am {ASSISTANT_NAME}, for {USER_NAME} ({USER_PROFILE})")}, from_cloud=True)
add_build("chat: override from cache with store warning", "chat", {"behaviour": blk("BE SHORT")}, store_warnings=["old warning"])
add_build("chat: disabled layout block", "chat", {"scale": blk("mine", False), "duplicate_check": blk("DC {TRIGGER_PHRASE}")})
add_build("chat: extras ordered", "chat", {"extra": blk("EXTRA", order=5), "x-a": blk("CUSTOM A", title="A", order=1),
                                           "x-b": blk("CUSTOM B", title="B", order=5), "x-c": blk("OFF", False, title="C", order=0)})
add_build("chat: disabled extra", "chat", {"extra": blk("EXTRA", False, order=5)})
add_build("chat: locked and unknown ids ignored", "chat", {"trigger_rule": blk("HACK"), "bogus": blk("x"), "scale": blk("S")})
add_build("chat: guard fails at use", "chat", {"behaviour": blk("say task addtion initiated"), "scale": blk("S2"),
                                              "extra": blk("a" * 4001)})
add_build("chat: secret at use", "chat", {"scale": blk("see gsk_" + "q" * 22)})
add_build("chat: total over limit", "chat", {f"x-{i}": blk(str(i) * 3900, title=str(i), order=i) for i in range(6)})
add_build("chat: soft warning", "chat", {"x-a": blk("w" * 3900, title="a"), "x-b": blk("v" * 3000, title="b", order=2)})
add_build("chat: only ignored blocks", "chat", {"trigger_rule": blk("HACK")})
add_build("extraction: edited", "task_extraction", {"identity": blk("I extract for {USER_NAME}"), "dedup_rules": blk("D"),
                                                    "x-1": blk("ANSWER SHORT", title="S", order=1)}, from_cloud=True)
add_build("extraction: label in text", "task_extraction", {"analysis": blk("task :- x"), "translation": blk("T")})
add_build("audit: edited", "audit", {"mission": blk("MISSION"), "tone": blk("TONE", False), "extra": blk("EX", order=1)})
add_build("screen_scan: no password warning", "screen_scan", {"rules": blk("do whatever")})
add_build("screen_scan: has both words", "screen_scan", {"rules": blk("hide password; plain text only")})
add_build("screen_scan: one word", "screen_scan", {"rules": blk("hide Password only")})
add_build("screen_scan: both words other case", "screen_scan", {"rules": blk("PASSWORD and PLAIN TEXT")})
add_build("screen_scan: all disabled", "screen_scan", {"role": blk("r", False), "job": blk("j", False), "rules": blk("x", False)})
cases["build_now"] = build_cases

insert_cases = []
for label, role, blocks in [
    ("none", "chat", {}),
    ("extra only", "chat", {"extra": blk("E", order=3)}),
    ("extra disabled empty", "chat", {"extra": blk("  ", False)}),
    ("extra enabled empty", "chat", {"extra": blk("")}),
    ("customs sorted", "chat", {"x-b": blk("B", title="", order=1), "x-a": blk("A", title="Aa", order=1),
                                "extra": blk("E", order=1), "x-c": blk("C", title="Cc", order=-1.5), "scale": blk("S")}),
    ("customs without order", "audit", {"x-z": blk("Z", title="z"), "x-y": blk("Y", title="y"), "tone": blk("T")}),
    ("mixed int float", "chat", {"x-a": blk("A", title="a", order=2), "x-b": blk("B", title="b", order=2.0), "x-c": blk("C", title="c", order=1.9)}),
]:
    node = node_for(role, copy.deepcopy(blocks))
    insert_cases.append({"name": label, "role": role, "blocks": blocks, "expected": store._insert_blocks(node)})
cases["insert_blocks"] = insert_cases

write(RES / "prompt_cases.json", json.dumps(cases, indent=1, ensure_ascii=False) + "\n")
print("wrote prompt_templates.json,", len(pt.ROLES), "golden prompts and",
      {k: len(v) for k, v in cases.items() if isinstance(v, list)})
