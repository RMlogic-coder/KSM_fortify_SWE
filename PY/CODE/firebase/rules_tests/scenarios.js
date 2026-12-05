'use strict';
// ONE list of test cases, used by two runners:
//   run_sim.js             local simulator (needs only Node)
//   run_emulator.test.js   real Firebase emulator (needs Node and Java; the final proof)
// who: 'owner' | 'other' (signed in, not the owner) | 'none' (not signed in)
// op:  { updates: {path: value|null} }  one atomic multi-path write      or   { read: 'path' }
// expect: 'allow' | 'deny'

const OWNER_UID = 'xrjnpc7fcCNxCKzqwdwXze94ds02';
const OTHER_UID = 'some-other-signed-in-user';
const TS = { '.sv': 'timestamp' };          // Firebase server clock
const DEV = 'd-4f9a1c2b';
const DEV2 = 'd-0badf00d';
const SESSION = `20261101T083000Z-${DEV}`;
const STAMP = `20261101T083000Z-${DEV}`;
const TID = '-OaBcTask001';
const T = `ksm/tasks/${TID}`;
const clone = (v) => JSON.parse(JSON.stringify(v));

const taskNow = () => ({
  title: 'Submit lab report', imp: 2, urg: 2,
  created_at: '2026-10-28T05:50:00Z', expected_at: '2026-11-02T18:29:59Z',
  updated_at: 1793000000000,
  history: { 'h1793000000000-abcd': { at_ms: 1793000000000, line: 'Created.' } },
});
const seedTask = (patch) => ({ ksm: { tasks: { [TID]: Object.assign(taskNow(), patch || {}) }, meta: { schema: 1 } } });
const newTask = (patch) => Object.assign({
  title: 'Buy exam forms', imp: 2, urg: 3,
  created_at: '2026-11-01T08:30:00Z', expected_at: '2026-11-03T18:29:59Z', updated_at: TS,
  history: { 'h1793600000000-k3f9': { at_ms: 1793600000000, line: 'Created.' } },
}, patch || {});
const without = (o, k) => { const c = clone(o); delete c[k]; return c; };
const chatMsg = (patch) => Object.assign({ role: 'user', text: 'hello', time: '2026-11-01T08:30:00Z', device: DEV }, patch || {});
const audit = (patch) => Object.assign({ question: 'q', answer: 'a', time: '2026-11-01T08:30:00Z', device: DEV }, patch || {});
const scan = (patch) => Object.assign({ question: 'q', answer: 'a', monitor: 1, model: 'gemini-x', time: '2026-11-01T08:30:00Z', device: DEV }, patch || {});
const upd = (u) => ({ updates: u });
const NEW = 'ksm/tasks/-OnewPush0001';

const S = [];
const add = (id, title, who, seed, op, expect) => S.push({ id, title, who, seed: seed || null, op, expect });

// A. who may do anything at all (acceptance scenario S7)
add('A01', 'owner reads ksm/tasks', 'owner', seedTask(), { read: 'ksm/tasks' }, 'allow');
add('A02', 'signed-in non-owner cannot read ksm/tasks', 'other', seedTask(), { read: 'ksm/tasks' }, 'deny');
add('A03', 'unsigned client cannot read ksm/tasks', 'none', seedTask(), { read: 'ksm/tasks' }, 'deny');
add('A04', 'owner cannot read the whole database root', 'owner', seedTask(), { read: '' }, 'deny');
add('A05', 'owner cannot read outside ksm', 'owner', { secret: { x: 1 } }, { read: 'secret' }, 'deny');
add('A06', 'signed-in non-owner cannot add a valid task', 'other', null, upd({ [NEW]: newTask() }), 'deny');
add('A07', 'unsigned client cannot add a valid task', 'none', null, upd({ [NEW]: newTask() }), 'deny');
add('A08', 'owner cannot write outside ksm', 'owner', null, upd({ 'other_area/x': 1 }), 'deny');
add('A09', 'owner cannot write an unknown path under ksm', 'owner', null, upd({ 'ksm/unknown/x': 1 }), 'deny');
add('A10', 'signed-in non-owner cannot write a chat message', 'other', null, upd({ [`ksm/chats/${SESSION}/m000000`]: chatMsg() }), 'deny');

