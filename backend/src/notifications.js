// Presence + push endpoints (2026-12-19). The sender, token store
// and trigger helpers live in push.js; presence shapes in
// presence.js. This file is only the authenticated HTTP surface:
//
//   Either app (public identifiers only, no login needed):
//     GET  /api/push/config?app=public|admin
//          { enabled, projectId, apiKey, gcmSenderId,
//            applicationId } -- dormant until enabled
//   Member (public app):
//     POST /api/push/register      { token, platform?, deviceId?,
//                                    appVersion?, preferences? }
//     POST /api/push/unregister    { token }
//     GET  /api/push/preferences
//     POST /api/push/preferences   { publicChat, adminThread,
//                                    adminAlerts, approvals, updates }
//     GET  /api/push/status        (any-token status)
//     POST /api/push/status        { token } (this-device status)
//     POST /api/me/presence        { visibility:
//                                    everyone|admins|nobody }
//     POST /api/presence           { state: online|offline }
//                                    (app foreground / leaving)
//   Admin (BCW Admin app): same under /api/admin/push/*, plus
//     POST /api/admin/me/presence  { visibility }
//     POST /api/admin/push/broadcast-update   (OWNER ONLY)
//          { app: public|admin|both, version?, title?, message? }
//
// A member token can only be registered for the public app and an
// admin token only for the admin app; the app is taken from the
// session, never trusted from the body. Registration needs a
// logged-in member (waiting members included, so the approval
// notice can reach them) but not an approved one. Blocked members
// cannot register.
//
// Status answers the periodic-check question: the client may stop
// periodic update/chat checks ONLY when periodicChecksCanStop is
// true (FCM configured on the server AND this device's token
// registered -- pass the token, or use the register response).
// App-open and chat-open fetches always stay.
import { ApiError, ok, readBody, cleanString, pick, clientIp } from "./util.js";
import { rateLimit, logSecurityEvent } from "./db.js";
import { requireUser } from "./auth.js";
import { requireAdmin, requireOwner, publicAdmin } from "./admin.js";
import {
  presenceOut, isPresenceVisibility,
  setUserPresenceVisibility, setAdminPresenceVisibility,
  setUserPresenceState, setAdminPresenceState,
} from "./presence.js";
import {
  pushClientConfig,
  pushStatus, registerPushToken, unregisterPushToken,
  getPushPreferences, setPushPreferences, notifyAppUpdate,
  notifyFriendPresence, schedulePush,
} from "./push.js";

/**
 * Dormant-by-default client config: public Firebase identifiers
 * for manual init on the phone, enabled only when the owner has
 * set every value for that app. No secret is ever included.
 */
export async function pushConfig(request, env, url) {
  const app = url?.searchParams?.get("app") || "";
  return ok(pushClientConfig(env, app));
}

function visibilityFromBody(body) {
  const value = pick(body, "visibility", "presenceVisibility",
    "presence_visibility");
  if (!isPresenceVisibility(value)) {
    throw new ApiError(400, "presence_visibility_invalid",
      "Choose who can see when you are online: everyone, admins "
      + "or nobody. Admins means only the admin team; nobody means "
      + "no member can see it. The admin team can always see it in "
      + "BCW Admin.");
  }
  return String(value).trim().toLowerCase();
}

async function memberActor(request, env) {
  const { user } = await requireUser(request, env);
  if (user.status === "blocked") {
    throw new ApiError(403, "blocked",
      "This account is blocked. یہ اکاؤنٹ بلاک ہے۔",
      { status: user.status });
  }
  return user;
}

// ---------- Member endpoints ----------

export async function userPushRegister(request, env) {
  const user = await memberActor(request, env);
  await rateLimit(env, `push-register:${user.id}`, 60, 3600);
  const body = await readBody(request, 16384);
  const token = await registerPushToken(env, "user", user.id, "public", body);
  return ok({
    registered: true,
    push: await pushStatus(env, "user", user.id, "public", token),
    presence: presenceOut(user, "self"),
    message: "Notifications are on for this phone.",
  });
}

