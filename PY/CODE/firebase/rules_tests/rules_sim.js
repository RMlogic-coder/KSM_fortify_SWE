'use strict';
// A small local evaluator for Firebase Realtime Database security rules.
// It exists because the real emulator needs a download that is not always possible (sandbox, no Java).
// It is NOT the Firebase service. The real emulator run (run_emulator.test.js) stays the final proof.
// Modes: 'loose'  = .validate runs at the written place and below (the narrow reading of Firebase's behaviour)
//        'strict' = .validate also runs on every parent of the written place that exists after the write
// A scenario must give the same answer in both modes, so no test depends on which reading is right.

const fs = require('fs');

for (const [name, fn] of [
  ['matches', function (re) { return re.test(String(this)); }],
  ['contains', function (s) { return String(this).includes(s); }],
  ['beginsWith', function (s) { return String(this).startsWith(s); }],
]) {
  if (!String.prototype[name]) Object.defineProperty(String.prototype, name, { value: fn, enumerable: false });
}

const clone = (v) => (v === undefined ? null : JSON.parse(JSON.stringify(v)));
const split = (p) => String(p).split('/').filter((x) => x.length);

function getAt(root, parts) {
  let cur = root;
  for (const k of parts) {
    if (cur === null || typeof cur !== 'object' || !(k in cur)) return null;
    cur = cur[k];
  }
  return cur === undefined ? null : cur;
}

function setAt(root, parts, value) {
  if (parts.length === 0) return value === null ? null : clone(value);
  const out = root && typeof root === 'object' ? clone(root) : {};
  let cur = out;
  const stack = [];
  for (let i = 0; i < parts.length - 1; i++) {
    const k = parts[i];
    if (cur[k] === null || typeof cur[k] !== 'object') cur[k] = {};
    stack.push([cur, k]);
    cur = cur[k];
  }
  const last = parts[parts.length - 1];
  if (value === null) delete cur[last]; else cur[last] = clone(value);
  for (let i = stack.length - 1; i >= 0; i--) {
    const [o, k] = stack[i];
    if (o[k] && typeof o[k] === 'object' && Object.keys(o[k]).length === 0) delete o[k];
  }
  return Object.keys(out).length === 0 ? null : out;
}

function resolveServerValues(v, now) {
  if (v && typeof v === 'object') {
    if (v['.sv'] === 'timestamp') return now;
    const o = {};
    for (const k of Object.keys(v)) o[k] = resolveServerValues(v[k], now);
    return o;
  }
  return v;
}

class Snap {
  constructor(root, parts) { this.root = root; this.parts = parts; }
  val() { return getAt(this.root, this.parts); }
  exists() { return this.val() !== null; }
  child(p) { return new Snap(this.root, this.parts.concat(split(p))); }
  parent() {
    if (this.parts.length === 0) throw new Error('no parent of root');
    return new Snap(this.root, this.parts.slice(0, -1));
  }
  hasChild(p) { return this.child(p).exists(); }
  hasChildren(list) {
    const v = this.val();
    if (v === null || typeof v !== 'object') return false;
    if (!list) return Object.keys(v).length > 0;
    return list.every((k) => v[k] !== undefined && v[k] !== null);
  }
  isString() { return typeof this.val() === 'string'; }
  isNumber() { return typeof this.val() === 'number'; }
  isBoolean() { return typeof this.val() === 'boolean'; }
}

function evalExpr(expr, ctx, vars) {
  if (typeof expr === 'boolean') return expr;
  if (typeof expr !== 'string') return false;
  try {
    const names = Object.keys(vars);
    const fn = new Function('auth', 'now', 'root', 'data', 'newData', ...names, `return (${expr});`);
    const r = fn(ctx.auth, ctx.now, ctx.rootSnap, ctx.data, ctx.newData, ...names.map((n) => vars[n]));
    return r === true;
  } catch (e) {
    return false; // a rule that throws (wrong type, null) denies, like Firebase
  }
}