// B. adding tasks (shape)
add('B01', 'owner adds a valid v2 task', 'owner', null, upd({ [NEW]: newTask() }), 'allow');
add('B02', 'task without title is rejected', 'owner', null, upd({ [NEW]: without(newTask(), 'title') }), 'deny');
add('B03', 'empty title is rejected', 'owner', null, upd({ [NEW]: newTask({ title: '' }) }), 'deny');
add('B04', 'title of 501 characters is rejected', 'owner', null, upd({ [NEW]: newTask({ title: 'x'.repeat(501) }) }), 'deny');
add('B05', 'importance 4 is rejected', 'owner', null, upd({ [NEW]: newTask({ imp: 4 }) }), 'deny');
add('B06', 'urgency 0 is rejected', 'owner', null, upd({ [NEW]: newTask({ urg: 0 }) }), 'deny');
add('B07', 'importance 2.5 is rejected', 'owner', null, upd({ [NEW]: newTask({ imp: 2.5 }) }), 'deny');
add('B08', 'importance as text is rejected', 'owner', null, upd({ [NEW]: newTask({ imp: '2' }) }), 'deny');
add('B09', 'unknown field is rejected', 'owner', null, upd({ [NEW]: newTask({ foo: 'bar' }) }), 'deny');
add('B10', 'updated_at that is not the server clock is rejected', 'owner', null, upd({ [NEW]: newTask({ updated_at: 1 }) }), 'deny');
add('B11', 'created_at in local text (not UTC ISO) is rejected', 'owner', null, upd({ [NEW]: newTask({ created_at: '2026-11-01 14:00:00' }) }), 'deny');
add('B12', 'expected_at in local text is rejected', 'owner', null, upd({ [NEW]: newTask({ expected_at: '2026-11-03 23:59:59' }) }), 'deny');
add('B13', 'Phase 4 shape (updated_at_ms instead of updated_at) is rejected', 'owner', null,
  upd({ [NEW]: { title: 'old', imp: 1, urg: 1, created_at: '2026-11-01T08:30:00Z', updated_at_ms: 1793600000000 } }), 'deny');
add('B14', 'task id with a space and an exclamation mark is rejected', 'owner', null, upd({ 'ksm/tasks/bad id!': newTask() }), 'deny');
add('B15', 'migrated style: text id "101" with a legacy history key L000', 'owner', null,
  upd({ 'ksm/tasks/101': newTask({ history: { L000: { at_ms: 1773682332000, line: 'Created.' } } }) }), 'allow');
add('B16', 'task without expected_at is allowed', 'owner', null, upd({ [NEW]: without(newTask(), 'expected_at') }), 'allow');
add('B17', 'history entry without at_ms is rejected', 'owner', null,
  upd({ [NEW]: newTask({ history: { 'h1793600000000-k3f9': { line: 'Created.' } } }) }), 'deny');
add('B18', 'done:true without done_at is rejected on a new task', 'owner', null, upd({ [NEW]: newTask({ done: true }) }), 'deny');

