'use strict';
// REAL Firebase emulator run of every case in scenarios.js (the final proof for database.rules.json).
// Run:  npm install   then   npm test        (needs Node and Java; nothing goes to the internet or your real project)
// STATUS: written in 6A and NOT yet run by anyone. The first run is the owner's, on the PC.
const test = require('node:test');
const fs = require('node:fs');
const path = require('node:path');
const { initializeTestEnvironment, assertFails, assertSucceeds } = require('@firebase/rules-unit-testing');
const { scenarios, OWNER_UID, OTHER_UID } = require('./scenarios');

const rules = fs.readFileSync(path.join(__dirname, '..', 'database.rules.json'), 'utf8');
let env;

test.before(async () => {
  const cfg = { projectId: 'demo-ksm', database: { rules } };
  const hostPort = process.env.FIREBASE_DATABASE_EMULATOR_HOST; // set by "firebase emulators:exec"
  if (hostPort) {
    const [host, port] = hostPort.split(':');
    cfg.database.host = host; cfg.database.port = Number(port);
  }
  env = await initializeTestEnvironment(cfg);
});

test.after(async () => { if (env) await env.cleanup(); });

for (const sc of scenarios) {
  test(`${sc.id} ${sc.title}`, async () => {
    await env.clearDatabase();
    if (sc.seed) {
      await env.withSecurityRulesDisabled(async (ctx) => { await ctx.database().ref().set(sc.seed); });
    }
    const ctx = sc.who === 'owner' ? env.authenticatedContext(OWNER_UID)
      : sc.who === 'other' ? env.authenticatedContext(OTHER_UID)
        : env.unauthenticatedContext();
    const db = ctx.database();
    const attempt = sc.op.read !== undefined
      ? db.ref(sc.op.read || '/').once('value')
      : db.ref().update(sc.op.updates);
    if (sc.expect === 'allow') await assertSucceeds(attempt); else await assertFails(attempt);
  });
}
