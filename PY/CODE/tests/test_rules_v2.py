"""6A: the v2 Firebase rules file (Phase 6 layout). Structure checks in Python, plus the local rules simulator
(firebase/rules_tests/run_sim.js, needs Node). The real emulator run (`npm test` in firebase/rules_tests, needs Java)
is NOT part of pytest and has not been run in any session yet."""
import json
import re
import shutil
import subprocess
from pathlib import Path

import pytest

CODE = Path(__file__).resolve().parent.parent
RULES_PATH = CODE / "firebase" / "database.rules.json"
SIM_DIR = CODE / "firebase" / "rules_tests"
OWNER_UID = "xrjnpc7fcCNxCKzqwdwXze94ds02"


@pytest.fixture(scope="module")
def text():
    return RULES_PATH.read_text(encoding="utf-8")


@pytest.fixture(scope="module")
def rules(text):
    return json.loads(text)["rules"]


def _walk(node, path=""):
    if isinstance(node, dict):
        for k, v in node.items():
            yield path + "/" + k, v
            yield from _walk(v, path + "/" + k)


def test_only_the_owner_uid_appears_and_no_placeholder_is_left(text):
    assert "REPLACE_WITH_OWNER_UID" not in text
    uids = set(re.findall(r"auth\.uid === '([^']+)'", text))
    assert uids == {OWNER_UID}


def test_nothing_is_open_to_everyone(rules):
    for path, value in _walk(rules):
        if path.endswith((".read", ".write")):
            assert value is not True, path
            if isinstance(value, str):
                assert "auth != null" in value, path


def test_ksm_has_no_blanket_write_so_a_task_cannot_be_removed(rules):
    ksm = rules["ksm"]
    assert ".write" not in ksm
    assert ".write" not in ksm["tasks"]            # a whole-tasks overwrite is not allowed; only single tasks
    assert ".write" not in ksm["chats"]["$session"]


def test_task_write_rule_enforces_server_clock_required_fields_and_permanent_delete(rules):
    w = rules["ksm"]["tasks"]["$id"][".write"]
    assert "newData.exists()" in w
    assert "newData.child('updated_at').val() === now" in w
    assert "data.child('deleted').exists()" in w
    for field in ("title", "imp", "urg", "created_at", "updated_at"):
        assert f"'{field}'" in w


def test_importance_and_urgency_only_go_up_in_the_rules(rules):
    for field in ("imp", "urg"):
        v = rules["ksm"]["tasks"]["$id"][field][".validate"]
        assert "newData.val() >= data.val()" in v and "!data.exists()" in v


def test_task_shape_is_closed_and_has_the_done_state(rules):
    task = rules["ksm"]["tasks"]["$id"]
    assert task["$other"][".validate"] is False
    assert "done" in task and "done_at" in task and "deleted" in task
    assert "updated_at_ms" not in json.dumps(task)  # the Phase 4 shape is only for the 6B-3 migration (admin bypasses rules)
    # Phase 7 (T002): `ext` is the ONLY child added since schema 2; the shape stays closed for everything else
    assert set(k for k in task if not k.startswith((".", "$"))) == {
        "title", "imp", "urg", "created_at", "expected_at", "done", "done_at", "deleted", "updated_at", "history", "ext"}
    assert list(task)[-1] == "$other"                  # `$other` stays the last key, after `ext`


MODULE_RULE = "$module.matches(/^[a-z][a-z0-9_]{0,29}$/) && newData.child('v').isNumber() && newData.child('v').val() % 1 === 0 && newData.child('v').val() >= 1"


def test_task_ext_slot_is_an_open_container_whose_modules_need_a_name_and_a_whole_version(rules):
    ext = rules["ksm"]["tasks"]["$id"]["ext"]
    assert ext[".validate"] == "newData.hasChildren()"
    assert ext["$module"][".validate"] == MODULE_RULE
    assert set(ext) == {".validate", "$module"}           # no rule inside a module (R1 to R6 are client rules)
    assert set(ext["$module"]) == {".validate"}


