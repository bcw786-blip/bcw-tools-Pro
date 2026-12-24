// Full-name change compatibility layer (2026-12-17): name changes are
// now one field of the bundled profile approval request (profile.js).
// POST /api/me/name-change creates/updates the name field of that same
// bundle (submitting again replaces the pending name, it no longer
// conflicts), and the admin name-change endpoints list/decide the
// bundled requests that contain a name change. Old pending
// name_change_requests rows are migrated into the bundle on read by
// profile.js; decided legacy rows remain as history for the status
// check below. Gated by the approveUsers right; owner always passes.
import { ApiError, ok, readBody, cleanString, pick } from "./util.js";
import {
  all, first, run, approvalBlockedFor, assertApprovalRequestsAllowed,
} from "./db.js";
import { requireApprovedUser } from "./auth.js";
import {
  submitProfileChanges, pendingProfileRequest,
  pendingProfileApprovalCounts, adminProfileApprovals,
  adminApproveProfileApproval, adminRejectProfileApproval,
  migrateLegacyNameChanges, parseProfileChanges,
  autoApproveOwnProfileChanges,
} from "./profile.js";
import { recognizedAdminForUser } from "./admin.js";
import { assertExtraControlOpen } from "./extracontrols.js";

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

// ---------- User side ----------
export async function myNameChange(request, env) {
  const { user } = await requireApprovedUser(request, env);
  await ensureNameChangeTable(env);
  // A pending name change lives in the bundled profile request now
  // (legacy pending rows migrate into it here).
  const pending = await pendingProfileRequest(env, user.id);
  let requestOut = null;
  if (pending && pending.changes.name) {
    requestOut = {
      id: pending.id, userId: user.id,
      oldName: pending.changes.name.old,
      newName: pending.changes.name.new,
      status: "pending", createdAt: pending.createdAt,
      decidedAt: null,
    };
  } else {
    // No pending name change: report the last decided one, whether it
    // was decided as a bundled profile request or a legacy row.
    const decided = await all(env,
      "SELECT * FROM profile_change_requests WHERE user_id = ? "
      + "AND status != 'pending' ORDER BY decided_at DESC LIMIT 5",
      user.id);
    const bundled = decided.find(
      (r) => parseProfileChanges(r.changes).name);
    if (bundled) {
      const change = parseProfileChanges(bundled.changes).name;
      requestOut = {
        id: bundled.id, userId: user.id,
        oldName: change.old, newName: change.new,
        status: bundled.status, createdAt: bundled.created_at,
        decidedAt: bundled.decided_at || null,
      };
    } else {
      const row = await first(env,
        "SELECT * FROM name_change_requests WHERE user_id = ? "
        + "ORDER BY created_at DESC LIMIT 1", user.id);
      if (row) {
        requestOut = {
          id: row.id, userId: row.user_id,
          oldName: row.old_name, newName: row.new_name,
          status: row.status, createdAt: row.created_at,
          decidedAt: row.decided_at || null,
        };
      }
    }
  }
  return ok({
    currentName: user.name,
    request: requestOut,
    pendingRequest: pending,
    // Account screen shows the notice + disables sending when true.
    approvalBlocked: await approvalBlockedFor(env, user.id),
  });
}

export async function requestNameChange(request, env, ctx) {
  const { user } = await requireApprovedUser(request, env);
  // Approval-request block: plain English + Urdu rejection.
  // No separate name-change feature any more: this old
  // endpoint only updates the name field of the bundled
  // profile approval, for older app builds.
  // Recognized admin (Admin tag ON): no approval block, no loop.
  const recognizedAdmin = await recognizedAdminForUser(env, user);
  if (!recognizedAdmin) {
    await assertExtraControlOpen(env, "profileChangeRequestsOpen");
    await assertApprovalRequestsAllowed(env, user);
  }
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
  // Same bundled profile request: replaces any pending name field,
  // keeps other pending profile fields waiting with it.
  if (recognizedAdmin) {
    await autoApproveOwnProfileChanges(env, user, { name: newName },
      recognizedAdmin);
    return ok({
      message: "Name changed. Your new name is showing now.",
      request: {
        id: null, oldName: user.name, newName, status: "approved",
      },
      pendingRequest: null,
    });
  }
  const { request: pending } =
    await submitProfileChanges(env, user, { name: newName }, ctx);
  return ok({
    message: "Name change sent for profile approval. Your name will "
      + "change only after the admin approves it.",
    request: {
      id: pending ? pending.id : null,
      oldName: user.name, newName, status: "pending",
    },
    pendingRequest: pending,
  });
}

// ---------- Admin side (compatibility shapes) ----------
export async function adminNameChanges(request, env) {
  const response = await adminProfileApprovals(request, env);
  const data = await response.clone().json();
  const requests = (data.requests || [])
    .filter((r) => r.changes && r.changes.name)
    .map((r) => ({
      id: r.id, userId: r.userId,
      oldName: r.changes.name.old, newName: r.changes.name.new,
      status: r.status, createdAt: r.createdAt, decidedAt: null,
      email: r.email, whatsapp: r.whatsapp,
      currentName: r.currentName, changes: r.changes,
    }));
  return ok({ requests, pendingCount: requests.length });
}

// Approving/rejecting by the old endpoint decides the whole bundled
// profile request that contains the name change.
export function adminApproveNameChange(request, env, id, ctx) {
  return adminApproveProfileApproval(request, env, id, ctx);
}
export function adminRejectNameChange(request, env, id, ctx) {
  return adminRejectProfileApproval(request, env, id, ctx);
}

export async function pendingNameChangeCount(env) {
  return (await pendingProfileApprovalCounts(env)).withNameChange;
}

export { migrateLegacyNameChanges };