export async function userPushUnregister(request, env) {
  const user = await memberActor(request, env);
  const body = await readBody(request, 16384).catch(() => ({}));
  const removed = await unregisterPushToken(env, "user", user.id,
    "public", pick(body, "token", "fid", "pushToken", "fcmToken"));
  return ok({
    unregistered: removed,
    push: await pushStatus(env, "user", user.id, "public"),
  });
}

export async function userPushPreferences(request, env) {
  const user = await memberActor(request, env);
  if (request.method === "POST" || request.method === "PUT") {
    const body = await readBody(request, 16384);
    const preferences = await setPushPreferences(
      env, "user", user.id, "public", body.preferences || body);
    return ok({ preferences, message: "Notification choices saved." });
  }
  return ok({
    preferences: await getPushPreferences(env, "user", user.id, "public"),
  });
}

export async function userPushStatus(request, env) {
  const user = await memberActor(request, env);
  const body = request.method === "POST"
    ? await readBody(request, 16384).catch(() => ({})) : {};
  const token = cleanString(
    pick(body, "token", "fid", "pushToken", "fcmToken"), 4096);
  return ok({
    push: await pushStatus(env, "user", user.id, "public", token),
    presence: presenceOut(user, "self"),
  });
}

export async function userSetPresence(request, env) {
  const user = await memberActor(request, env);
  await rateLimit(env, `presence:${user.id}`, 60, 3600);
  const body = await readBody(request, 16384);
  const visibility = visibilityFromBody(body);
  await setUserPresenceVisibility(env, user.id, visibility);
  user.presence_visibility = visibility;
  const messages = {
    everyone: "Members can now see when you are online and when "
      + "you were last seen.",
    admins: "Only the admin team can now see when you are online "
      + "and when you were last seen. Members cannot see it.",
    nobody: "No member can now see when you are online or when "
      + "you were last seen. The admin team can still see it in "
      + "BCW Admin.",
  };
  return ok({
    presence: presenceOut(user, "self"),
    message: messages[visibility],
  });
}

// ---------- Admin endpoints ----------

export async function adminPushRegister(request, env) {
  const admin = await requireAdmin(request, env);
  await rateLimit(env, `push-register-admin:${admin.id}`, 60, 3600);
  const body = await readBody(request, 16384);
  const token = await registerPushToken(env, "admin", admin.id, "admin", body);
  return ok({
    registered: true,
    push: await pushStatus(env, "admin", admin.id, "admin", token),
    presence: presenceOut(admin, "self"),
    message: "Admin notifications are on for this phone.",
  });
}

export async function adminPushUnregister(request, env) {
  const admin = await requireAdmin(request, env);
  const body = await readBody(request, 16384).catch(() => ({}));
  const removed = await unregisterPushToken(env, "admin", admin.id,
    "admin", pick(body, "token", "fid", "pushToken", "fcmToken"));
  return ok({
    unregistered: removed,
    push: await pushStatus(env, "admin", admin.id, "admin"),
  });
}

export async function adminPushPreferences(request, env) {
  const admin = await requireAdmin(request, env);
  if (request.method === "POST" || request.method === "PUT") {
    const body = await readBody(request, 16384);
    const preferences = await setPushPreferences(
      env, "admin", admin.id, "admin", body.preferences || body);
    return ok({ preferences, message: "Notification choices saved." });
  }
  return ok({
    preferences: await getPushPreferences(env, "admin", admin.id, "admin"),
  });
}

export async function adminPushStatus(request, env) {
  const admin = await requireAdmin(request, env);
  const body = request.method === "POST"
    ? await readBody(request, 16384).catch(() => ({})) : {};
  const token = cleanString(
    pick(body, "token", "fid", "pushToken", "fcmToken"), 4096);
  return ok({
    push: await pushStatus(env, "admin", admin.id, "admin", token),
    presence: presenceOut(admin, "self"),
    admin: publicAdmin(admin),
  });
}