// C. imp and urg only go up (acceptance scenario S4)
add('C01', 'raise urgency 2 to 3 with a server updated_at', 'owner', seedTask(), upd({ [`${T}/urg`]: 3, [`${T}/updated_at`]: TS }), 'allow');
add('C02', 'lower urgency 2 to 1 is rejected', 'owner', seedTask(), upd({ [`${T}/urg`]: 1, [`${T}/updated_at`]: TS }), 'deny');
add('C03', 'same urgency again (a second device agreeing) is allowed', 'owner', seedTask(), upd({ [`${T}/urg`]: 2, [`${T}/updated_at`]: TS }), 'allow');
add('C04', 'lower importance 2 to 1 is rejected', 'owner', seedTask(), upd({ [`${T}/imp`]: 1, [`${T}/updated_at`]: TS }), 'deny');
add('C05', 'raise importance 2 to 3 is allowed', 'owner', seedTask(), upd({ [`${T}/imp`]: 3, [`${T}/updated_at`]: TS }), 'allow');
add('C06', 'overwriting the whole task with a lower urgency is rejected', 'owner', seedTask(),
  upd({ [T]: newTask({ title: 'Submit lab report', imp: 2, urg: 1 }) }), 'deny');
add('C07', 'raising urgency without touching updated_at is rejected', 'owner', seedTask(), upd({ [`${T}/urg`]: 3 }), 'deny');
add('C08', 'raising urgency with a device-clock updated_at is rejected', 'owner', seedTask(), upd({ [`${T}/urg`]: 3, [`${T}/updated_at`]: 1 }), 'deny');
add('C09', 'urgency 4 is rejected', 'owner', seedTask(), upd({ [`${T}/urg`]: 4, [`${T}/updated_at`]: TS }), 'deny');

// D. changing single fields
add('D01', 'change the title only (field-level write)', 'owner', seedTask(), upd({ [`${T}/title`]: 'Submit final lab report', [`${T}/updated_at`]: TS }), 'allow');
add('D02', 'change the title without updated_at is rejected', 'owner', seedTask(), upd({ [`${T}/title`]: 'Sneaky' }), 'deny');
add('D03', 'set a valid expected_at', 'owner', seedTask(), upd({ [`${T}/expected_at`]: '2026-12-01T10:00:00Z', [`${T}/updated_at`]: TS }), 'allow');
add('D04', 'expected_at in local text is rejected', 'owner', seedTask(), upd({ [`${T}/expected_at`]: '2026-12-01 15:30:00', [`${T}/updated_at`]: TS }), 'deny');
add('D05', 'removing a required field (title) is rejected', 'owner', seedTask(), upd({ [`${T}/title`]: null, [`${T}/updated_at`]: TS }), 'deny');
add('D06', 'removing urgency is rejected', 'owner', seedTask(), upd({ [`${T}/urg`]: null, [`${T}/updated_at`]: TS }), 'deny');

// E. done state (kept, shown greyed, can be reopened)
add('E01', 'mark done with done_at', 'owner', seedTask(), upd({ [`${T}/done`]: true, [`${T}/done_at`]: 1793600000000, [`${T}/updated_at`]: TS }), 'allow');
add('E02', 'done:true without done_at is rejected', 'owner', seedTask(), upd({ [`${T}/done`]: true, [`${T}/updated_at`]: TS }), 'deny');
add('E03', 'reopen a done task (done:false)', 'owner', seedTask({ done: true, done_at: 1793500000000 }), upd({ [`${T}/done`]: false, [`${T}/updated_at`]: TS }), 'allow');
add('E04', 'done_at of 0 is rejected', 'owner', seedTask(), upd({ [`${T}/done`]: true, [`${T}/done_at`]: 0, [`${T}/updated_at`]: TS }), 'deny');
add('E05', 'done as text is rejected', 'owner', seedTask(), upd({ [`${T}/done`]: 'yes', [`${T}/updated_at`]: TS }), 'deny');

