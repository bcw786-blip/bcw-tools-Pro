// Poll sounds/notifications test (owner 2026-12-21, held):
// create/vote/ended kinds, View polls On/Off preference,
// feature-Off audience gating, vote announcement wording data,
// 48-hour sweep marks once. Mock D1 via node:sqlite.
// Run: node src/polls.test.mjs   (from backend/)
import { DatabaseSync } from "node:sqlite";
import assert from "node:assert";
import {
  ensurePollTables, createPollRows, voteOnPoll,
  pollNotifyAudience, sweepExpiredPolls, pollIsEnded,
  listPolls, deletePollRows,
} from "./polls.js";
import {
  ensurePushTables, pollTokenRows, pushDataPayload,
  getPushPreferences, setPushPreferences,
} from "./push.js";
import { setSetting } from "./db.js";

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
  ('u1','Creator','approved','2026-01-01'),
  ('u2','Voter','approved','2026-01-01'),
  ('u3','Quiet','approved','2026-01-01'),
  ('u4','OwnerMember','approved','2026-01-01');
INSERT INTO admins VALUES
  ('a1','owner','active',1,'u4','2026-01-01');
`);
const env = { DB: { prepare: (sql) => new Stmt(sqlite, sql) } };

await ensurePushTables(env);
await ensurePollTables(env);
for (const u of ["u1", "u2", "u3", "u4"]) {
  sqlite.prepare(`INSERT INTO push_tokens
    (id, owner_type, owner_id, app, token, created_at, updated_at)
    VALUES (?, 'user', ?, 'public', ?, 'x', 'x')`)
    .run("t" + u, u, "token-" + u + "-1234567890");
}
// u3 turned poll notifications Off in View polls.
await setPushPreferences(env, "user", "u3", "public",
  { polls: false });
assert.equal((await getPushPreferences(env, "user", "u3", "public"))
  .polls, false);
assert.equal((await getPushPreferences(env, "user", "u2", "public"))
  .polls, true, "poll notifications default On");

// Feature Off (default): only Admin-tagged hear poll notices.
let audience = await pollNotifyAudience(env);
assert.deepEqual(audience, ["u4"]);
let rows = await pollTokenRows(env, "u1", audience);
assert.deepEqual(rows.map((r) => r.owner_id), ["u4"]);

// Feature On: everyone approved except actor and Off choice.
await setSetting(env, "feature_states",
  JSON.stringify({ "chat-attachments": "on" }));
audience = await pollNotifyAudience(env);
assert.equal(audience, null);
rows = await pollTokenRows(env, "u1", audience);
assert.deepEqual(rows.map((r) => r.owner_id).sort(), ["u2", "u4"]);

// Payload kinds per event (phone plays its own sound each).
for (const [type, kind] of [["created", "poll_created"],
    ["vote", "poll_vote"], ["ended", "poll_ended"]]) {
  const data = pushDataPayload({
    kind, target: "polls", pollId: "p1", pollEvent: type,
    title: "Polls", message: "x",
  });
  assert.equal(data.kind, kind);
  assert.equal(data.pollId, "p1");
  assert.equal(data.pollEvent, type);
  assert.equal(data.target, "polls");
}

// Vote announcement data: new vote announces, toggle-off not.
const poll = await createPollRows(env, "public", "u1", "Creator",
  { title: "Best time?", description: "",
    options: ["Morning", "Evening"], multiple: true });
const pollRow = sqlite.prepare(
  "SELECT * FROM polls WHERE id = ?").get(poll.id);
const opts = sqlite.prepare(
  "SELECT * FROM poll_options WHERE poll_id = ? ORDER BY position")
  .all(poll.id);
let fresh = await voteOnPoll(env, pollRow, "u2", opts[0].id);
assert.equal(fresh.voteAnnounce.optionText, "Morning");
fresh = await voteOnPoll(env, pollRow, "u2", opts[0].id);
assert.equal(fresh.voteAnnounce, null, "removed vote not announced");

// 48-hour sweep: marks once, second sweep finds nothing.
sqlite.prepare("UPDATE polls SET created_at = ? WHERE id = ?")
  .run(new Date(Date.now() - 49 * 3600_000).toISOString(), poll.id);
assert.equal(await sweepExpiredPolls(env, null), 1);
assert.equal(await sweepExpiredPolls(env, null), 0);
const marked = sqlite.prepare(
  "SELECT end_notified_at FROM polls WHERE id = ?").get(poll.id);
assert.ok(marked.end_notified_at);

// Official Owner poll (owner order 2026-12-22): pinned first,
// no 48-hour auto-end, sweep leaves it, unpin drops it to its
// end-time place, delete removes rows.
const official = await createPollRows(env, "public", "u4",
  "OwnerMember",
  { title: "Official?", description: "",
    options: ["Yes", "No"], multiple: false }, true);
const later = await createPollRows(env, "public", "u1",
  "Creator",
  { title: "Later poll", description: "",
    options: ["A", "B"], multiple: false });
sqlite.prepare("UPDATE polls SET created_at = ? WHERE id = ?")
  .run(new Date(Date.now() - 100 * 3600_000).toISOString(),
    official.id);
let officialRow = sqlite.prepare(
  "SELECT * FROM polls WHERE id = ?").get(official.id);
assert.equal(officialRow.official, 1);
assert.equal(officialRow.pinned, 1);
assert.equal(pollIsEnded(officialRow), false,
  "official poll never ends by itself");
assert.equal(await sweepExpiredPolls(env, null), 0,
  "sweep leaves official poll alone");
let listed = await listPolls(env, "public", "u2");
assert.equal(listed[0].id, official.id,
  "pinned official poll first");
assert.equal(listed[0].official, true);
// End it (closed yesterday), keep pinned: still first.
const endedAt = new Date(
  Date.now() - 24 * 3600_000).toISOString();
sqlite.prepare(
  "UPDATE polls SET closed_at = ? WHERE id = ?")
  .run(endedAt, official.id);
listed = await listPolls(env, "public", "u2");
assert.equal(listed[0].id, official.id,
  "ended official poll stays pinned on top");
// Unpin: drops below the newer ordinary poll (end-time place).
sqlite.prepare("UPDATE polls SET pinned = 0 WHERE id = ?")
  .run(official.id);
listed = await listPolls(env, "public", "u2");
assert.equal(listed[0].id, later.id);
assert.ok(listed.findIndex((x) => x.id === official.id) > 0,
  "unpinned official poll sits by end time");
officialRow = sqlite.prepare(
  "SELECT * FROM polls WHERE id = ?").get(official.id);
await deletePollRows(env, officialRow);
assert.equal(sqlite.prepare(
  "SELECT COUNT(*) AS n FROM polls WHERE id = ?")
  .get(official.id).n, 0);
assert.equal(sqlite.prepare(
  "SELECT COUNT(*) AS n FROM poll_options WHERE poll_id = ?")
  .get(official.id).n, 0);

console.log("polls.test.mjs ALL PASS");