function ruleChild(node, key, vars) {
  if (!node || typeof node !== 'object') return null;
  if (Object.prototype.hasOwnProperty.call(node, key) && !key.startsWith('.') && !key.startsWith('$')) return node[key];
  for (const k of Object.keys(node)) {
    if (k.startsWith('$')) { vars[k] = key; return node[k]; }
  }
  return null;
}

class RulesSim {
  constructor(rulesJson, opts = {}) {
    this.rules = rulesJson.rules;
    this.mode = opts.mode || 'loose';
    this.now = opts.now || 1793600000000;
  }

  _ctx(oldRoot, newRoot, parts, auth) {
    return {
      auth, now: this.now,
      rootSnap: new Snap(oldRoot, []),
      data: new Snap(oldRoot, parts),
      newData: new Snap(newRoot, parts),
    };
  }

  canRead(db, path, auth) {
    const parts = split(path);
    let node = this.rules; const vars = {};
    for (let i = 0; i <= parts.length; i++) {
      if (node && '.read' in node && evalExpr(node['.read'], this._ctx(db, db, parts.slice(0, i), auth), vars)) return { allowed: true };
      if (i === parts.length) break;
      node = ruleChild(node, parts[i], vars);
      if (!node) break;
    }
    return { allowed: false, reason: 'no .read rule granted access' };
  }

  // updates: { 'a/b/c': value|null }  (multi-path write, applied atomically)
  tryWrite(db, updates, auth) {
    const entries = Object.entries(updates).map(([p, v]) => [split(p), resolveServerValues(v, this.now)]);
    let newRoot = clone(db);
    for (const [parts, v] of entries) newRoot = setAt(newRoot, parts, v === undefined ? null : v);

    for (const [parts] of entries) {
      // 1. .write must grant somewhere along the path
      let node = this.rules; const vars = {}; let granted = false;
      for (let i = 0; i <= parts.length; i++) {
        if (node && '.write' in node && evalExpr(node['.write'], this._ctx(db, newRoot, parts.slice(0, i), auth), vars)) { granted = true; break; }
        if (i === parts.length) break;
        node = ruleChild(node, parts[i], vars);
        if (!node) break;
      }
      if (!granted) return { allowed: false, reason: `.write denied at /${parts.join('/')}` };
    }

    for (const [parts] of entries) {
      // 2. .validate on the written place and everything below it
      const fail = this._validateTree(db, newRoot, parts, auth);
      if (fail) return { allowed: false, reason: fail };
      // 3. strict mode only: .validate on parents that exist after the write
      if (this.mode === 'strict') {
        let node = this.rules; const vars = {};
        for (let i = 0; i < parts.length; i++) {
          if ('.validate' in node && getAt(newRoot, parts.slice(0, i)) !== null &&
              !evalExpr(node['.validate'], this._ctx(db, newRoot, parts.slice(0, i), auth), vars)) {
            return { allowed: false, reason: `.validate denied at parent /${parts.slice(0, i).join('/')}` };
          }
          node = ruleChild(node, parts[i], vars);
          if (!node) break;
        }
      }
    }
    return { allowed: true };
  }

  _validateTree(db, newRoot, parts, auth) {
    // find the rule node for the written location
    let node = this.rules; const vars = {};
    for (const k of parts) { node = ruleChild(node, k, vars); if (!node) return null; }
    return this._validateNode(db, newRoot, parts, node, vars, auth);
  }

  _validateNode(db, newRoot, parts, node, vars, auth) {
    const val = getAt(newRoot, parts);
    if (val === null) return null; // .validate only runs on data that exists
    if ('.validate' in node && !evalExpr(node['.validate'], this._ctx(db, newRoot, parts, auth), vars)) {
      return `.validate denied at /${parts.join('/')}`;
    }
    if (val && typeof val === 'object') {
      for (const k of Object.keys(val)) {
        const v2 = Object.assign({}, vars);
        const child = ruleChild(node, k, v2);
        if (!child) continue;
        const f = this._validateNode(db, newRoot, parts.concat(k), child, v2, auth);
        if (f) return f;
      }
    }
    return null;
  }
}

function loadRules(file) { return JSON.parse(fs.readFileSync(file, 'utf8')); }

module.exports = { RulesSim, loadRules, Snap };
