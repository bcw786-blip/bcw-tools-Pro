// Full-name change requests (2026-12-17): a user asks in Account, the
// name does NOT change until an admin approves in BCW Admin. Approve
// updates users.name (chat joins users, so the new name shows
// everywhere at once); reject keeps the old name. Gated by the existing
// approveUsers right; owner always passes. Table created additively.
import { ApiError, ok, readBody, cleanString, pick, nowIso } from "./util.js";
import {
  all, first, run, logSecurityEvent,
  approvalBlockedFor, assertApprovalRequestsAllowed, assertFeatureOn,
} from "./db.js";
import { requireApprovedUser } from "./auth.js";
import { requirePermission, maskUserContact } from "./admin.js";

let tableReady = false;
export async function ensureNameChangeTable(env) {
  if (tableReady) return;
  await run(env, `CREATE TABLE IF NOT EXISTS name_change_requests (
    id TEXT PRIMARY KEY,
    user_id TEXT NOT NULL,
    old_name TEXT NOT NULL,
    new_name TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'pending'
      CHECK (status IN ('pending', 'approved', 'rejected')),
    created_at TEXT NOT NULL,
    decided_at TEXT,
    decided_by TEXT
  )`);
  await run(env, "CREATE INDEX IF NOT EXISTS idx_name_change_status "
    + "ON name_change_requests (status, created_at)");
  tableReady = true;
}

function out(row) {
  return {
    id: row.id, userId: row.user_id,
    oldName: row.old_name, newName: row.new_name,
    status: row.status, createdAt: row.created_at,
    decidedAt: row.decided_at || null,
  };
}

// ---------- User side ----------
export async function myNameChange(request, env) {
  const { user } = await requireApprovedUser(request, env);
  await ensureNameChangeTable(env);
  const row = await first(env,
    "SELECT * FROM name_change_requests WHERE user_id = ? "
    + "ORDER BY created_at DESC LIMIT 1", user.id);
  return ok({
    currentName: user.name,
    request: row ? out(row) : null,
    // Account screen shows the notice + disables sending when true.
    approvalBlocked: await approvalBlockedFor(env, user.id),
  });
}

export async function requestNameChange(request, env) {
  const { user } = await requireApprovedUser(request, env);
  // Approval-request block: plain English + Urdu rejection.
  await assertFeatureOn(env, "name-change", "Name change");
  await assertApprovalRequestsAllowed(env, user);
  await ensureNameChangeTable(env);
  const body = await readBody(request);
  const newName = cleanString(pick(body, "newName", "name"), 80);
  if (!newName || newName.length < 2) {
    throw new ApiError(400, "name_required",
      "Write your new full name first.");
  }
  if (newName.toLowerCase() === String(user.name || "").toLowerCase()) {
    throw new ApiError(400, "name_same",
      "This is already your name. Write a different name.");
  }
  const pending = await first(env,
    "SELECT id FROM name_change_requests WHERE user_id = ? AND status = 'pending'",
    user.id);
  if (pending) {
    throw new ApiError(409, "name_change_pending",
      "Your name change request is already waiting for admin approval.");
  }
  const id = crypto.randomUUID();
  await run(env,
    "INSERT INTO name_change_requests (id, user_id, old_name, new_name, "
    + "status, created_at) VALUES (?, ?, ?, ?, 'pending', ?)",
    id, user.id, user.name, newName, nowIso());
  return ok({
    message: "Name change request sent. Your name will change only "
      + "after the admin approves it.",
    request: { id, oldName: user.name, newName, status: "pending" },
  });
}

// ---------- Admin side ----------
export async function adminNameChanges(request, env) {
  const admin = await requirePermission(request, env, "approveUsers");
  await ensureNameChangeTable(env);
  const rows = await all(env,
    `SELECT r.*, u.email AS email, u.whatsapp AS whatsapp, u.name AS current_name
     FROM name_change_requests r JOIN users u ON u.id = r.user_id
     WHERE r.status = 'pending' ORDER BY r.created_at ASC LIMIT 200`);
  return ok({
    // Email/WhatsApp masked unless the admin holds viewEmail/viewPhone.
    requests: rows.map((r) => maskUserContact({
      ...out(r), email: r.email, whatsapp: r.whatsapp,
      currentName: r.current_name,
    }, admin)),
    pendingCount: rows.length,
  });
}

async function decide(request, env, id, approve) {
  const admin = await requirePermission(request, env, "approveUsers");
  await ensureNameChangeTable(env);
  const row = await first(env,
    "SELECT * FROM name_change_requests WHERE id = ?", id);
  if (!row) {
    throw new ApiError(404, "not_found", "This request was not found.");
  }
  if (row.status !== "pending") {
    throw new ApiError(409, "already_decided",
      "This request was already " + row.status + ".");
  }
  const now = nowIso();
  if (approve) {
    await run(env, "UPDATE users SET name = ? WHERE id = ?",
      row.new_name, row.user_id);
  }
  await run(env,
    "UPDATE name_change_requests SET status = ?, decided_at = ?, "
    + "decided_by = ? WHERE id = ?",
    approve ? "approved" : "rejected", now, admin.email, id);
  await logSecurityEvent(env,
    approve ? "name_change_approved" : "name_change_rejected",
    `${row.old_name} -> ${row.new_name} by ${admin.email}`, "");
  return ok({
    message: approve
      ? `Name changed: ${row.old_name} is now ${row.new_name}.`
      : `Request rejected. The name stays ${row.old_name}.`,
  });
}
export function adminApproveNameChange(request, env, id) {
  return decide(request, env, id, true);
}
export function adminRejectNameChange(request, env, id) {
  return decide(request, env, id, false);
}

export async function pendingNameChangeCount(env) {
  try {
    await ensureNameChangeTable(env);
    const row = await first(env,
      "SELECT COUNT(*) AS n FROM name_change_requests WHERE status = 'pending'");
    return row?.n || 0;
  } catch {
    return 0;
  }
}