// F. delete is a permanent marker (acceptance scenario S5)
add('F01', 'delete = deleted:true plus updated_at', 'owner', seedTask(), upd({ [`${T}/deleted`]: true, [`${T}/updated_at`]: TS }), 'allow');
add('F02', 'delete marker without updated_at is rejected', 'owner', seedTask(), upd({ [`${T}/deleted`]: true }), 'deny');
add('F03', 'removing the task node itself is rejected', 'owner', seedTask(), upd({ [T]: null }), 'deny');
add('F04', 'un-deleting (deleted:false) is rejected', 'owner', seedTask({ deleted: true }), upd({ [`${T}/deleted`]: false, [`${T}/updated_at`]: TS }), 'deny');
add('F05', 'removing the deleted marker is rejected', 'owner', seedTask({ deleted: true }), upd({ [`${T}/deleted`]: null, [`${T}/updated_at`]: TS }), 'deny');
add('F06', 'a stale device overwriting a deleted task without the marker is rejected', 'owner', seedTask({ deleted: true }),
  upd({ [T]: newTask({ title: 'Submit lab report' }) }), 'deny');
add('F07', 'history can still be appended to a deleted task (marker kept)', 'owner', seedTask({ deleted: true }),
  upd({ [`${T}/history/h1793600000000-zz01`]: { at_ms: 1793600000000, line: 'note' }, [`${T}/updated_at`]: TS }), 'allow');
add('F08', 'deleted as text is rejected', 'owner', seedTask(), upd({ [`${T}/deleted`]: 'yes', [`${T}/updated_at`]: TS }), 'deny');

// G. history map
const H = (k, v) => upd({ [`${T}/history/${k}`]: v, [`${T}/updated_at`]: TS });
add('G01', 'append a history entry with a normal key', 'owner', seedTask(), H('h1793600000000-k3f9', { at_ms: 1793600000000, line: 'Moved.' }), 'allow');
add('G02', 'automatic escalation entry auto-24h', 'owner', seedTask(), H('auto-24h', { at_ms: 1793600000000, line: '[AUTO] Urgency 3.' }), 'allow');
add('G03', 'two devices writing auto-24h again leave one entry', 'owner',
  Object.assign(seedTask(), { ksm: { tasks: { [TID]: Object.assign(taskNow(), { history: { 'auto-24h': { at_ms: 1793600000000, line: '[AUTO] Urgency 3.' } } }) } } }),
  H('auto-24h', { at_ms: 1793600000000, line: '[AUTO] Urgency 3.' }), 'allow');
add('G04', 'history key "foo" is rejected', 'owner', seedTask(), H('foo', { at_ms: 1793600000000, line: 'x' }), 'deny');
add('G05', 'history entry without line is rejected', 'owner', seedTask(), H('h1793600000000-k3f9', { at_ms: 1793600000000 }), 'deny');
add('G06', 'history entry without touching updated_at is rejected', 'owner', seedTask(), upd({ [`${T}/history/h1793600000000-k3f9`]: { at_ms: 1793600000000, line: 'x' } }), 'deny');
add('G07', 'empty history line is rejected', 'owner', seedTask(), H('h1793600000000-k3f9', { at_ms: 1793600000000, line: '' }), 'deny');
add('G08', 'migrated legacy key L001', 'owner', seedTask(), H('L001', { at_ms: 1773682332000, line: 'Old line.' }), 'allow');
add('G09', 'history entry with an extra field is rejected', 'owner', seedTask(), H('h1793600000000-k3f9', { at_ms: 1793600000000, line: 'x', extra: 1 }), 'deny');

// H. chat messages (per device sessions)
const CH = (m, s) => upd({ [`ksm/chats/${s || SESSION}/${m.id || 'm000000'}`]: m.body });
add('H01', 'valid chat message', 'owner', null, CH({ body: chatMsg() }), 'allow');
add('H02', 'chat message without device is rejected', 'owner', null, CH({ body: without(chatMsg(), 'device') }), 'deny');
add('H03', 'device not matching the session id is rejected', 'owner', null, CH({ body: chatMsg({ device: DEV2 }) }), 'deny');
add('H04', 'role "system" is rejected', 'owner', null, CH({ body: chatMsg({ role: 'system' }) }), 'deny');
add('H05', 'chat time in local text is rejected', 'owner', null, CH({ body: chatMsg({ time: '2026-11-01 14:00:00' }) }), 'deny');
add('H06', 'marker message (context cleared)', 'owner', null, CH({ body: chatMsg({ role: 'marker', text: 'context cleared' }) }), 'allow');
add('H07', 'message id "x1" is rejected', 'owner', null, CH({ id: 'x1', body: chatMsg() }), 'deny');
add('H08', 'message text of 20001 characters is rejected', 'owner', null, CH({ body: chatMsg({ text: 'x'.repeat(20001) }) }), 'deny');
add('H09', 'old style session id is rejected', 'owner', null, CH({ body: chatMsg() }, '2026-11-01 14:00:00'), 'deny');
add('H10', 'second device writes to its own session', 'owner', null, CH({ body: chatMsg({ device: DEV2 }) }, `20261101T083100Z-${DEV2}`), 'allow');

