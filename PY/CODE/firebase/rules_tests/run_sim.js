'use strict';
// Runs scenarios.js against the local rules simulator, in both validate modes.
// Usage: node run_sim.js [rules file]      (default ../database.rules.json)
const path = require('path');
const { RulesSim, loadRules } = require('./rules_sim');
const { scenarios, OWNER_UID, OTHER_UID } = require('./scenarios');

const rulesFile = path.resolve(process.argv[2] || path.join(__dirname, '..', 'database.rules.json'));
const rules = loadRules(rulesFile);
const authOf = (who) => (who === 'owner' ? { uid: OWNER_UID } : who === 'other' ? { uid: OTHER_UID } : null);

let failed = 0; let diverged = 0;
const sims = { loose: new RulesSim(rules, { mode: 'loose' }), strict: new RulesSim(rules, { mode: 'strict' }) };
for (const sc of scenarios) {
  const out = {};
  for (const mode of ['loose', 'strict']) {
    const db = sc.seed ? JSON.parse(JSON.stringify(sc.seed)) : null;
    const r = sc.op.read !== undefined ? sims[mode].canRead(db, sc.op.read, authOf(sc.who)) : sims[mode].tryWrite(db, sc.op.updates, authOf(sc.who));
    out[mode] = r;
  }
  const want = sc.expect === 'allow';
  const ok = out.loose.allowed === want && out.strict.allowed === want;
  if (!ok) {
    failed++;
    if (out.loose.allowed !== out.strict.allowed) diverged++;
    console.log(`FAIL ${sc.id} ${sc.title}\n     wanted ${sc.expect}; loose=${out.loose.allowed ? 'allow' : 'deny'} (${out.loose.reason || ''}); strict=${out.strict.allowed ? 'allow' : 'deny'} (${out.strict.reason || ''})`);
  }
}
console.log(`${scenarios.length - failed} of ${scenarios.length} scenarios agree with the rules in both modes (${failed} failed, ${diverged} differ between modes). Rules: ${path.basename(rulesFile)}`);
process.exit(failed ? 1 : 0);
