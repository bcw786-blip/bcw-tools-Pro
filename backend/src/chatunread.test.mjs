// Admin unread clearing (owner fault 2026-12-29): reading
// the combined Admin-team feed marks the shown member
// messages read, a report read there sends the report-seen
// notice once, personal-message reports stay unread for an
// admin who may not see them, older unread outside the
// returned range is untouched, and replying in a thread
// (either direction) clears the other side's unread.
// Mock D1 via node:sqlite; no network.
// Run: node src/chatunread.test.mjs   (from backend/)
import { DatabaseSync } from "node:sqlite";
import assert from "node:assert";
import {
  ensureChatTables, markAdminFeedRead,
  markThreadReadByAdmin, markThreadReadByUser,
  unreadReportCount,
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
CREATE TABLE security_events (id TEXT PRIMARY KEY, type TEXT,
  user_id TEXT, ip TEXT, detail TEXT, created_at TEXT);
INSERT INTO users (id, name, email, status) VALUES
  ('member1', 'Member One', 'one@gmail.com', 'approved'),
  ('member2', 'Member Two', 'two@gmail.com', 'approved');
INSERT INTO admins (id, email, role) VALUES
  ('admin1', 'team@gmail.com', 'admin'),
  ('ownerA', 'owner@gmail.com', 'owner');
`);
const env = { DB: { prepare: (sql) => new Stmt(sqlite, sql) },
  ADMIN_EMAIL: "owner@gmail.com" };
// Push is fire-and-forget here; never awaited by the test.
const ctx = { waitUntil() {} };
const teamAdmin = { id: "admin1", email: "team@gmail.com",
  role: "admin", permissions: null };
const owner = { id: "ownerA", email: "owner@gmail.com",
  role: "owner", permissions: null };

await ensureChatTables(env);
const ins = sqlite.prepare(
  `INSERT INTO admin_thread_messages
     (id, user_id, sender_type, sender_name, body, created_at,
      kind, report_source)
   VALUES (?, ?, ?, ?, ?, '2026-12-29T00:00:00Z', ?, ?)`);
ins.run("m1", "member1", "user", "Member One", "hello", "", "");
ins.run("m2", "member1", "user", "Member One", "report",
  "report", "");
ins.run("m3", "member2", "user", "Member Two", "personal report",
  "report", "personal");
ins.run("m4", "member2", "user", "Member Two", "later", "", "");
const rows = sqlite.prepare(
  "SELECT * FROM admin_thread_messages ORDER BY seq").all();
assert.equal(rows.length, 4);
const unread = () => sqlite.prepare(
  `SELECT COUNT(*) AS n FROM admin_thread_messages
    WHERE sender_type = 'user' AND read_by_admin_at IS NULL`)
  .get().n;
assert.equal(unread(), 4);

// Team admin reads a feed page holding m1..m3 only: m1 and
// the public report m2 clear, the personal report m3 (not
// visible to this admin) and m4 outside the page stay unread.
await markAdminFeedRead(env, teamAdmin, rows.slice(0, 3), ctx);
assert.equal(unread(), 2, "feed read clears shown messages");
const seenNotices = () => sqlite.prepare(
  `SELECT COUNT(*) AS n FROM admin_thread_messages
    WHERE sender_type = 'admin'
      AND body LIKE 'Your report has been seen%'`).get().n;
assert.equal(seenNotices(), 1, "report-seen notice sent once");
assert.equal(await unreadReportCount(env, teamAdmin), 0,
  "team admin report count clear");
assert.equal(await unreadReportCount(env, owner), 1,
  "personal report still waiting for the Owner");

// Reading the same page again sends no second notice (the
// real feed re-fetches, so its rows now carry the read mark).
const refetched = sqlite.prepare(
  `SELECT * FROM admin_thread_messages
    WHERE id IN ('m1', 'm2', 'm3') ORDER BY seq`).all();
await markAdminFeedRead(env, teamAdmin, refetched, ctx);
assert.equal(seenNotices(), 1, "no duplicate report-seen notice");

// Owner reads the rest: personal report clears too.
const rest = sqlite.prepare(
  `SELECT * FROM admin_thread_messages
    WHERE sender_type = 'user' ORDER BY seq`).all();
await markAdminFeedRead(env, owner, rest, ctx);
assert.equal(unread(), 0, "owner feed read clears all");
assert.equal(seenNotices(), 2,
  "personal reporter told once, by the Owner read");

// Replying clears the other side, reports excepted for admin.
ins.run("m5", "member1", "user", "Member One", "again", "", "");
ins.run("m6", "member1", "user", "Member One", "report 2",
  "report", "");
await markThreadReadByAdmin(env, "member1");
assert.equal(unread(), 1, "admin reply clears plain unread");
assert.equal(await unreadReportCount(env, owner), 1,
  "report waits for the seen notice path");
ins.run("m7", "member1", "admin", "Admin team", "reply", "", "");
await markThreadReadByUser(env, "member1");
const userUnread = sqlite.prepare(
  `SELECT COUNT(*) AS n FROM admin_thread_messages
    WHERE user_id = 'member1' AND sender_type = 'admin'
      AND read_by_user_at IS NULL`).get().n;
assert.equal(userUnread, 0, "member reply clears admin unread");

console.log("chatunread.test.mjs: all checks passed");