// I. audits
const AU = (id, body) => upd({ [`ksm/audits/${id}`]: body });
add('I01', 'valid audit', 'owner', null, AU(STAMP, audit()), 'allow');
add('I02', 'audit without device is rejected', 'owner', null, AU(STAMP, without(audit(), 'device')), 'deny');
add('I03', 'audit answer of 40001 characters is rejected', 'owner', null, AU(STAMP, audit({ answer: 'x'.repeat(40001) })), 'deny');
add('I04', 'audit key not ending with its device is rejected', 'owner', null, AU(STAMP, audit({ device: DEV2 })), 'deny');
add('I05', 'audit time in local text is rejected', 'owner', null, AU(STAMP, audit({ time: '2026-11-01 14:00:00' })), 'deny');
add('I06', 'signed-in non-owner cannot write an audit', 'other', null, AU(STAMP, audit()), 'deny');

// J. scans (text only)
const SC = (id, body) => upd({ [`ksm/scans/${id}`]: body });
add('J01', 'valid scan record', 'owner', null, SC(STAMP, scan()), 'allow');
add('J02', 'scan record carrying an image field is rejected', 'owner', null, SC(STAMP, scan({ image: 'data:image/jpeg;base64,AAAA' })), 'deny');
add('J03', 'scan without device is rejected', 'owner', null, SC(STAMP, without(scan(), 'device')), 'deny');

// K. meta
add('K01', 'schema 1 to 2 after migration', 'owner', seedTask(), upd({ 'ksm/meta/schema': 2 }), 'allow');
add('K02', 'schema 2 back to 1 is rejected', 'owner', { ksm: { meta: { schema: 2 } } }, upd({ 'ksm/meta/schema': 1 }), 'deny');
add('K03', 'schema 3 is rejected', 'owner', seedTask(), upd({ 'ksm/meta/schema': 3 }), 'deny');
add('K04', 'migration stamp (migrated_at UTC, migrated_by)', 'owner', seedTask(),
  upd({ 'ksm/meta/migrated_at': '2026-11-01T09:00:00Z', 'ksm/meta/migrated_by': DEV }), 'allow');
add('K05', 'unknown meta field is rejected', 'owner', seedTask(), upd({ 'ksm/meta/whatever': 1 }), 'deny');
add('K06', 'signed-in non-owner cannot set schema', 'other', seedTask(), upd({ 'ksm/meta/schema': 2 }), 'deny');

// L. Phase 5 shared configuration and the old phone bridge (kept working)
add('L01', 'common setting USER_NAME', 'owner', null, upd({ 'ksm/config/settings/USER_NAME': { value: 'User', updated_at: TS, updated_by: 'desktop' } }), 'allow');
add('L02', 'an API key setting can never be stored', 'owner', null, upd({ 'ksm/config/settings/GROQ_API_KEY': { value: 'x', updated_at: TS } }), 'deny');
add('L03', 'a locked prompt block (trigger_rule) is rejected', 'owner', null,
  upd({ 'ksm/config/prompts/chat-default': { name: 'Chat', role: 'chat', version: 1, blocks: { trigger_rule: { text: 'x', enabled: true } } } }), 'deny');