export async function adminSetPresence(request, env) {
  const admin = await requireAdmin(request, env);
  await rateLimit(env, `presence-admin:${admin.id}`, 60, 3600);
  const body = await readBody(request, 16384);
  const visibility = visibilityFromBody(body);
  await setAdminPresenceVisibility(env, admin.id, visibility);
  admin.presence_visibility = visibility;
  return ok({
    presence: presenceOut(admin, "self"),
    admin: publicAdmin(admin),
    message: visibility === "everyone"
      ? "Members can now see when you are online and when you "
        + "were last seen."
      : "Members can no longer see when you are online or when "
        + "you were last seen. The admin team can still see it in "
        + "BCW Admin.",
  });
}

/**
 * Owner-only app-update broadcast. Sends to the chosen app's
 * registered tokens (updates preference on). Counts only in the
 * response; when Firebase is not set up yet this honestly reports
 * configured: false and sends nothing.
 */
export async function adminBroadcastUpdate(request, env, ctx) {
  const owner = await requireOwner(request, env);
  await rateLimit(env, `push-broadcast:${owner.id}`, 20, 3600);
  const body = await readBody(request, 16384);
  const appInput = cleanString(pick(body, "app"), 20).toLowerCase();
  const apps = appInput === "admin" ? ["admin"]
    : appInput === "both" ? ["public", "admin"] : ["public"];
  const version = cleanString(pick(body, "version"), 40);
  const title = cleanString(pick(body, "title"), 120);
  const message = cleanString(pick(body, "message", "body"), 500);
  const results = {};
  for (const app of apps) {
    // Awaited (not waitUntil): the owner asked for this broadcast
    // and gets the real counts back.
    results[app] = await notifyAppUpdate(env,
      { app, version, title, message });
  }
  await logSecurityEvent(env, "push_update_broadcast",
    `${apps.join(",")} version=${version || "-"} by ${owner.email}`,
    clientIp(request));
  const configured = Object.values(results).some((r) => r.configured);
  const sent = Object.values(results).reduce((a, r) => a + r.sent, 0);
  return ok({
    broadcast: results,
    configured,
    message: configured
      ? `Update notification sent to ${sent} phone${sent === 1 ? "" : "s"}.`
      : "Push notifications are not set up yet, so nothing was "
        + "sent. Members will still see the update when they open "
        + "the app.",
  });
}

export { schedulePush };

/** App foreground/leaving word (owner order 2026-12-22):
 *  online while the app is in front, offline + last seen the
 *  moment it leaves, quiet heartbeat while silent. */
export async function userPresenceState(request, env, ctx) {
  const { user } = await requireUser(request, env);
  await rateLimit(env, `presence-state:${user.id}`, 180, 3600);
  const body = await readBody(request, 4096);
  const state = cleanString(pick(body, "state"), 20).toLowerCase();
  if (state !== "online" && state !== "offline") {
    throw new ApiError(400, "presence_state_invalid",
      "Presence state must be online or offline.");
  }
  const result = await setUserPresenceState(env, user, state);
  if (result.changed) {
    await schedulePush(ctx, notifyFriendPresence(env, {
      sender: { id: result.userId, name: result.name },
      online: result.online, visibility: result.visibility,
    }));
  }
  return ok({ presence: result });
}

export async function adminPresenceState(request, env, ctx) {
  const admin = await requireAdmin(request, env);
  await rateLimit(env, `presence-state-admin:${admin.id}`, 180, 3600);
  const body = await readBody(request, 4096);
  const state = cleanString(pick(body, "state"), 20).toLowerCase();
  if (state !== "online" && state !== "offline") {
    throw new ApiError(400, "presence_state_invalid",
      "Presence state must be online or offline.");
  }
  const result = await setAdminPresenceState(env, admin, state);
  if (result.changed && result.userId) {
    await schedulePush(ctx, notifyFriendPresence(env, {
      sender: { id: result.userId, name: result.name },
      online: result.online, visibility: result.visibility,
    }));
  }
  return ok({ presence: result });
}
