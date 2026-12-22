// v2.9.9 combined fixes test (2026-12-22): split feature
// controls inherit the old combined state and fan out from an
// older Admin build, Message Admin team files govern the Admin
// team too (Owner never excluded), polls are gated separately
// from files, WhatsApp-style presence windows, and the server
// read mark only moves forward. Mock D1 via node:sqlite.
// Run: node src/v299.test.mjs   (from backend/)
import { DatabaseSync } from "node:sqlite";
import assert from "node:assert";
import {
  getFeatureStates, setFeatureStates,
  getFeatureTesterAccess, setFeatureTesterAccess,
} from "./db.js";
import {
  assertAttachmentsAllowed, assertPollsAllowed,
} from "./attachments.js";
import { isOnline, onlineWhere, onlineCutoffs } from "./presence.js";
import {
  ensureChatTables, getSeenSeq, setSeenSeq,
  getAdminSeenSeq, setAdminSeenSeq,
} from "./chat.js";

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
CREATE TABLE users (id TEXT PRIMARY KEY, name TEXT, email TEXT,
  status TEXT, created_at TEXT, updated_at TEXT);
CREATE TABLE admins (id TEXT PRIMARY KEY, email TEXT, role TEXT,
  status TEXT DEFAULT 'active', linked_user_id TEXT,
  created_at TEXT, permissions TEXT);
CREATE TABLE settings (key TEXT PRIMARY KEY, value TEXT,
  updated_at TEXT);
INSERT INTO users (id, name, status) VALUES
  ('member1', 'Member One', 'approved'),
  ('owner1', 'Owner One', 'approved');
INSERT INTO admins (id, email, role, linked_user_id) VALUES
  ('admin1', 'team@gmail.com', 'admin', NULL),
  ('ownerA', 'owner@gmail.com', 'owner', 'owner1');
`);
const env = { DB: { prepare: (sql) => new Stmt(sqlite, sql) },
  ADMIN_EMAIL: "owner@gmail.com" };

// --- Split controls inherit the old combined state (Off here).
await setFeatureStates(env, { "chat-attachments": "off" });
let states = await getFeatureStates(env);
for (const key of ["chat-files-public", "chat-files-voiceroom",
  "chat-files-adminteam", "public-chat-polls"]) {
  assert.equal(states[key], "off", key + " inherits off");
}
assert.equal(states["chat-attachments"], "off");

// Turning one split control on leaves the others off, and the
// legacy key mirrors Public chat files for older builds.
await setFeatureStates(env, { "public-chat-polls": "on" });
states = await getFeatureStates(env);
assert.equal(states["public-chat-polls"], "on");
assert.equal(states["chat-files-public"], "off");
assert.equal(states["chat-attachments"], "off");
await setFeatureStates(env, { "chat-files-public": "on" });
states = await getFeatureStates(env);
assert.equal(states["chat-attachments"], "on",
  "legacy mirrors public files");

// An older Admin build setting only the legacy key sets all four.
await setFeatureStates(env, { "chat-attachments": "hidden" });
states = await getFeatureStates(env);
for (const key of ["chat-files-public", "chat-files-voiceroom",
  "chat-files-adminteam", "public-chat-polls"]) {
  assert.equal(states[key], "hidden", key + " fan-out hidden");
}
await setFeatureStates(env, { "chat-attachments": "off" });

// Tester toggles inherit and fan out the same way.
await setFeatureTesterAccess(env, { "chat-attachments": true });
let access = await getFeatureTesterAccess(env);
for (const key of ["chat-files-public", "chat-files-voiceroom",
  "chat-files-adminteam", "public-chat-polls"]) {
  assert.equal(access[key], true, key + " tester inherits");
}
await setFeatureTesterAccess(env, { "chat-files-voiceroom": false });
access = await getFeatureTesterAccess(env);
assert.equal(access["chat-files-voiceroom"], false);
assert.equal(access["chat-files-public"], true);
await setFeatureTesterAccess(env, { "chat-attachments": false });

// --- Gates: polls separate from files.
await setFeatureStates(env, { "public-chat-polls": "on" });
await assertPollsAllowed(env, "member1"); // polls on: passes
await assert.rejects(
  assertAttachmentsAllowed(env, "member1", false, "chat-files-public"),
  /coming soon/i, "files still off while polls on");
await setFeatureStates(env, { "public-chat-polls": "off" });
await assert.rejects(assertPollsAllowed(env, "member1"),
  /Polls in Public chat are coming soon/i);

// Message Admin team files govern the Admin team too; the
// Owner is never excluded. Public/Voice Room Admin actor passes.
await assert.rejects(
  assertAttachmentsAllowed(env, null, true,
    "chat-files-adminteam", "admin"),
  /coming soon/i, "team admin blocked in Message Admin team");
await assertAttachmentsAllowed(env, "owner1", true,
  "chat-files-adminteam", "owner");
await assertAttachmentsAllowed(env, null, true,
  "chat-files-public", "admin");
await assertAttachmentsAllowed(env, null, true,
  "chat-files-voiceroom", "admin");
await setFeatureStates(env, { "chat-files-adminteam": "on" });
await assertAttachmentsAllowed(env, null, true,
  "chat-files-adminteam", "admin");
await assertAttachmentsAllowed(env, "member1", false,
  "chat-files-adminteam");

// --- Presence windows.
const now = Date.now();
const ago = (sec) => new Date(now - sec * 1000).toISOString();
assert.equal(isOnline(ago(30), now, "offline"), false,
  "explicit offline is offline at once");
assert.equal(isOnline(ago(600), now, "online"), true,
  "foreground heartbeat window keeps online");
assert.equal(isOnline(ago(900), now, "online"), false,
  "sudden silence falls back after the window");
assert.equal(isOnline(ago(300), now, null), true,
  "old build activity window");
assert.equal(isOnline(ago(600), now, null), false,
  "old build goes offline after six minutes");
assert.match(onlineWhere("u"), /presence_state/);
assert.equal(onlineCutoffs(now).length, 2);

// --- Server read mark only moves forward.
await ensureChatTables(env);
assert.equal(await getSeenSeq(env, "member1", "public"), 0);
assert.equal(await setSeenSeq(env, "member1", "public", 42), 42);
assert.equal(await setSeenSeq(env, "member1", "public", 7), 42,
  "never backwards");
assert.equal(await getSeenSeq(env, "member1", "adminthread"), 0,
  "rooms are separate");
assert.equal(await setAdminSeenSeq(env, "admin1", "member1", 9), 9);
assert.equal(await setAdminSeenSeq(env, "admin1", "member1", 3), 9);
assert.equal(await getAdminSeenSeq(env, "admin1", "member1"), 9);

console.log("v299.test.mjs: all checks passed");