add('L04', 'a valid prompt with an editable block', 'owner', null,
  upd({ 'ksm/config/prompts/chat-default': { name: 'Chat', role: 'chat', version: 1, blocks: { identity: { text: 'x', enabled: true } } } }), 'allow');
add('L05', 'unknown key directly under ksm/config is rejected', 'owner', null, upd({ 'ksm/config/whatever': 1 }), 'deny');
add('L06', 'signed-in non-owner cannot write config', 'other', null, upd({ 'ksm/config/settings/USER_NAME': { value: 'x', updated_at: TS } }), 'deny');
add('L07', 'device id "pc1" (wrong format) is rejected', 'owner', null, upd({ 'ksm/config/devices/pc1': { name: 'PC', kind: 'desktop', last_seen: TS } }), 'deny');
add('L08', 'owner writes incoming_tasks (old phone bridge, retired in 6H)', 'owner', null, upd({ 'incoming_tasks/-Oabc': 'buy milk' }), 'allow');
add('L09', 'non-owner cannot write incoming_tasks', 'other', null, upd({ 'incoming_tasks/-Oabc': 'buy milk' }), 'deny');
add('L10', 'owner writes ai_responses', 'owner', null, upd({ 'ai_responses': { text: 'hi', timestamp: 1 } }), 'allow');

// M. Phase 7 (T002, CHG-001): extension slots tasks/<id>/ext/<module> (the only new task child; `$other` stays false)
const X = (path, value) => upd({ [`${T}/ext/${path}`]: value, [`${T}/updated_at`]: TS });
const extSeed = () => seedTask({ ext: { plan: { v: 1, estimate_min: 60 } } });
const SESS = { start_ms: 1793600000000, stop_ms: 1793603600000, src: 'timer', imp: 2, urg: 2, dev: DEV };
add('M01', 'ext/plan with v and fields is accepted', 'owner', seedTask(), X('plan', { v: 1, estimate_min: 90, note: 'read chapter 3' }), 'allow');
add('M02', 'ext/work with a nested session is accepted (nothing below a module is checked)', 'owner', seedTask(),
  X('work', { v: 1, sessions: { 's1793600000000-ab12': SESS } }), 'allow');
add('M03', 'ext/legacy with v is accepted', 'owner', seedTask(),
  X('legacy', { v: 1, from_id: '55', batch: 'b1', mode: 'copy', done_src: 'owner', cell_src: 'last_known', migrated_ms: 1793600000000 }), 'allow');
add('M04', 'ext module without v is rejected', 'owner', seedTask(), X('plan', { estimate_min: 90 }), 'deny');
add('M05', 'module name "Bad-Name" is rejected', 'owner', seedTask(), X('Bad-Name', { v: 1 }), 'deny');
add('M06', 'module name starting with a digit is rejected', 'owner', seedTask(), X('1plan', { v: 1 }), 'deny');
add('M07', 'module name of 31 characters is rejected', 'owner', seedTask(), X('a'.repeat(31), { v: 1 }), 'deny');
add('M08', 'module name of 30 characters is accepted', 'owner', seedTask(), X('a'.repeat(30), { v: 1 }), 'allow');
add('M09', 'module v of 0 is rejected', 'owner', seedTask(), X('plan', { v: 0 }), 'deny');
add('M10', 'module v of 1.5 is rejected', 'owner', seedTask(), X('plan', { v: 1.5 }), 'deny');
add('M11', 'module v as text is rejected', 'owner', seedTask(), X('plan', { v: '1' }), 'deny');
add('M12', 'a module that is a plain value (not a map) is rejected', 'owner', seedTask(), X('plan', 5), 'deny');
add('M13', 'an unknown top-level task field is still rejected', 'owner', seedTask(), upd({ [`${T}/foo`]: 'bar', [`${T}/updated_at`]: TS }), 'deny');
add('M14', 'ext written at task level as a plain value is rejected', 'owner', seedTask(), upd({ [`${T}/ext`]: 'x', [`${T}/updated_at`]: TS }), 'deny');
add('M15', 'ext write without updated_at is rejected', 'owner', seedTask(), upd({ [`${T}/ext/plan`]: { v: 1 } }), 'deny');
add('M16', 'signed-in non-owner cannot write ext', 'other', seedTask(), X('plan', { v: 1 }), 'deny');
add('M17', 'unsigned client cannot write ext', 'none', seedTask(), X('plan', { v: 1 }), 'deny');
add('M18', 'a new task may carry an ext module from the start', 'owner', null, upd({ [NEW]: newTask({ ext: { plan: { v: 1, estimate_min: 30 } } }) }), 'allow');
add('M19', 'a new task with a bad module name is rejected', 'owner', null, upd({ [NEW]: newTask({ ext: { 'Bad-Name': { v: 1 } } }) }), 'deny');
add('M20', 'a whole-task rewrite that keeps ext and raises urgency is accepted (R7, the move transaction)', 'owner', extSeed(),
  upd({ [T]: Object.assign(taskNow(), { urg: 3, updated_at: TS, ext: { plan: { v: 1, estimate_min: 60 } } }) }), 'allow');