def test_user_level_ext_slot_is_owner_only_and_uses_the_same_module_rule(rules):
    ext = rules["ksm"]["ext"]
    assert ext[".write"] == f"auth != null && auth.uid === '{OWNER_UID}'"
    assert ext[".validate"] == "newData.hasChildren()"
    assert ext["$module"][".validate"] == MODULE_RULE
    assert set(ext) == {".write", ".validate", "$module"}
    assert ".write" not in rules["ksm"]                    # still no blanket write on `ksm`


def test_ext_adds_nothing_else_to_the_task_write_rule_or_the_other_nodes(rules):
    """Superset proof, part 1: the task .write rule and every pre-Phase-7 node are exactly what was live (D018)."""
    w = rules["ksm"]["tasks"]["$id"][".write"]
    assert w == ("auth != null && auth.uid === '" + OWNER_UID + "' && newData.exists() && "
                 "newData.hasChildren(['title', 'imp', 'urg', 'created_at', 'updated_at']) && "
                 "newData.child('updated_at').val() === now && "
                 "(!data.child('deleted').exists() || newData.child('deleted').val() === true)")
    assert set(rules["ksm"]) == {".read", "tasks", "ext", "audits", "scans", "chats", "meta", "config", "config_versions"}
    assert set(rules) == {".read", ".write", "ksm", "incoming_tasks", "ai_responses"}


def test_the_new_rules_are_a_superset_of_the_old_rules(rules):
    """Superset proof, part 2: removing the two `ext` nodes gives back a file with no other difference from the new one,
    and every scenario that existed before Phase 7 (ids A01 to L10) is in scenarios.js unchanged. The behavioural half runs
    in the simulator test below."""
    import copy
    old = copy.deepcopy(rules)
    del old["ksm"]["ext"]
    del old["ksm"]["tasks"]["$id"]["ext"]
    # the rest is untouched: same keys, `$other` still last in the task node
    assert list(old["ksm"]["tasks"]["$id"])[-1] == "$other"
    assert set(old["ksm"]) == {".read", "tasks", "audits", "scans", "chats", "meta", "config", "config_versions"}


@pytest.mark.skipif(shutil.which("node") is None, reason="Node.js is not installed")
def test_old_scenarios_are_unchanged_and_the_ext_scenarios_exist():
    r = subprocess.run(["node", "-e", (
        "const {scenarios:s}=require('./scenarios.js');"
        "const ids=s.map(x=>x.id);"
        "console.log(JSON.stringify({n:ids.length,uniq:new Set(ids).size,"
        "old:ids.filter(i=>/^[A-L]/.test(i)).length,"
        "m:ids.filter(i=>i[0]==='M').length,n2:ids.filter(i=>i[0]==='N').length}))")],
        cwd=SIM_DIR, capture_output=True, text=True, timeout=60)
    assert r.returncode == 0, r.stderr
    d = json.loads(r.stdout)
    assert d["n"] == d["uniq"]                              # ids are unique
    assert d["old"] == 100                                  # the 100 earlier scenarios are all still there
    assert d["m"] >= 20 and d["n2"] >= 8


def _scenario(sid):
    r = subprocess.run(["node", "-e", (
        "const {scenarios:s}=require('./scenarios.js');"
        f"const x=s.find(v=>v.id==='{sid}');console.log(JSON.stringify({{expect:x.expect,title:x.title}}))")],
        cwd=SIM_DIR, capture_output=True, text=True, timeout=60)
    assert r.returncode == 0, r.stderr
    return json.loads(r.stdout)


@pytest.mark.skipif(shutil.which("node") is None, reason="Node.js is not installed")
@pytest.mark.parametrize("sid,expect", [
    ("M01", "allow"),   # ext/plan with v accepted
    ("M03", "allow"),   # ext/legacy with v accepted
    ("M04", "deny"),    # module without v
    ("M05", "deny"),    # Bad-Name
    ("M13", "deny"),    # unknown top-level field still rejected
    ("M23", "allow"),   # ext write on a deleted task keeps the marker: allowed, like history (F07)
    ("M24", "deny"),    # stale whole-task overwrite of a deleted task
    ("N01", "allow"),   # ksm/ext/<module> with v for the owner
    ("N02", "deny"),    # user-level module without v
    ("N03", "deny"),    # user-level Bad-Name
    ("N05", "deny"),    # non-owner
])
def test_named_ext_scenarios_expect_what_the_card_says(sid, expect):
    assert _scenario(sid)["expect"] == expect


