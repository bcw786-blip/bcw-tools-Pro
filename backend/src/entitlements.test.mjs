// Entitlements test: deny by default, grant, expiry, revoke,
// admin-testing pass, and per-event poll preferences.
// Run: node src/entitlements.test.mjs   (from backend/)
import { DatabaseSync } from "node:sqlite";
import assert from "node:assert";
import {
  grantEntitlement, revokeEntitlement, entitlementState,
  assertEntitlement, entitledKeys,
} from "./entitlements.js";
import {
  ensurePushTables, getPushPreferences, setPushPreferences,
  pollTokenRows,
} from "./push.js";

class Stmt {
  constructor(db, sql) { this.db = db; this.sql = sql; this.params = []; }
  bind(...params) {
    this.params = params.map((v) => v === undefined ? null
      : typeof v === "boolean" ? Number(v) : v);
    return this;
  }
  async all() {
    return { results: this.db.prepare(this.sql).all(...this.params),
      success: true, meta: {} };
  }
  async first() {
    return this.db.prepare(this.sql).get(...this.params) || null;
  }
  async run() {
    const info = this.db.prepare(this.sql).run(...this.params);
    return { success: true, meta: { changes: Number(info.changes) } };
  }
}
const sqlite = new DatabaseSync(":memory:");
sqlite.exec(`
CREATE TABLE users (id TEXT PRIMARY KEY, name TEXT,
  status TEXT, email_verified_at TEXT);
CREATE TABLE admins (id TEXT PRIMARY KEY, role TEXT,
  status TEXT DEFAULT 'active', show_admin_tag INTEGER DEFAULT 0,
  linked_user_id TEXT, identity_confirmed_at TEXT);
CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT,
  updated_at TEXT);
INSERT INTO users VALUES
  ('u1','Member','approved','2026-01-01'),
  ('u2','OwnerMember','approved','2026-01-01');
INSERT INTO admins VALUES
  ('a1','owner','active',1,'u2','2026-01-01');
`);
const env = { DB: { prepare: (sql) => new Stmt(sqlite, sql) } };

// Deny by default: no record, no access, whatever the app says.
assert.equal((await entitlementState(env, "u1", "tool:pro"))
  .entitled, false);
await assert.rejects(
  assertEntitlement(env, "u1", "tool:pro", "Pro tool"),
  (e) => e.status === 403 && e.code === "entitlement_required");

// Owner/Admin-tagged pass for testing.
assert.equal((await entitlementState(env, "u2", "tool:pro"))
  .entitled, true);

// Grant opens it; expiry and revoke close it again.
await grantEntitlement(env, "u1", "tool:pro",
  { source: "payment-verified" });
assert.equal((await entitlementState(env, "u1", "tool:pro"))
  .entitled, true);
assert.deepEqual(await entitledKeys(env, "u1"), ["tool:pro"]);
await grantEntitlement(env, "u1", "tool:pro",
  { source: "ad-verified",
    expiresAt: "2020-01-01T00:00:00.000Z" });
assert.equal((await entitlementState(env, "u1", "tool:pro"))
  .entitled, false, "expired entitlement refuses");
await grantEntitlement(env, "u1", "tool:pro", {});
await revokeEntitlement(env, "u1", "tool:pro");
assert.equal((await entitlementState(env, "u1", "tool:pro"))
  .entitled, false, "revoked entitlement refuses");
assert.deepEqual(await entitledKeys(env, "u1"), []);

// Per-event poll preferences: each event its own choice.
await ensurePushTables(env);
sqlite.prepare(`INSERT INTO push_tokens
  (id, owner_type, owner_id, app, token, created_at, updated_at)
  VALUES ('t1','user','u1','public','token-u1-1234567890','x','x')`)
  .run();
let prefs = await getPushPreferences(env, "user", "u1", "public");
assert.deepEqual(
  [prefs.pollCreated, prefs.pollVote, prefs.pollEnded],
  [true, true, true], "poll events default on");
await setPushPreferences(env, "user", "u1", "public",
  { pollVote: false });
prefs = await getPushPreferences(env, "user", "u1", "public");
assert.deepEqual(
  [prefs.pollCreated, prefs.pollVote, prefs.pollEnded],
  [true, false, true], "only vote turned off");
assert.equal(prefs.polls, false,
  "legacy single choice reads off unless all three on");
assert.equal((await pollTokenRows(env, null, null, "created"))
  .length, 1, "created still reaches the member");
assert.equal((await pollTokenRows(env, null, null, "vote"))
  .length, 0, "vote no longer reaches the member");
assert.equal((await pollTokenRows(env, null, null, "ended"))
  .length, 1, "ended still reaches the member");
// Legacy single choice from an older app sets all three.
await setPushPreferences(env, "user", "u1", "public",
  { polls: false });
prefs = await getPushPreferences(env, "user", "u1", "public");
assert.deepEqual(
  [prefs.pollCreated, prefs.pollVote, prefs.pollEnded],
  [false, false, false], "legacy off turns all three off");

console.log("entitlements + poll preferences: ALL PASS");