add('M21', 'one module can be changed on its own and leaves others (field-level write)', 'owner', extSeed(),
  upd({ [`${T}/ext/plan/estimate_min`]: 120, [`${T}/updated_at`]: TS }), 'allow');
add('M23', 'ext write on a deleted task that keeps the marker is accepted (same as history, F07; needed to stop a running session)', 'owner',
  seedTask({ deleted: true }), X('work', { v: 1, sessions: { 's1793600000000-ab12': SESS } }), 'allow');
add('M24', 'a stale whole-task overwrite of a deleted task, even with ext, is rejected', 'owner',
  seedTask({ deleted: true }), upd({ [T]: newTask({ ext: { plan: { v: 1 } } }) }), 'deny');
add('M25', 'ext on a task id that does not exist is rejected (required fields missing)', 'owner', null,
  upd({ ['ksm/tasks/-Onone00000/ext/plan']: { v: 1 }, ['ksm/tasks/-Onone00000/updated_at']: TS }), 'deny');

// N. Phase 7 (T002, CHG-001): user-level slot ksm/ext/<module> (models that belong to the owner, not to one task)
const UX = (path, value) => upd({ [`ksm/ext/${path}`]: value });
add('N01', 'owner writes ksm/ext/<module> with v', 'owner', null, UX('mind', { v: 1, anything: { deep: 'ok' } }), 'allow');
add('N02', 'user-level module without v is rejected', 'owner', null, UX('mind', { anything: 1 }), 'deny');
add('N03', 'user-level module "Bad-Name" is rejected', 'owner', null, UX('Bad-Name', { v: 1 }), 'deny');
add('N04', 'user-level module v of 0 is rejected', 'owner', null, UX('mind', { v: 0 }), 'deny');
add('N05', 'signed-in non-owner cannot write ksm/ext', 'other', null, UX('mind', { v: 1 }), 'deny');
add('N06', 'unsigned client cannot write ksm/ext', 'none', null, UX('mind', { v: 1 }), 'deny');
add('N07', 'owner reads ksm/ext', 'owner', { ksm: { ext: { mind: { v: 1 } } } }, { read: 'ksm/ext' }, 'allow');
add('N08', 'signed-in non-owner cannot read ksm/ext', 'other', { ksm: { ext: { mind: { v: 1 } } } }, { read: 'ksm/ext' }, 'deny');
add('N09', 'ksm/ext as a plain value is rejected', 'owner', null, upd({ 'ksm/ext': 5 }), 'deny');
add('N10', 'an unknown path next to ext is still rejected', 'owner', null, upd({ 'ksm/ext2/mind': { v: 1 } }), 'deny');

module.exports = { scenarios: S, OWNER_UID, OTHER_UID, TS, clone };