def test_times_are_utc_iso_text_with_a_z(rules):
    ksm = rules["ksm"]
    for rule in (ksm["tasks"]["$id"]["created_at"], ksm["tasks"]["$id"]["expected_at"], ksm["audits"]["$id"]["time"],
                 ksm["scans"]["$id"]["time"], ksm["chats"]["$session"]["$msg"]["time"]):
        assert "T[0-9]{2}:[0-9]{2}:[0-9]{2}Z" in rule[".validate"]


def test_chat_audit_and_scan_records_carry_a_device_and_scans_have_no_image(rules):
    ksm = rules["ksm"]
    for rec in (ksm["audits"]["$id"], ksm["scans"]["$id"], ksm["chats"]["$session"]["$msg"]):
        assert "'device'" in rec[".validate"] and "device" in rec
        assert rec["$other"][".validate"] is False        # no extra field, so no image can be stored
    assert "image" not in json.dumps(ksm["scans"]).lower()


def test_history_is_a_map_with_fixed_key_shapes(rules):
    h = rules["ksm"]["tasks"]["$id"]["history"]["$entryKey"]
    for key in ("auto-24h", "auto-1w", "L[0-9]{3,4}", "h[0-9]{13}-[a-z0-9]{4}"):
        assert key in h[".validate"]
    assert h["$other"][".validate"] is False


def test_meta_schema_can_only_rise(rules):
    v = rules["ksm"]["meta"]["schema"][".validate"]
    assert "newData.val() >= data.val()" in v


@pytest.mark.skipif(shutil.which("node") is None, reason="Node.js is not installed")
def test_every_scenario_passes_in_the_local_rules_simulator():
    r = subprocess.run(["node", "run_sim.js"], cwd=SIM_DIR, capture_output=True, text=True, timeout=120)
    assert r.returncode == 0, r.stdout + r.stderr
    assert "0 failed" in r.stdout


@pytest.mark.skipif(shutil.which("node") is None, reason="Node.js is not installed")
def test_the_scenarios_fail_on_the_old_phase5_rules():
    """Proof the scenarios have teeth: the Phase 5 rules (placeholder replaced) must break many of them."""
    old = {
        "rules": {
            ".read": False, ".write": False,
            "ksm": {
                ".read": f"auth != null && auth.uid === '{OWNER_UID}'",
                ".write": f"auth != null && auth.uid === '{OWNER_UID}'",
                "tasks": {"$id": {".validate": "newData.hasChildren(['title', 'imp', 'urg', 'updated_at_ms'])"}},
            },
        }
    }
    tmp = SIM_DIR / "_old_rules_for_test.json"
    tmp.write_text(json.dumps(old), encoding="utf-8")
    try:
        r = subprocess.run(["node", "run_sim.js", str(tmp)], cwd=SIM_DIR, capture_output=True, text=True, timeout=120)
    finally:
        tmp.unlink()
    assert r.returncode == 1
    failed = int(re.search(r"\((\d+) failed", r.stdout).group(1))
    assert failed >= 30


@pytest.mark.skipif(shutil.which("node") is None, reason="Node.js is not installed")
def test_ext_scenarios_have_teeth_against_the_rules_without_ext(rules):
    """The new file minus its two `ext` nodes (= the live v2 rules) must pass every old scenario (A to L) and fail the
    ext scenarios that expect `allow`. Together with the test above this is the superset proof of CC9."""
    import copy
    old = {"rules": copy.deepcopy(rules)}
    del old["rules"]["ksm"]["ext"]
    del old["rules"]["ksm"]["tasks"]["$id"]["ext"]
    tmp = SIM_DIR / "_rules_without_ext_for_test.json"
    tmp.write_text(json.dumps(old), encoding="utf-8")
    try:
        r = subprocess.run(["node", "run_sim.js", str(tmp)], cwd=SIM_DIR, capture_output=True, text=True, timeout=120)
    finally:
        tmp.unlink()
    failed_ids = re.findall(r"^FAIL (\w+) ", r.stdout, flags=re.M)
    assert r.returncode == 1
    assert failed_ids and all(i[0] in "MN" for i in failed_ids), failed_ids   # no old scenario breaks
    assert {"M01", "M02", "M03", "M18", "M20", "N01"} <= set(failed_ids)
