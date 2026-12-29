// BCW Tools Pro API — Cloudflare Worker router.
// Auth handlers: auth.js · Admin handlers: admin.js · Email: email.js
// This file also serves public settings, YouTube videos, notes/files
// metadata CRUD, tool events and the OTA version/bundle manifest.
import {
  ApiError, ok, fail, readBody, cleanString, pick, nowIso, clientIp,
  bearerToken,
} from "./util.js";
import {
  all, first, run, getSetting, setSetting, getJsonSetting, getBoolSetting,
  getCommunityModes, getFeatureStates, getFeatureStatesForClient,
  rateLimit, logSecurityEvent, adminTaggedRole, getSession,
  applyMemberFeatureOverrides, getMemberFeatureOverrides,
} from "./db.js";
import * as auth from "./auth.js";
import * as admin from "./admin.js";
import * as chat from "./chat.js";
import * as polls from "./polls.js";
import * as namechange from "./namechange.js";
import * as profile from "./profile.js";
import * as personal from "./personal.js";
import * as community from "./community.js";
import * as voiceroom from "./voiceroom.js";
import * as livestudio from "./livestudio.js";
import * as youtube from "./youtube.js";
import * as cricket from "./cricket.js";
import * as notifications from "./notifications.js";
import * as passwordhelp from "./passwordhelp.js";
import * as accounts from "./accounts.js";
import * as development from "./development.js";
import * as devtool from "./devtool.js";
import { fcmConfigured } from "./push.js";
import { changelogFor, changesSince } from "./changelog.js";
import {
  getExtraControls, publicExtraControls,
} from "./extracontrols.js";
import {
  PUBLIC_DOWNLOAD_KEY, resolvePublicDownloadInfo,
} from "./publicdownload.js";

// ---------- CORS ----------
// Bearer-token API (no cookies), so a permissive default is safe for the
// app/WebView. Restrict with ALLOWED_ORIGINS="https://example.com,https://…".
function corsHeaders(request, env) {
  const allowed = String(env.ALLOWED_ORIGINS || "*").split(",").map((s) => s.trim()).filter(Boolean);
  const origin = request.headers.get("origin") || "";
  const allowOrigin = allowed.includes("*") ? "*" : allowed.includes(origin) ? origin : allowed[0] || "*";
  return {
    "access-control-allow-origin": allowOrigin,
    "access-control-allow-methods": "GET, POST, PUT, PATCH, DELETE, OPTIONS",
    "access-control-allow-headers": "authorization, content-type, x-bcw-client, x-bcw-file-name, x-bcw-caption, x-bcw-as-document, x-bcw-media-duration-ms, x-bcw-flash, range",
    "access-control-expose-headers": "content-range, accept-ranges, content-length",
    "access-control-max-age": "86400",
    vary: "origin",
  };
}

function withCors(response, request, env) {
  const headers = new Headers(response.headers);
  for (const [k, v] of Object.entries(corsHeaders(request, env))) headers.set(k, v);
  return new Response(response.body, { status: response.status, headers });
}

// ---------- Public settings / health ----------

async function publicSettings(env, request) {
  // Member Permissions: a signed-in member receives only
  // their own effective feature states (their Always On/Off
  // applied). Anonymous and Admin-app callers keep the global
  // states, so an override never shows to anyone else.
  let memberId = null;
  try {
    const session = request
      ? await getSession(env, bearerToken(request)) : null;
    if (session?.role === "user") memberId = session.user_id;
  } catch { memberId = null; }
  const [communityModes, announcement, toolVisibility, allowVpn,
      globalFeatureStates, openingNotes, extraControls] =
    await Promise.all([
    getCommunityModes(env),
    getSetting(env, "announcement", ""),
    getJsonSetting(env, "tool_visibility", {}),
    getBoolSetting(env, "allow_vpn", false),
    getFeatureStatesForClient(env, request),
    getJsonSetting(env, "feature_opening_notes", {}),
    getExtraControls(env),
  ]);
  const featureStates = memberId
    ? await applyMemberFeatureOverrides(
        env, globalFeatureStates, memberId)
    : globalFeatureStates;
  const memberFeatureOverrides = memberId
    ? await getMemberFeatureOverrides(env, memberId) : {};
  // Feature opening notes (owner 2026-12-21): when the owner turns a
  // feature On, the improvements made while it was closed are
  // announced here once (English + Urdu), ahead of the owner's own
  // announcement, for 14 days and only while the feature stays On.
  // The What's new history keeps the same parts permanently.
  const opening = [];
  if (openingNotes && typeof openingNotes === "object") {
    for (const [key, note] of Object.entries(openingNotes)) {
      if (!note || featureStates[key] !== "on") continue;
      const at = Date.parse(note.at || "");
      if (!Number.isFinite(at)
          || Date.now() - at > 14 * 24 * 60 * 60 * 1000) continue;
      if (note.text) opening.push(String(note.text));
      if (note.textUr) opening.push(String(note.textUr));
    }
  }
  return ok({
    // Owner 2026-12-23: only the owner's own announcement
    // shows on Home. Feature opening notes no longer prepend
    // themselves there (they read as a default announcement
    // that could not be cleared from Admin).
    announcement: extraControls.announcementVisible
      ? (announcement || "") : "",
    extraControls: publicExtraControls(extraControls),
    toolVisibility,
    // Owner toggle (Admin settings), default false. Client-facing flag
    // only; the server does not detect VPN use.
    allowVpn,
    // Community section modes: off (visible coming soon, default) /
    // on (submissions open) / hidden (section not shown).
    communityWhatsappMode: communityModes.whatsapp_group,
    communityYoutubeMode: communityModes.youtube_channel,
    communityWhatsappChannelMode: communityModes.whatsapp_channel,
    communityModes,
    featureStates,
    // This member's own overrides only ({} for everyone
    // else); the phone uses them so Always Off also closes
    // a facility its Admin-tag/tester access would open.
    memberFeatureOverrides,
    // Push: only whether FCM is set up on the server (never secret
    // values). Periodic checks may stop only when this is true AND
    // this device's token is registered (POST /api/push/status).
    pushConfigured: fcmConfigured(env),
  });
}

// ---------- YouTube videos (RSS, no API key needed) ----------

let videoCache = { at: 0, videos: [] };

function decodeXml(text) {
  return String(text || "")
    .replace(/<!\[CDATA\[([\s\S]*?)\]\]>/g, "$1")
    .replace(/&#x([0-9a-fA-F]+);/g,
      (m, hex) => String.fromCodePoint(parseInt(hex, 16)))
    .replace(/&#(\d+);/g,
      (m, dec) => String.fromCodePoint(Number(dec)))
    .replace(/&amp;/g, "&").replace(/&lt;/g, "<").replace(/&gt;/g, ">")
    .replace(/&quot;/g, '"').replace(/&apos;/g, "'")
    .trim();
}

function parseRss(xml) {
  const videos = [];
  for (const entry of xml.split("<entry>").slice(1)) {
    const grab = (tag) => {
      const m = entry.match(new RegExp(`<${tag}[^>]*>([\\s\\S]*?)</${tag}>`));
      return m ? decodeXml(m[1]) : "";
    };
    const videoId = grab("yt:videoId");
    if (!videoId) continue;
    videos.push({
      id: videoId,
      videoId,
      title: grab("title"),
      publishedAt: grab("published"),
      description: grab("media:description").slice(0, 500),
      url: `https://www.youtube.com/watch?v=${videoId}`,
      thumbnail: `https://i.ytimg.com/vi/${videoId}/hqdefault.jpg`,
    });
  }
  return videos;
}

// Blind Communication World (@blindcommunicationworld) channel ID,
// used when YOUTUBE_CHANNEL_ID is not configured.
const DEFAULT_YOUTUBE_CHANNEL_ID = "UCn70z4sRIpJiGURwGftUzyA";

async function videos(env) {
  // RSS needs the channel ID (UC…): YOUTUBE_CHANNEL_ID overrides the
  // default above, or a full YOUTUBE_RSS_URL overrides both.
  const channelId = env.YOUTUBE_CHANNEL_ID || DEFAULT_YOUTUBE_CHANNEL_ID;
  const feedUrl = env.YOUTUBE_RSS_URL ||
    `https://www.youtube.com/feeds/videos.xml?channel_id=${encodeURIComponent(channelId)}`;
  if (Date.now() - videoCache.at < 30 * 60_000 && videoCache.videos.length) {
    return ok({ videos: videoCache.videos, source: "cache" });
  }
  try {
    const res = await fetch(feedUrl, { headers: { accept: "application/atom+xml", "user-agent": "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36" } });
    if (!res.ok) throw new Error(`rss ${res.status}`);
    const list = parseRss(await res.text());
    if (list.length) videoCache = { at: Date.now(), videos: list };
    return ok({ videos: list, source: "rss" });
  } catch {
    // Spec: fall back to an empty list rather than erroring the home screen.
    return ok({ videos: videoCache.videos || [], source: "fallback" });
  }
}

// ---------- Notes (approved users; text synced in D1) ----------

function noteOut(n) {
  return {
    id: n.id, title: n.title, body: n.body, content: n.body,
    pinned: Boolean(n.pinned), createdAt: n.created_at, updatedAt: n.updated_at,
  };
}

async function notes(request, env, id) {
  const { user } = await auth.requireApprovedUser(request, env);
  if (request.method === "GET" && !id) {
    const rows = await all(env,
      "SELECT * FROM notes WHERE user_id = ? ORDER BY pinned DESC, updated_at DESC LIMIT 500",
      user.id);
    return ok({ notes: rows.map(noteOut) });
  }
  if (request.method === "POST" && !id) {
    const body = await readBody(request, 1_100_000);
    const title = cleanString(pick(body, "title"), 300) || "Untitled note";
    const text = String(pick(body, "body", "content", "text") ?? "");
    if (text.length > 1_000_000) throw new ApiError(413, "note_too_large", "Note is too large.");
    const now = nowIso();
    const noteId = crypto.randomUUID();
    await run(env,
      "INSERT INTO notes (id, user_id, title, body, pinned, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
      noteId, user.id, title, text, body.pinned ? 1 : 0, now, now);
    return ok({ note: noteOut(await first(env, "SELECT * FROM notes WHERE id = ?", noteId)) }, 201);
  }
  const existing = id
    ? await first(env, "SELECT * FROM notes WHERE id = ? AND user_id = ?", id, user.id)
    : null;
  if (!existing) throw new ApiError(404, "note_not_found", "Note not found.");
  if (request.method === "GET") return ok({ note: noteOut(existing) });
  if (request.method === "DELETE") {
    await run(env, "DELETE FROM notes WHERE id = ?", id);
    return ok({ deleted: true, message: "Note deleted." });
  }
  if (request.method === "PUT" || request.method === "PATCH") {
    const body = await readBody(request, 1_100_000);
    const title = body.title !== undefined ? cleanString(body.title, 300) || existing.title : existing.title;
    const text = pick(body, "body", "content", "text");
    if (text !== undefined && String(text).length > 1_000_000) {
      throw new ApiError(413, "note_too_large", "Note is too large.");
    }
    await run(env,
      "UPDATE notes SET title = ?, body = ?, pinned = ?, updated_at = ? WHERE id = ?",
      title, text !== undefined ? String(text) : existing.body,
      body.pinned !== undefined ? (body.pinned ? 1 : 0) : existing.pinned, nowIso(), id);
    return ok({ note: noteOut(await first(env, "SELECT * FROM notes WHERE id = ?", id)) });
  }
  throw new ApiError(405, "method_not_allowed", "Method not allowed.");
}

// ---------- Files metadata (approved users) ----------
// Metadata only: file bytes stay on the device (or a future R2 bucket);
// D1 stores name/size/type/location so lists can sync across devices.

function fileOut(f) {
  let metadata = {};
  try { metadata = JSON.parse(f.metadata || "{}"); } catch { /* keep {} */ }
  return {
    id: f.id, name: f.name, mimeType: f.mime_type || "", size: f.size,
    storageKey: f.storage_key || "", url: f.url || "", tool: f.tool || "",
    metadata, createdAt: f.created_at, updatedAt: f.updated_at,
  };
}

async function files(request, env, id) {
  const { user } = await auth.requireApprovedUser(request, env);
  if (request.method === "GET" && !id) {
    const rows = await all(env,
      "SELECT * FROM files WHERE user_id = ? ORDER BY updated_at DESC LIMIT 1000", user.id);
    return ok({ files: rows.map(fileOut) });
  }
  if (request.method === "POST" && !id) {
    const body = await readBody(request);
    const name = cleanString(pick(body, "name", "fileName", "file_name"), 500);
    if (!name) throw new ApiError(400, "name_required", "Enter the file name.");
    const size = Number(pick(body, "size")) || 0;
    if (size < 0) throw new ApiError(400, "size_invalid", "File size cannot be negative.");
    const now = nowIso();
    const fileId = crypto.randomUUID();
    await run(env,
      `INSERT INTO files (id, user_id, name, mime_type, size, storage_key, url, tool, metadata, created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`,
      fileId, user.id, name,
      cleanString(pick(body, "mimeType", "mime_type", "type"), 200), size,
      cleanString(pick(body, "storageKey", "storage_key", "path"), 1000),
      cleanString(pick(body, "url"), 1000),
      cleanString(pick(body, "tool"), 100),
      JSON.stringify(body.metadata && typeof body.metadata === "object" ? body.metadata : {}).slice(0, 10000),
      now, now);
    return ok({ file: fileOut(await first(env, "SELECT * FROM files WHERE id = ?", fileId)) }, 201);
  }
  const existing = id
    ? await first(env, "SELECT * FROM files WHERE id = ? AND user_id = ?", id, user.id)
    : null;
  if (!existing) throw new ApiError(404, "file_not_found", "File not found.");
  if (request.method === "GET") return ok({ file: fileOut(existing) });
  if (request.method === "DELETE") {
    await run(env, "DELETE FROM files WHERE id = ?", id);
    return ok({ deleted: true, message: "File record deleted." });
  }
  if (request.method === "PUT" || request.method === "PATCH") {
    const body = await readBody(request);
    await run(env,
      `UPDATE files SET name = ?, mime_type = ?, size = ?, storage_key = ?, url = ?,
         tool = ?, metadata = ?, updated_at = ? WHERE id = ?`,
      body.name !== undefined ? cleanString(body.name, 500) || existing.name : existing.name,
      pick(body, "mimeType", "mime_type", "type") !== undefined
        ? cleanString(pick(body, "mimeType", "mime_type", "type"), 200) : existing.mime_type,
      body.size !== undefined ? Math.max(0, Number(body.size) || 0) : existing.size,
      pick(body, "storageKey", "storage_key", "path") !== undefined
        ? cleanString(pick(body, "storageKey", "storage_key", "path"), 1000) : existing.storage_key,
      body.url !== undefined ? cleanString(body.url, 1000) : existing.url,
      body.tool !== undefined ? cleanString(body.tool, 100) : existing.tool,
      body.metadata !== undefined
        ? JSON.stringify(body.metadata && typeof body.metadata === "object" ? body.metadata : {}).slice(0, 10000)
        : existing.metadata,
      nowIso(), id);
    return ok({ file: fileOut(await first(env, "SELECT * FROM files WHERE id = ?", id)) });
  }
  throw new ApiError(405, "method_not_allowed", "Method not allowed.");
}

async function toolEvent(request, env) {
  const { user } = await auth.requireApprovedUser(request, env);
  await rateLimit(env, `tool-event:${user.id}`, 600, 3600);
  const body = await readBody(request);
  const tool = cleanString(pick(body, "tool"), 100);
  if (!tool) throw new ApiError(400, "tool_required", "Enter the tool name.");
  await run(env,
    "INSERT INTO tool_events (id, user_id, tool, action, created_at) VALUES (?, ?, ?, ?, ?)",
    crypto.randomUUID(), user.id, tool,
    cleanString(pick(body, "action"), 100) || "open", nowIso());
  return ok({ recorded: true }, 201);
}

// ---------- OTA version + bundle manifest ----------
// Design: the native shell ships once (Play Store). Web-bundle updates are
// published as a static bundle (R2 / Pages / GitHub release) plus this
// manifest. The client compares versions, downloads to a temp folder,
// verifies every file's SHA-256, then swaps atomically and keeps the
// previous bundle for rollback. minNativeVersion gates bundles that need a
// newer native shell. Only web assets are updated this way, never native code.

function otaApp(request) {
  try { return new URL(request.url).searchParams.get("app") === "admin" ? "admin" : "public"; }
  catch { return "public"; }
}
async function appVersion(env, request) {
  const app = otaApp(request);
  const stored = await getJsonSetting(env, app === "admin" ? "app_version_admin" : "app_version", null);
  const info = stored || {
    version: env.APP_VERSION || "1.0.0",
    build: Number(env.APP_BUILD) || null,
    minSupportedVersion: env.APP_MIN_SUPPORTED_VERSION || null,
    minNativeVersion: env.APP_MIN_NATIVE_VERSION || null,
    bundleUrl: env.OTA_BUNDLE_URL || null,
    bundleSha256: env.OTA_BUNDLE_SHA256 || null,
    mandatory: false,
    releaseNotes: "",
    publishedAt: null,
  };
  return ok({ ...info, appVersion: info });
}

async function appBundle(env, request) {
  const app = otaApp(request);
  const storedManifest = await getJsonSetting(env, app === "admin" ? "ota_manifest_admin" : "ota_manifest", null);
  if (storedManifest) return ok({ manifest: storedManifest, ...storedManifest });
  const info = (await getJsonSetting(env, app === "admin" ? "app_version_admin" : "app_version", null)) || {};
  const manifest = {
    version: info.version || env.APP_VERSION || "1.0.0",
    build: info.build || Number(env.APP_BUILD) || null,
    minNativeVersion: info.minNativeVersion || env.APP_MIN_NATIVE_VERSION || null,
    entry: "index.html",
    bundleUrl: info.bundleUrl || env.OTA_BUNDLE_URL || null,
    bundleSha256: info.bundleSha256 || env.OTA_BUNDLE_SHA256 || null,
    // When a bundle is published per-file, list each file here with its
    // sha256 and size; the client must verify before swapping.
    files: [],
    generatedAt: nowIso(),
  };
  return ok({ manifest, ...manifest });
}

// Serves the published OTA zip bundle itself (stored base64 in settings by
// the publish step), so no separate file host is needed. Public by design:
// it is the same web code already inside every installed app.
async function appBundleFile(env, request) {
  const app = otaApp(request);
  const b64 = await getSetting(env,
    app === "admin" ? "ota_bundle_admin_b64" : "ota_bundle_public_b64", null);
  if (!b64) throw new ApiError(404, "bundle_not_published", "No update bundle is published yet.");
  const bin = atob(b64);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return new Response(bytes, {
    headers: { "content-type": "application/zip",
      "content-disposition": `attachment; filename="bcw-${app}-bundle.zip"` },
  });
}

// ---------- APK self-update (native shell) ----------
// Same settings pattern as the OTA bundle: the publish step stores the APK
// bytes base64 in settings (apk_b64_public / apk_b64_admin) plus a small
// JSON info record (apk_info_public / apk_info_admin). The installed shell
// polls /api/app/apk, compares versionCode with its own, and when newer
// downloads downloadUrl and hands it to the Android package installer.
// Public by design: it is the same APK anyone can be given to install.
// Note on size: base64 adds ~33%, so a ~100 KB APK is a ~133 KB settings
// value, which D1 handles fine; if the APK ever grows to several MB this
// should move to R2 instead of a settings row.
// Who may see tester update notes: an authenticated admin, or an
// authenticated member who is Owner/Admin-tagged or an update tester.
// Everyone else gets the clean public notes. Never trust ?app= alone.
async function notesAudience(env, request) {
  try { await admin.requireAdmin(request, env); return "tester"; }
  catch { /* not an admin session */ }
  try {
    const { user } = await auth.requireUser(request, env);
    if (await adminTaggedRole(env, user.id)
        || await admin.isUpdateTester(env, user.id)) return "tester";
  } catch { /* anonymous / ordinary */ }
  return "public";
}

async function appApkInfo(env, request) {
  const app = otaApp(request);
  const info = await getJsonSetting(env,
    app === "admin" ? "apk_info_admin" : "apk_info_public", null);
  if (!info || typeof info !== "object" || Array.isArray(info)) {
    throw new ApiError(404, "apk_not_published", "No APK update is published yet.");
  }
  // Staged release (owner 2026-12-20): stage "testers" means only
  // Owner/Admin-tag testers are offered this update; ordinary users
  // keep running their installed version with no update screen until
  // the owner makes it public from the Admin app (stage "all").
  if (info.stage === "testers" && app === "public") {
    let tester = false;
    try {
      const { user } = await auth.requireUser(request, env);
      tester = Boolean(await adminTaggedRole(env, user.id))
        || await admin.isUpdateTester(env, user.id);
    } catch { tester = false; }
    if (!tester) {
      const installed = Number(new URL(request.url)
        .searchParams.get("installed")) || 0;
      return ok({ app, versionName: "", versionCode: installed,
        sha256: "", size: 0, downloadUrl: "", releaseNotes: "",
        releaseNotesUr: "",
        changelog: changelogFor("public",
          await getFeatureStates(env), app),
        changesSince: [],
        publishedAt: null, mandatory: false, stage: "testers" });
    }
  }
  // Staged for testers: authenticated testers/admins see tester
  // notes. The moment the owner makes it public (stage "all") the
  // server serves the clean public notes to everyone, tester
  // included, with no rebuild (owner 2026-12-21).
  const audience = info.stage === "testers"
    ? await notesAudience(env, request) : "public";
  const testerNotes = audience === "tester";
  return ok({
    app,
    versionName: info.versionName ? String(info.versionName) : "",
    versionCode: info.versionCode === null || info.versionCode === undefined
      || !Number.isFinite(Number(info.versionCode)) ? null : Number(info.versionCode),
    sha256: info.sha256 ? String(info.sha256) : "",
    size: Number.isFinite(Number(info.size)) ? Number(info.size) : 0,
    downloadUrl: info.downloadUrl ? String(info.downloadUrl)
      : `https://bcw-tools-pro-api.bcw786.workers.dev/api/app/apk-file?app=${app}`,
    releaseNotes: testerNotes && info.testerReleaseNotes
      ? String(info.testerReleaseNotes)
      : info.releaseNotes ? String(info.releaseNotes) : "",
    releaseNotesUr: testerNotes && info.testerReleaseNotesUr
      ? String(info.testerReleaseNotesUr)
      : info.releaseNotesUr ? String(info.releaseNotesUr) : "",
    // Cumulative pending list for the update screen: only the entries
    // this app's installed build (?installed=<vc>) has not seen yet, up
    // to the update being offered here. Per-app versionCodes differ, so
    // the app kind and target versionCode both matter; a user who
    // skipped updates sees every missed change together, once each,
    // and never the whole history or a release not offered to this app.
    // The full list stays for the Account What's new screen.
    // Public notes are composed against the live feature states:
    // parts about an Off/Hidden/Coming soon feature drop out until
    // the owner turns it On (owner 2026-12-21). Testers see all.
    changelog: changelogFor(audience,
      audience === "public" ? await getFeatureStates(env) : null,
      app),
    changesSince: changesSince(
      new URL(request.url).searchParams.get("installed"), app,
      info.versionCode, audience,
      audience === "public" ? await getFeatureStates(env) : null),
    publishedAt: info.publishedAt ? String(info.publishedAt) : null,
    mandatory: Boolean(info.mandatory),
    parts: Number(info.parts) || 0,
    partBytes: Number(info.partBytes) || 0,
    stage: info.stage === "testers" ? "testers" : "all",
  });
}

// Permanent public download link: serves ONLY the snapshot of the
// latest owner-made-public Tools Pro APK (see publicdownload.js).
// A staged Owner/Admin/Tester build can never be served here, and
// ?app=admin is ignored: this link is the public app only.
async function publicApkDownload(env) {
  const [snapshot, current] = await Promise.all([
    getJsonSetting(env, PUBLIC_DOWNLOAD_KEY, null),
    getJsonSetting(env, "apk_info_public", null),
  ]);
  const info = resolvePublicDownloadInfo(snapshot, current);
  if (!info) {
    throw new ApiError(404, "apk_not_published",
      "No public APK is available for download yet.");
  }
  return serveApkParts(env, info, "bcw-tools-pro.apk");
}

function serveApkParts(env, info, filename) {
  const totalParts = Number(info.parts);
  // Part files are numbered from info.partsStart (older builds
  // part00.txt..., the v2.12.2/v2.11.2 staged build part01.txt...).
  // The stream worker fetches part<from>.txt .. part<to-1>.txt,
  // so the offset must be carried here and in the public
  // download snapshot, or the first part is missing and the
  // download is empty/wrong.
  const start = Number(info.partsStart) || 0;
  const ranges = [];
  for (let a = 0; a < totalParts; a += 4) {
    ranges.push([start + a, start + Math.min(totalParts, a + 4)]);
  }
  let rangeIndex = 0;
  let reader = null;
  const stream = new ReadableStream({
    async pull(controller) {
      for (;;) {
        if (!reader) {
          if (rangeIndex >= ranges.length) {
            controller.close(); return;
          }
          const [from, to] = ranges[rangeIndex++];
          const url = "https://bcw-apk-stream.bcw786.workers.dev/?base="
            + encodeURIComponent(info.partsBase)
            + "&from=" + from + "&to=" + to;
          const r = env.APK_STREAM
            ? await env.APK_STREAM.fetch(url) : await fetch(url);
          if (!r.ok || !r.body) {
            controller.error(new Error("apk stream failed")); return;
          }
          reader = r.body.getReader();
        }
        const { done, value } = await reader.read();
        if (done) { reader = null; continue; }
        controller.enqueue(value);
        return;
      }
    },
  });
  const headers = {
    "content-type": "application/vnd.android.package-archive",
    "content-disposition": `attachment; filename="${filename}"`,
    "cache-control": "no-store",
  };
  if (Number(info.size) > 0) headers["content-length"] = String(info.size);
  return new Response(stream, { headers });
}

async function appApkFile(env, request) {
  const app = otaApp(request);
  // Large public APKs may be hosted as base64 text parts in the
  // public GitHub repo (info.partsBase + info.parts); fetch and
  // reassemble here so publishing needs no hundred D1 writes.
  const info = await getJsonSetting(env,
    app === "admin" ? "apk_info_admin" : "apk_info_public", null);
  if (info && info.partsBase && Number(info.parts) > 0) {
    const partParam = new URL(request.url).searchParams.get("part");
    if (partParam !== null) {
      const part = Number(partParam);
      const total = Number(info.parts);
      if (!Number.isInteger(part) || part < 0 || part >= total) {
        throw new ApiError(404, "apk_part_not_found",
          "That update part was not found.");
      }
      const partBytes = Number(info.partBytes) || 2700000;
      const remaining = Math.max(0,
        (Number(info.size) || 0) - part * partBytes);
      return serveApkParts(env, { ...info, parts: 1,
        partsStart: (Number(info.partsStart) || 0) + part,
        size: Math.min(partBytes, remaining) },
        app === "admin" ? "bcw-admin.apk" : "bcw-tools-pro.apk");
    }
    return serveApkParts(env, info,
      app === "admin" ? "bcw-admin.apk" : "bcw-tools-pro.apk");
  }
  // Large APKs (OCR libraries) are stored in chunks:
  // apk_b64_<app>_0 .. _N with apk_chunks_<app> = N. Older small
  // APKs used one apk_b64_<app> value; both still work.
  let b64 = null;
  const chunks = Number(await getSetting(env, `apk_chunks_${app}`, 0)) || 0;
  if (chunks > 0) {
    const parts = [];
    for (let i = 0; i < chunks; i++) {
      const part = await getSetting(env, `apk_b64_${app}_${i}`, null);
      if (!part) throw new ApiError(500, "apk_corrupt",
        "The published APK could not be read. Please try again later.");
      parts.push(part);
    }
    b64 = parts.join("");
  } else {
    b64 = await getSetting(env,
      app === "admin" ? "apk_b64_admin" : "apk_b64_public", null);
  }
  if (!b64) throw new ApiError(404, "apk_not_published", "No APK update is published yet.");
  let bytes;
  try {
    const bin = atob(String(b64).replace(/\s+/g, ""));
    bytes = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  } catch {
    throw new ApiError(500, "apk_corrupt", "The published APK could not be read. Please try again later.");
  }
  return new Response(bytes, {
    headers: {
      "content-type": "application/vnd.android.package-archive",
      "content-length": String(bytes.length),
      "content-disposition":
        `attachment; filename="${app === "admin" ? "bcw-admin.apk" : "bcw-tools-pro.apk"}"`,
    },
  });
}


// One-time staged-update notification trigger: the publish step
// stores only the SHA-256 of a random one-time code in settings;
// presenting the code notifies Owner/Admin/Testers (public app)
// and the Admin team (Admin app) once, then the code is deleted.
// Ordinary members are never notified of a staged update here.
async function notifyStaged(env, request) {
  const code = request.headers.get("x-bcw-stage-code") || "";
  const stored = await getSetting(env, "stage_notify_code_sha256", null);
  if (!code || !stored) {
    throw new ApiError(403, "stage_notify_denied", "Not allowed.");
  }
  const digest = await crypto.subtle.digest("SHA-256",
    new TextEncoder().encode(code));
  const hex = [...new Uint8Array(digest)]
    .map((b) => b.toString(16).padStart(2, "0")).join("");
  if (hex !== String(stored)) {
    throw new ApiError(403, "stage_notify_denied", "Not allowed.");
  }
  await setSetting(env, "stage_notify_code_sha256", "");
  const pub = await getJsonSetting(env, "apk_info_public", null) || {};
  const adm = await getJsonSetting(env, "apk_info_admin", null) || {};
  let testers = null;
  if (pub.stage === "testers") {
    testers = await admin.notifyAllTesters(env, pub);
  }
  let adminPush = null;
  if (adm.stage === "testers") {
    adminPush = await admin.notifyAdminUpdate(env, adm);
  }
  return ok({ testers, adminPush });
}

// Public changelog: full version history, newest first, for the
// Account What's new screen. ?app=public|admin&installed=<vc> also
// returns changesSince: only the entries that app's installed build
// has not seen yet (per-app versionCodes, see changelog.js).
async function appChangelog(request, env) {
  const params = new URL(request.url).searchParams;
  const app = otaApp(request);
  const audience = await notesAudience(env, request);
  const states = audience === "public"
    ? await getFeatureStates(env) : null;
  const list = changelogFor(audience, states, app);
  return ok({
    app,
    changelog: list,
    changesSince: changesSince(params.get("installed"), app,
      undefined, audience, states),
    latest: list[0] || null,
  });
}

// ---------- Router ----------

const routes = [
  ["GET", /^\/api\/health$/, () => ok({ service: "bcw-tools-pro-api", time: nowIso() })],
  ["GET", /^\/api\/settings$/, (req, env) => publicSettings(env, req)],

  ["POST", /^\/api\/auth\/register$/, auth.register],
  ["POST", /^\/api\/auth\/verify$/, (req, env, url, m, ctx) => auth.verify(req, env, ctx)],
  ["POST", /^\/api\/auth\/resend$/, auth.resend],
  ["POST", /^\/api\/auth\/login$/, auth.login],
  ["POST", /^\/api\/auth\/forgot$/, auth.forgot],
  ["POST", /^\/api\/auth\/reset$/, auth.reset],
  ["POST", /^\/api\/auth\/password-help$/, (req, env, url, m, ctx) => passwordhelp.requestPasswordHelp(req, env, ctx)],
  ["POST", /^\/api\/auth\/temp-set-password$/, passwordhelp.setPasswordAfterTemp],
  ["GET", /^\/api\/admin\/password-help$/, passwordhelp.adminPasswordHelpList],
  ["POST", /^\/api\/admin\/password-help\/([^/]+)\/approve$/, (req, env, url, m, ctx) => passwordhelp.adminPasswordHelpApprove(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/admin\/password-help\/([^/]+)\/reject$/, (req, env, url, m) => passwordhelp.adminPasswordHelpReject(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/auth\/logout$/, auth.logout],
  ["GET", /^\/api\/me$/, auth.me],
  ["POST", /^\/api\/me\/city$/, auth.updateCity],
  ["POST", /^\/api\/me\/gender$/, auth.updateGender],
  ["GET", /^\/api\/me\/email-change$/, accounts.myEmailChange],
  ["POST", /^\/api\/me\/email-change$/, (req, env, url, m, ctx) => accounts.requestEmailChange(req, env, ctx)],
  ["POST", /^\/api\/me\/email-change\/verify$/, accounts.verifyEmailChange],
  ["POST", /^\/api\/me\/email-change\/resend$/, accounts.resendEmailChangeCode],
  ["POST", /^\/api\/me\/email-change\/cancel$/, accounts.cancelEmailChange],
  ["POST", /^\/api\/me\/delete-account$/, accounts.deleteMyAccount],
  ["GET", /^\/api\/admin\/email-changes$/, accounts.adminEmailChangeList],
  ["POST", /^\/api\/admin\/email-changes\/([^/]+)\/approve$/, (req, env, url, m, ctx) => accounts.adminEmailChangeApprove(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/admin\/email-changes\/([^/]+)\/reject$/, (req, env, url, m, ctx) => accounts.adminEmailChangeReject(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/visits$/, auth.recordVisit],

  ["GET", /^\/api\/admin\/setup-status$/, admin.adminSetupStatus],
  ["GET", /^\/api\/admin\/setup$/, admin.adminSetupStatus],
  ["POST", /^\/api\/admin\/setup$/, admin.adminSetup],
  ["POST", /^\/api\/admin\/login$/, admin.adminLogin],
  ["POST", /^\/api\/admin\/recover$/, admin.adminRecover],
  ["POST", /^\/api\/admin\/reset-password$/, admin.adminRecover],
  ["POST", /^\/api\/admin\/recovery-key$/, admin.adminSetRecoveryKey],
  ["POST", /^\/api\/admin\/change-password$/, admin.adminChangePassword],
  ["GET", /^\/api\/admin\/me$/, admin.adminMe],
  ["GET", /^\/api\/admin\/activity-log$/, (req, env, url) => admin.adminActivityLog(req, env, url)],
  ["POST", /^\/api\/admin\/activity-log\/clear$/, admin.adminClearActivityLog],
  ["GET", /^\/api\/admin\/admins$/, admin.adminListAdmins],
  ["POST", /^\/api\/admin\/admins$/, admin.adminAddAdmin],
  ["POST", /^\/api\/admin\/admins\/([^/]+)\/reset-password$/, (req, env, url, m) => admin.adminResetAdminPassword(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/admins\/([^/]+)\/disable$/, (req, env, url, m) => admin.adminDisableAdmin(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/admins\/([^/]+)\/enable$/, (req, env, url, m) => admin.adminEnableAdmin(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/admins\/([^/]+)\/role$/, (req, env, url, m) => admin.adminSetAdminRole(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/admins\/([^/]+)\/permissions$/, (req, env, url, m) => admin.adminSetAdminPermissions(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/admins\/([^/]+)\/remove$/, (req, env, url, m) => admin.adminRemoveAdmin(req, env, decodeURIComponent(m[1]))],
  ["GET", /^\/api\/admin\/admins\/([^/]+)\/identity-candidates$/, (req, env, url, m) => admin.adminIdentityCandidates(req, env, decodeURIComponent(m[1]), url)],
  ["POST", /^\/api\/admin\/admins\/([^/]+)\/link-identity$/, (req, env, url, m) => admin.adminLinkIdentity(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/admins\/([^/]+)\/admin-tag$/, (req, env, url, m) => admin.adminSetAdminTag(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/admins\/([^/]+)\/unlink-identity$/, (req, env, url, m) => admin.adminUnlinkIdentity(req, env, decodeURIComponent(m[1]))],
  ["DELETE", /^\/api\/admin\/admins\/([^/]+)$/, (req, env, url, m) => admin.adminRemoveAdmin(req, env, decodeURIComponent(m[1]))],
  ["GET", /^\/api\/admin\/development$/, development.developmentList],
  ["POST", /^\/api\/admin\/development$/, development.developmentCreate],
  ["GET", /^\/api\/admin\/development\/([^/]+)$/, (req, env, url, m) => development.developmentDetail(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/development\/([^/]+)\/files$/, (req, env, url, m) => development.developmentUploadFile(req, env, decodeURIComponent(m[1]), url)],
  ["POST", /^\/api\/admin\/development\/([^/]+)\/submit$/, (req, env, url, m, ctx) => development.developmentSubmit(req, env, decodeURIComponent(m[1]), ctx)],
  ["GET", /^\/api\/admin\/development\/([^/]+)\/files\/([^/]+)\/preview$/, (req, env, url, m) => development.developmentPreview(req, env, decodeURIComponent(m[1]), decodeURIComponent(m[2]))],
  ["GET", /^\/api\/admin\/development\/([^/]+)\/files\/([^/]+)\/download$/, (req, env, url, m) => development.developmentDownload(req, env, decodeURIComponent(m[1]), decodeURIComponent(m[2]))],
  ["POST", /^\/api\/admin\/development\/([^/]+)\/approve$/, (req, env, url, m) => development.developmentApprove(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/development\/([^/]+)\/reject$/, (req, env, url, m) => development.developmentReject(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/development\/([^/]+)\/delete$/, (req, env, url, m) => development.developmentDelete(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/development\/tool-session$/, devtool.devToolSession],
  ["GET", /^\/dev-tool$/, () => devtool.devToolPage()],
  ["POST", /^\/api\/dev-tool\/exchange$/, devtool.devToolExchange],
  ["POST", /^\/api\/dev-tool\/logout$/, devtool.devToolLogout],
  ["GET", /^\/api\/dev-tool\/projects$/, devtool.devToolProjects],
  ["POST", /^\/api\/dev-tool\/projects$/, devtool.devToolCreateProject],
  ["GET", /^\/api\/dev-tool\/projects\/([^/]+)$/, (req, env, url, m) => devtool.devToolProject(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/dev-tool\/projects\/([^/]+)\/delete$/, (req, env, url, m) => devtool.devToolDeleteProject(req, env, decodeURIComponent(m[1]))],
  ["GET", /^\/api\/dev-tool\/projects\/([^/]+)\/file$/, (req, env, url, m) => devtool.devToolGetFile(req, env, decodeURIComponent(m[1]), url)],
  ["PUT", /^\/api\/dev-tool\/projects\/([^/]+)\/file$/, (req, env, url, m) => devtool.devToolSaveFile(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/dev-tool\/projects\/([^/]+)\/rename$/, (req, env, url, m) => devtool.devToolRenameFile(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/dev-tool\/projects\/([^/]+)\/delete-file$/, (req, env, url, m) => devtool.devToolDeleteFile(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/dev-tool\/projects\/([^/]+)\/submit$/, (req, env, url, m, ctx) => devtool.devToolSubmit(req, env, decodeURIComponent(m[1]), ctx)],
  ["GET", /^\/api\/admin\/stats$/, admin.adminStats],
  ["GET", /^\/api\/admin\/users$/, (req, env, url) => admin.adminUsers(req, env, url)],
  ["GET", /^\/api\/admin\/member-categories$/, admin.adminMemberCategories],
  ["GET", /^\/api\/admin\/users\/([^/]+)$/, (req, env, url, m) => admin.adminUserDetail(req, env, decodeURIComponent(m[1]))],
  ["GET", /^\/api\/admin\/users\/([^/]+)\/member-permissions$/, (req, env, url, m) => admin.adminGetMemberPermissions(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/users\/([^/]+)\/member-permissions$/, (req, env, url, m) => admin.adminSetMemberPermissions(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/users\/([^/]+)\/approve$/, (req, env, url, m, ctx) => admin.adminApprove(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/admin\/users\/([^/]+)\/block$/, (req, env, url, m) => admin.adminBlock(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/users\/([^/]+)\/unblock$/, (req, env, url, m) => admin.adminUnblock(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/users\/([^/]+)\/delete$/, (req, env, url, m) => accounts.adminDeleteUser(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/users\/([^/]+)\/mark-email-verified$/, (req, env, url, m, ctx) => admin.adminMarkEmailVerified(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/admin\/users\/([^/]+)\/approval-block$/, (req, env, url, m) => admin.adminSetApprovalBlock(req, env, decodeURIComponent(m[1]))],
  ["GET", /^\/api\/admin\/visits$/, (req, env, url) => admin.adminVisits(req, env, url)],
  ["GET", /^\/api\/admin\/settings$/, admin.adminGetSettings],
  ["POST", /^\/api\/admin\/settings$/,
    (req, env, url, m, ctx) => admin.adminSetSettings(req, env, ctx)],
  ["PUT", /^\/api\/admin\/settings$/,
    (req, env, url, m, ctx) => admin.adminSetSettings(req, env, ctx)],
  ["POST", /^\/api\/admin\/test-email$/, admin.adminTestEmail],
  ["POST", /^\/api\/admin\/settings\/test-email$/, admin.adminTestEmail],
  ["GET", /^\/api\/admin\/email-diagnostics$/, admin.adminEmailDiagnostics],
  ["GET", /^\/api\/admin\/email-settings$/, admin.adminGetEmailSettings],
  ["POST", /^\/api\/admin\/email-settings$/, admin.adminSaveEmailSettings],
  ["PUT", /^\/api\/admin\/email-settings$/, admin.adminSaveEmailSettings],
  // YouTube Connect setup (Owner only): Web client ID + encrypted
  // client secret + Testing/Production mode. No tester list is
  // managed here; Google test users remain Owner action in Google
  // Cloud Console.
  ["GET", /^\/api\/admin\/youtube-settings$/, youtube.adminGetYouTubeSettings],
  ["POST", /^\/api\/admin\/youtube-settings$/, youtube.adminSaveYouTubeSettings],
  ["PUT", /^\/api\/admin\/youtube-settings$/, youtube.adminSaveYouTubeSettings],
  ["POST", /^\/api\/admin\/app\/version$/, (req, env, url, m, ctx) => admin.adminSetAppVersion(req, env, ctx)],
  ["GET", /^\/api\/admin\/update-stage$/, admin.adminGetUpdateStage],
  ["POST", /^\/api\/admin\/update-stage$/, (req, env, url, m, ctx) => admin.adminSetUpdateStage(req, env, ctx)],
  ["GET", /^\/api\/admin\/update-testers$/, (req, env, url) => admin.adminListTesters(req, env, url)],
  ["POST", /^\/api\/admin\/update-testers$/, admin.adminSetTester],

  ["GET", /^\/api\/chat\/public$/, (req, env, url) => chat.publicChatList(req, env, url)],
  ["POST", /^\/api\/chat\/seen$/, chat.chatSeen],
  ["POST", /^\/api\/admin\/chat\/seen$/, chat.adminChatSeen],
  ["POST", /^\/api\/chat\/public$/, (req, env, url, m, ctx) => chat.publicChatSend(req, env, ctx)],
  ["POST", /^\/api\/chat\/public\/voice$/, (req, env, url, m, ctx) => chat.publicChatVoiceSend(req, env, ctx)],
  ["POST", /^\/api\/chat\/public\/attach$/, (req, env, url, m, ctx) => chat.publicChatAttachSend(req, env, ctx)],
  ["GET", /^\/api\/chat\/public\/messages\/([^/]+)\/attachment$/, (req, env, url, m) => chat.publicChatAttachDownload(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/chat\/public\/poll$/, (req, env, url, m, ctx) => chat.publicChatPollSend(req, env, ctx)],
  ["GET", /^\/api\/users\/online$/, chat.onlineMembersList],
  ["GET", /^\/api\/admin\/users\/online$/, chat.adminOnlineMembersList],
  ["GET", /^\/api\/chat\/public\/search$/, (req, env, url) => chat.publicChatSearch(req, env, url)],
  ["GET", /^\/api\/chat\/public\/polls$/, polls.publicPollsList],
  ["GET", /^\/api\/polls\/([^/]+)$/, (req, env, url, m, ctx) => polls.pollDetail(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/polls\/([^/]+)\/vote$/, (req, env, url, m, ctx) => polls.pollVote(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/polls\/([^/]+)\/close$/, (req, env, url, m, ctx) => polls.pollClose(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/polls\/([^/]+)\/delete$/, (req, env, url, m) => polls.pollDelete(req, env, decodeURIComponent(m[1]))],
  ["GET", /^\/api\/chat\/public\/messages\/([^/]+)\/audio$/, (req, env, url, m) => chat.publicChatVoiceAudio(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/chat\/public\/([^/]+)\/report$/, (req, env, url, m, ctx) => chat.publicChatReport(req, env, decodeURIComponent(m[1]), ctx)],
  ["GET", /^\/api\/chat\/admin-thread$/, (req, env, url) => chat.adminThreadList(req, env, url)],
  ["GET", /^\/api\/chat\/admin-thread\/search$/, (req, env, url) => chat.adminThreadSearch(req, env, url)],
  ["POST", /^\/api\/chat\/admin-thread$/, (req, env, url, m, ctx) => chat.adminThreadSend(req, env, ctx)],
  ["POST", /^\/api\/chat\/admin-thread\/voice$/, (req, env, url, m, ctx) => chat.adminThreadVoiceSend(req, env, ctx)],
  ["POST", /^\/api\/chat\/admin-thread\/attach$/, (req, env, url, m, ctx) => chat.adminThreadAttachSend(req, env, ctx)],
  ["GET", /^\/api\/chat\/admin-thread\/messages\/([^/]+)\/attachment$/, (req, env, url, m) => chat.adminThreadAttachDownload(req, env, decodeURIComponent(m[1]))],
  ["GET", /^\/api\/chat\/admin-thread\/messages\/([^/]+)\/audio$/, (req, env, url, m) => chat.adminThreadVoiceAudio(req, env, decodeURIComponent(m[1]))],
  ["GET", /^\/api\/chat\/summary$/, chat.chatSummary],
  ["POST", /^\/api\/chat\/admin-thread\/messages\/([^/]+)\/receipt$/, (req, env, url, m) => chat.adminThreadReceipt(req, env, decodeURIComponent(m[1]))],
  // Personal 1-to-1 messages (friend request mandatory).
  ["GET", /^\/api\/personal\/inbox$/, personal.personalInbox],
  ["GET", /^\/api\/personal\/inbox\/search$/, (req, env, url) => personal.personalInboxSearch(req, env, url)],
  ["GET", /^\/api\/personal\/members$/, (req, env, url) => personal.personalMembers(req, env, url)],
  ["GET", /^\/api\/personal\/friends$/, personal.personalFriends],
  ["GET", /^\/api\/personal\/search$/, (req, env, url) => personal.personalSearch(req, env, url)],
  ["GET", /^\/api\/personal\/settings$/, personal.personalSettings],
  ["POST", /^\/api\/personal\/settings$/, personal.personalSettings],
  ["GET", /^\/api\/personal\/relationship\/([^/]+)$/, (req, env, url, m) => personal.personalRelationship(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/personal\/friends\/([^/]+)\/request$/, (req, env, url, m, ctx) => personal.personalSendRequest(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/personal\/friends\/([^/]+)\/accept$/, (req, env, url, m, ctx) => personal.personalAcceptRequest(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/personal\/friends\/([^/]+)\/decline$/, (req, env, url, m) => personal.personalDeclineRequest(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/personal\/friends\/([^/]+)\/cancel$/, (req, env, url, m) => personal.personalCancelRequest(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/personal\/friends\/([^/]+)\/unfriend$/, (req, env, url, m) => personal.personalUnfriend(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/personal\/block\/([^/]+)$/, (req, env, url, m) => personal.personalBlock(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/personal\/unblock\/([^/]+)$/, (req, env, url, m) => personal.personalUnblock(req, env, decodeURIComponent(m[1]))],
  ["GET", /^\/api\/personal\/conversations\/([^/]+)$/, (req, env, url, m) => personal.personalMessages(req, env, decodeURIComponent(m[1]), url)],
  ["POST", /^\/api\/personal\/conversations\/([^/]+)\/seen$/, (req, env, url, m) => personal.personalSeen(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/personal\/conversations\/([^/]+)\/messages$/, (req, env, url, m, ctx) => personal.personalSendText(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/personal\/conversations\/([^/]+)\/voice$/, (req, env, url, m, ctx) => personal.personalSendVoice(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/personal\/conversations\/([^/]+)\/attach$/, (req, env, url, m, ctx) => personal.personalSendAttach(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/personal\/conversations\/([^/]+)\/clear-for-me$/, (req, env, url, m) => personal.personalClearForMe(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/personal\/conversations\/([^/]+)\/mute$/, (req, env, url, m) => personal.personalMute(req, env, decodeURIComponent(m[1]))],
  ["GET", /^\/api\/personal\/messages\/([^/]+)\/audio$/, (req, env, url, m) => personal.personalVoiceAudio(req, env, decodeURIComponent(m[1]))],
  ["GET", /^\/api\/personal\/messages\/([^/]+)\/attachment$/, (req, env, url, m) => personal.personalAttachDownload(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/personal\/messages\/([^/]+)\/delete-for-me$/, (req, env, url, m) => personal.personalDeleteForMe(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/personal\/messages\/([^/]+)\/delete-for-everyone$/, (req, env, url, m, ctx) => personal.personalDeleteForEveryone(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/personal\/messages\/([^/]+)\/report$/, (req, env, url, m, ctx) => personal.personalReport(req, env, decodeURIComponent(m[1]), ctx)],

  ["POST", /^\/api\/chat\/public\/([^/]+)\/receipt$/, (req, env, url, m) => chat.publicChatReceipt(req, env, decodeURIComponent(m[1]))],
  ["GET", /^\/api\/chat\/public\/([^/]+)\/info$/, (req, env, url, m) => chat.publicChatMessageInfo(req, env, decodeURIComponent(m[1]))],

  // Presence + push (notifications.js / push.js / presence.js).
  // Member tokens are public-app only, admin tokens admin-app only
  // (taken from the session). Broadcast is owner-only.
  ["GET", /^\/api\/push\/config$/, notifications.pushConfig],
  ["POST", /^\/api\/push\/register$/, notifications.userPushRegister],
  ["POST", /^\/api\/push\/unregister$/, notifications.userPushUnregister],
  ["GET", /^\/api\/push\/preferences$/, notifications.userPushPreferences],
  ["POST", /^\/api\/push\/preferences$/, notifications.userPushPreferences],
  ["PUT", /^\/api\/push\/preferences$/, notifications.userPushPreferences],
  ["GET", /^\/api\/push\/status$/, notifications.userPushStatus],
  ["POST", /^\/api\/push\/status$/, notifications.userPushStatus],
  ["POST", /^\/api\/me\/presence$/, notifications.userSetPresence],
  ["POST", /^\/api\/presence$/, (req, env, url, m, ctx) => notifications.userPresenceState(req, env, ctx)],
  ["POST", /^\/api\/admin\/presence$/, (req, env, url, m, ctx) => notifications.adminPresenceState(req, env, ctx)],
  ["PUT", /^\/api\/me\/presence$/, notifications.userSetPresence],
  ["POST", /^\/api\/admin\/push\/register$/, notifications.adminPushRegister],
  ["POST", /^\/api\/admin\/push\/unregister$/, notifications.adminPushUnregister],
  ["GET", /^\/api\/admin\/push\/preferences$/, notifications.adminPushPreferences],
  ["POST", /^\/api\/admin\/push\/preferences$/, notifications.adminPushPreferences],
  ["PUT", /^\/api\/admin\/push\/preferences$/, notifications.adminPushPreferences],
  ["GET", /^\/api\/admin\/push\/status$/, notifications.adminPushStatus],
  ["POST", /^\/api\/admin\/push\/status$/, notifications.adminPushStatus],
  ["POST", /^\/api\/admin\/me\/presence$/, notifications.adminSetPresence],
  ["PUT", /^\/api\/admin\/me\/presence$/, notifications.adminSetPresence],
  ["POST", /^\/api\/admin\/push\/broadcast-update$/, (req, env, url, m, ctx) => notifications.adminBroadcastUpdate(req, env, ctx)],
  ["GET", /^\/api\/me\/profile$/, profile.myProfile],
  ["PUT", /^\/api\/me\/profile$/, (req, env, url, m, ctx) => profile.saveMyProfile(req, env, ctx)],
  ["POST", /^\/api\/me\/profile$/, (req, env, url, m, ctx) => profile.saveMyProfile(req, env, ctx)],
  ["GET", /^\/api\/users\/([^/]+)\/profile$/, (req, env, url, m) => profile.memberProfile(req, env, decodeURIComponent(m[1]))],
  ["GET", /^\/api\/me\/name-change$/, namechange.myNameChange],
  ["POST", /^\/api\/me\/name-change$/, (req, env, url, m, ctx) => namechange.requestNameChange(req, env, ctx)],
  ["GET", /^\/api\/admin\/profile-approvals$/, profile.adminProfileApprovals],
  ["POST", /^\/api\/admin\/profile-approvals\/([^/]+)\/approve$/, (req, env, url, m, ctx) => profile.adminApproveProfileApproval(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/admin\/profile-approvals\/([^/]+)\/reject$/, (req, env, url, m, ctx) => profile.adminRejectProfileApproval(req, env, decodeURIComponent(m[1]), ctx)],
  ["GET", /^\/api\/admin\/name-changes$/, namechange.adminNameChanges],
  ["POST", /^\/api\/admin\/name-changes\/([^/]+)\/approve$/, (req, env, url, m, ctx) => namechange.adminApproveNameChange(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/admin\/name-changes\/([^/]+)\/reject$/, (req, env, url, m, ctx) => namechange.adminRejectNameChange(req, env, decodeURIComponent(m[1]), ctx)],
  ["GET", /^\/api\/admin\/chat\/threads$/, chat.adminChatThreads],
  ["GET", /^\/api\/admin\/reports$/, chat.adminReports],
  ["POST", /^\/api\/admin\/reports\/([^/]+)\/([^/]+)\/(seen|resolve|dismiss|warn|delete-message|mute|suspend|ban)$/, (req, env, url, m, ctx) => chat.adminReportAction(req, env, decodeURIComponent(m[1]), decodeURIComponent(m[2]), m[3], ctx)],
  ["GET", /^\/api\/admin\/reports\/([^/]+)\/([^/]+)\/media$/, (req, env, url, m) => chat.adminReportMedia(req, env, decodeURIComponent(m[1]), decodeURIComponent(m[2]))],
  ["POST", /^\/api\/admin\/reports\/clear-resolved$/, (req, env) => chat.adminReportsClearResolved(req, env)],
  ["POST", /^\/api\/admin\/reports\/([^/]+)\/([^/]+)\/delete$/, (req, env, url, m) => chat.adminReportDelete(req, env, decodeURIComponent(m[1]), decodeURIComponent(m[2]))],
  ["GET", /^\/api\/admin\/chat\/threads\/([^/]+)$/, (req, env, url, m, ctx) => chat.adminChatThread(req, env, url, decodeURIComponent(m[1]), ctx)],
  ["GET", /^\/api\/admin\/chat\/threads\/([^/]+)\/search$/, (req, env, url, m) => chat.adminChatThreadSearch(req, env, url, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/chat\/threads\/([^/]+)\/reply$/, (req, env, url, m, ctx) => chat.adminChatReply(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/admin\/chat\/threads\/([^/]+)\/voice$/, (req, env, url, m, ctx) => chat.adminChatVoiceReply(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/admin\/chat\/threads\/([^/]+)\/attach$/, (req, env, url, m, ctx) => chat.adminChatAttachReply(req, env, decodeURIComponent(m[1]), ctx)],
  ["GET", /^\/api\/admin\/chat\/threads\/([^/]+)\/messages\/([^/]+)\/attachment$/, (req, env, url, m) => chat.adminChatAttachDownload(req, env, decodeURIComponent(m[1]), decodeURIComponent(m[2]))],
  ["GET", /^\/api\/admin\/chat\/threads\/([^/]+)\/messages\/([^/]+)\/audio$/, (req, env, url, m) => chat.adminChatVoiceAudio(req, env, decodeURIComponent(m[1]), decodeURIComponent(m[2]))],
  ["POST", /^\/api\/admin\/chat\/threads\/([^/]+)\/messages\/([^/]+)\/delete$/, (req, env, url, m, ctx) => chat.adminChatDeleteThreadMessage(req, env, decodeURIComponent(m[1]), decodeURIComponent(m[2]), ctx)],
  ["GET", /^\/api\/admin\/chat\/public$/, (req, env, url) => chat.adminPublicChatList(req, env, url)],
  ["GET", /^\/api\/admin\/chat\/public\/messages\/([^/]+)\/audio$/, (req, env, url, m) => chat.adminPublicChatVoiceAudio(req, env, decodeURIComponent(m[1]))],
  ["GET", /^\/api\/admin\/chat\/public\/messages\/([^/]+)\/attachment$/, (req, env, url, m) => chat.adminPublicChatAttachDownload(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/chat\/public\/([^/]+)\/delete$/, (req, env, url, m, ctx) => chat.adminDeletePublicMessage(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/admin\/chat\/public\/clear$/, (req, env, url, m, ctx) => chat.adminClearPublicChat(req, env, ctx)],
  ["POST", /^\/api\/admin\/chat\/threads\/([^/]+)\/clear$/, (req, env, url, m, ctx) => chat.adminClearThread(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/admin\/chat\/threads-clear-all$/, (req, env, url, m, ctx) => chat.adminClearAllThreads(req, env, ctx)],
  ["GET", /^\/api\/admin\/chat\/feed$/, (req, env, url, m, ctx) => chat.adminChatFeed(req, env, url, ctx)],
  ["POST", /^\/api\/admin\/chat\/feed\/send$/, (req, env, url, m, ctx) => chat.adminChatBroadcast(req, env, ctx)],
  ["POST", /^\/api\/admin\/chat\/feed\/voice$/, (req, env, url, m, ctx) => chat.adminChatBroadcastVoice(req, env, ctx)],
  ["POST", /^\/api\/admin\/chat\/feed\/attach$/, (req, env, url, m, ctx) => chat.adminChatBroadcastAttach(req, env, ctx)],
  ["GET", /^\/api\/admin\/chat\/feed\/([^/]+)\/info$/, (req, env, url, m) => chat.adminBroadcastMessageInfo(req, env, decodeURIComponent(m[1]))],
  ["GET", /^\/api\/admin\/chat\/broadcast\/([^/]+)\/info$/, (req, env, url, m) => chat.adminBroadcastMessageInfo(req, env, decodeURIComponent(m[1]))],
  ["GET", /^\/api\/admin\/personal\/storage$/, personal.adminPersonalStorage],
  ["POST", /^\/api\/admin\/personal\/clear-all$/, (req, env, url, m, ctx) => personal.adminClearAllPersonal(req, env, ctx)],
  ["POST", /^\/api\/admin\/chat\/public\/clear-for-users$/, (req, env, url, m, ctx) => chat.adminClearPublicChatForUsers(req, env, ctx)],
  ["POST", /^\/api\/admin\/chat\/threads-delete-all$/, (req, env, url, m, ctx) => chat.adminDeleteAllThreads(req, env, ctx)],
  ["POST", /^\/api\/admin\/chat\/public\/send$/, (req, env, url, m, ctx) => chat.adminPublicChatSend(req, env, ctx)],
  ["GET", /^\/api\/admin\/chat\/public\/search$/, chat.adminPublicChatSearch],
  ["POST", /^\/api\/admin\/chat\/public\/attach$/, (req, env, url, m, ctx) => chat.adminPublicChatAttachSend(req, env, ctx)],
  ["POST", /^\/api\/admin\/chat\/public\/voice$/, (req, env, url, m, ctx) => chat.adminPublicChatVoiceSend(req, env, ctx)],
  ["POST", /^\/api\/admin\/chat\/public\/poll$/, (req, env, url, m, ctx) => chat.adminPublicChatPollSend(req, env, ctx)],
  ["GET", /^\/api\/admin\/chat\/public\/polls$/, chat.adminPublicPollsList],
  ["GET", /^\/api\/admin\/polls\/([^/]+)$/, (req, env, url, m, ctx) => chat.adminPollDetail(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/admin\/polls\/([^/]+)\/vote$/, (req, env, url, m, ctx) => chat.adminPollVote(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/admin\/polls\/([^/]+)\/close$/, (req, env, url, m, ctx) => chat.adminPollClose(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/admin\/polls\/([^/]+)\/delete$/, (req, env, url, m) => chat.adminPollDelete(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/polls\/([^/]+)\/pin$/, (req, env, url, m) => chat.adminPollPin(req, env, decodeURIComponent(m[1]), true)],
  ["POST", /^\/api\/admin\/polls\/([^/]+)\/unpin$/, (req, env, url, m) => chat.adminPollPin(req, env, decodeURIComponent(m[1]), false)],
  ["POST", /^\/api\/admin\/chat\/users\/([^/]+)\/mute$/, (req, env, url, m) => chat.adminSetMute(req, env, decodeURIComponent(m[1]), true)],
  ["POST", /^\/api\/admin\/chat\/users\/([^/]+)\/unmute$/, (req, env, url, m) => chat.adminSetMute(req, env, decodeURIComponent(m[1]), false)],
  ["POST", /^\/api\/admin\/chat\/users\/([^/]+)\/thread-block$/, (req, env, url, m) => chat.adminSetAdminThreadBlock(req, env, decodeURIComponent(m[1]), true)],
  ["POST", /^\/api\/admin\/chat\/users\/([^/]+)\/thread-unblock$/, (req, env, url, m) => chat.adminSetAdminThreadBlock(req, env, decodeURIComponent(m[1]), false)],

  ["GET", /^\/api\/community$/, (req, env, url) => community.listCommunity(req, env, url)],
  ["POST", /^\/api\/community$/, (req, env, url, m, ctx) => community.submitCommunity(req, env, ctx)],
  ["GET", /^\/api\/me\/community$/, community.myCommunity],
  ["GET", /^\/api\/admin\/community$/, (req, env, url) => community.adminListCommunity(req, env, url)],
  ["POST", /^\/api\/admin\/community\/([^/]+)\/approve$/, (req, env, url, m, ctx) => community.adminApproveCommunity(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/admin\/community\/([^/]+)\/reject$/, (req, env, url, m, ctx) => community.adminRejectCommunity(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/admin\/community\/([^/]+)\/remove$/, (req, env, url, m, ctx) => community.adminRemoveCommunity(req, env, decodeURIComponent(m[1]), ctx)],
  ["PATCH", /^\/api\/admin\/community\/([^/]+)\/members$/, (req, env, url, m) => community.adminSetCommunityMembers(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/community\/([^/]+)\/members$/, (req, env, url, m) => community.adminSetCommunityMembers(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/community\/([^/]+)\/recheck$/, (req, env, url, m) => community.adminRecheckCommunity(req, env, decodeURIComponent(m[1]))],

  // Live Voice Room (voiceroom.js): polling state/presence/seats,
  // room chat + reports, SDP proxy to the media provider, and the
  // Admin room section behind the five voiceRoom* rights.
  ["GET", /^\/api\/voice-room\/state$/, voiceroom.voiceRoomState],
  ["POST", /^\/api\/voice-room\/rooms$/, voiceroom.voiceRoomCreateRoom],
  ["GET", /^\/api\/voice-room\/rooms\/mine$/, voiceroom.voiceRoomMyRooms],
  ["GET", /^\/api\/voice-room\/rooms$/, voiceroom.voiceRoomAllRooms],
  ["POST", /^\/api\/voice-room\/recording$/, voiceroom.voiceRoomRecording],
  ["POST", /^\/api\/voice-room\/end$/, voiceroom.voiceRoomEndRoom],
  ["POST", /^\/api\/voice-room\/rooms\/([^/]+)\/end$/, (req, env, url, m) => voiceroom.voiceRoomEndCreatedRoom(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/voice-room\/rooms\/([^/]+)\/join$/, (req, env, url, m) => voiceroom.voiceRoomJoinCreatedRoom(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/voice-room\/host\/transfer$/, voiceroom.voiceRoomTransferHost],
  ["POST", /^\/api\/voice-room\/join$/, voiceroom.voiceRoomJoin],
  ["POST", /^\/api\/voice-room\/leave$/, voiceroom.voiceRoomLeave],
  ["POST", /^\/api\/voice-room\/heartbeat$/, voiceroom.voiceRoomHeartbeat],
  ["POST", /^\/api\/voice-room\/seat\/claim$/, voiceroom.voiceRoomSeatClaim],
  ["GET", /^\/api\/voice-room\/mic-requests$/, voiceroom.voiceRoomMicRequests],
  ["POST", /^\/api\/voice-room\/mic-requests\/([^/]+)\/decide$/, (req, env, url, m) => voiceroom.voiceRoomMicRequestDecide(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/voice-room\/seat\/release$/, voiceroom.voiceRoomSeatRelease],
  ["POST", /^\/api\/voice-room\/hand$/, voiceroom.voiceRoomHand],
  ["GET", /^\/api\/voice-room\/chat$/, (req, env, url) => voiceroom.voiceRoomChatList(req, env, url)],
  ["POST", /^\/api\/voice-room\/chat$/, voiceroom.voiceRoomChatSend],
  ["POST", /^\/api\/voice-room\/chat\/attach$/, voiceroom.voiceRoomChatAttachSend],
  ["POST", /^\/api\/voice-room\/chat\/voice$/, voiceroom.voiceRoomChatVoiceSend],
  ["GET", /^\/api\/voice-room\/chat\/([^/]+)\/attachment$/, (req, env, url, m) => voiceroom.voiceRoomChatAttachDownload(req, env, decodeURIComponent(m[1]))],
  ["GET", /^\/api\/voice-room\/chat\/([^/]+)\/audio$/, (req, env, url, m) => voiceroom.voiceRoomChatAudio(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/voice-room\/chat\/([^/]+)\/delete$/, (req, env, url, m) => voiceroom.voiceRoomChatDelete(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/voice-room\/chat\/([^/]+)\/report$/, (req, env, url, m, ctx) => voiceroom.voiceRoomReport(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/voice-room\/report$/, (req, env, url, m, ctx) => voiceroom.voiceRoomReport(req, env, null, ctx)],
  ["POST", /^\/api\/voice-room\/event-requests$/, (req, env, url, m, ctx) => voiceroom.voiceRoomEventRequestCreate(req, env, ctx)],
  ["GET", /^\/api\/voice-room\/event-requests\/mine$/, voiceroom.voiceRoomMyEventRequests],
  ["POST", /^\/api\/voice-room\/event-requests\/([^/]+)\/start$/, (req, env, url, m) => voiceroom.voiceRoomEventStart(req, env, decodeURIComponent(m[1]))],
  ["GET", /^\/api\/admin\/voice-room\/event-requests$/, voiceroom.adminEventRequests],
  ["POST", /^\/api\/admin\/voice-room\/event-requests\/([^/]+)\/approve$/, (req, env, url, m, ctx) => voiceroom.adminEventRequestDecide(req, env, decodeURIComponent(m[1]), true, ctx)],
  ["POST", /^\/api\/admin\/voice-room\/event-requests\/([^/]+)\/reject$/, (req, env, url, m, ctx) => voiceroom.adminEventRequestDecide(req, env, decodeURIComponent(m[1]), false, ctx)],
  ["POST", /^\/api\/voice-room\/rtc\/session$/, voiceroom.voiceRoomRtcSession],
  ["POST", /^\/api\/voice-room\/rtc\/ice-servers$/, voiceroom.voiceRoomRtcIceServers],
  ["POST", /^\/api\/voice-room\/rtc\/publish$/, voiceroom.voiceRoomRtcPublish],
  ["POST", /^\/api\/voice-room\/rtc\/subscribe$/, voiceroom.voiceRoomRtcSubscribe],
  ["POST", /^\/api\/voice-room\/rtc\/renegotiate$/, voiceroom.voiceRoomRtcRenegotiate],
  ["POST", /^\/api\/voice-room\/rtc\/tracks\/close$/, voiceroom.voiceRoomRtcCloseTracks],

  // Live Studio guests (livestudio.js): one private guest
  // session per programme, host invite/admit/mute/remove.
  // Only approved BCW members can be invited; there is no
  // external link and no join code. SDP proxy to the same
  // SFU/TURN as the Voice Room. Feature key
  // "live-studio-guests" (Hidden default, For testers Off)
  // gates hosting; an invited member can always accept and
  // use the simple guest screen.
  ["POST", /^\/api\/live-studio\/guests\/host\/start$/, livestudio.liveStudioHostStart],
  ["POST", /^\/api\/live-studio\/guests\/host\/state$/, livestudio.liveStudioHostState],
  ["POST", /^\/api\/live-studio\/guests\/host\/admit$/, livestudio.liveStudioHostAdmit],
  ["POST", /^\/api\/live-studio\/guests\/host\/mute$/, livestudio.liveStudioHostMute],
  ["POST", /^\/api\/live-studio\/guests\/host\/remove$/, livestudio.liveStudioHostRemove],
  ["POST", /^\/api\/live-studio\/guests\/host\/invite$/, (req, env, url, m, ctx) => livestudio.liveStudioHostInvite(req, env, ctx)],
  ["POST", /^\/api\/live-studio\/guests\/host\/end$/, livestudio.liveStudioHostEnd],
  ["POST", /^\/api\/live-studio\/guests\/host\/usage-guard$/, livestudio.liveStudioUsageGuard],
  ["POST", /^\/api\/live-studio\/guests\/usage$/, livestudio.liveStudioUsage],
  ["GET", /^\/api\/live-studio\/guests\/invites\/mine$/, livestudio.liveStudioMyInvites],
  ["POST", /^\/api\/live-studio\/guests\/invites\/accept$/, livestudio.liveStudioInviteAccept],
  ["POST", /^\/api\/live-studio\/guests\/invites\/decline$/, livestudio.liveStudioInviteDecline],
  ["POST", /^\/api\/live-studio\/guests\/guest\/state$/, livestudio.liveStudioGuestState],
  ["POST", /^\/api\/live-studio\/guests\/guest\/leave$/, livestudio.liveStudioGuestLeave],
  ["POST", /^\/api\/live-studio\/guests\/rtc\/publish$/, livestudio.liveStudioRtcPublish],
  ["POST", /^\/api\/live-studio\/guests\/rtc\/subscribe$/, livestudio.liveStudioRtcSubscribe],
  ["POST", /^\/api\/live-studio\/guests\/rtc\/renegotiate$/, livestudio.liveStudioRtcRenegotiate],
  ["POST", /^\/api\/live-studio\/guests\/rtc\/tracks\/close$/, livestudio.liveStudioRtcCloseTracks],
  // Connect YouTube channel (youtube.js): same button/endpoints
  // for Google Testing now and verified Production later, behind
  // the live-studio feature control. Stream-key destinations do
  // not use these routes and keep working as fallback.
  ["GET", /^\/api\/live-studio\/youtube\/status$/, youtube.youtubeStatus],
  ["POST", /^\/api\/live-studio\/youtube\/connect$/, youtube.youtubeConnect],
  ["POST", /^\/api\/live-studio\/youtube\/disconnect$/, youtube.youtubeDisconnect],
  ["POST", /^\/api\/live-studio\/youtube\/comments$/, youtube.youtubeLiveComments],
  ["GET", /^\/api\/live-studio\/youtube\/categories$/, (req, env, url) => youtube.youtubeCategories(req, env, url)],
  ["POST", /^\/api\/live-studio\/youtube\/broadcasts\/prepare$/, youtube.youtubePrepareBroadcast],
  ["POST", /^\/api\/live-studio\/youtube\/broadcasts\/start$/, youtube.youtubeStartBroadcast],
  ["POST", /^\/api\/live-studio\/youtube\/broadcasts\/stop$/, youtube.youtubeStopBroadcast],
  ["GET", /^\/api\/admin\/voice-room$/, voiceroom.adminVoiceRoom],
  ["POST", /^\/api\/admin\/voice-room\/settings$/, voiceroom.adminVoiceRoomSettings],
  ["POST", /^\/api\/admin\/voice-room\/event$/, voiceroom.adminVoiceRoomEvent],
  ["POST", /^\/api\/admin\/voice-room\/recording$/, (req, env) => voiceroom.adminVoiceRoomRecording(req, env)],
  ["POST", /^\/api\/admin\/voice-room\/recording\/start$/, (req, env) => voiceroom.adminVoiceRoomRecording(req, env, true)],
  ["POST", /^\/api\/admin\/voice-room\/recording\/stop$/, (req, env) => voiceroom.adminVoiceRoomRecording(req, env, false)],
  ["POST", /^\/api\/admin\/voice-room\/hosts\/([^/]+)\/revoke$/, (req, env, url, m) => voiceroom.adminVoiceRoomHostRevoke(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/voice-room\/hosts\/([^/]+)$/, (req, env, url, m) => voiceroom.adminVoiceRoomHostGrant(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/voice-room\/users\/([^/]+)\/(mute|unmute|chat-mute|chat-unmute|kick|room-ban|room-unban|mic-ban|mic-unban|seat-release|hand-clear)$/, (req, env, url, m) => voiceroom.adminVoiceRoomModerate(req, env, decodeURIComponent(m[1]), m[2])],
  ["POST", /^\/api\/admin\/voice-room\/moderators\/([^/]+)\/remove$/, (req, env, url, m) => voiceroom.adminVoiceRoomModerator(req, env, decodeURIComponent(m[1]), true)],
  ["POST", /^\/api\/admin\/voice-room\/moderators\/([^/]+)$/, (req, env, url, m) => voiceroom.adminVoiceRoomModerator(req, env, decodeURIComponent(m[1]), false)],
  ["POST", /^\/api\/voice-room\/moderate\/([^/]+)\/(mute|unmute|chat-mute|chat-unmute|kick|seat-release|hand-clear)$/, (req, env, url, m) => voiceroom.voiceRoomModerate(req, env, decodeURIComponent(m[1]), m[2])],
  ["GET", /^\/api\/admin\/voice-room\/reports$/, (req, env, url, m, ctx) => voiceroom.adminVoiceRoomReports(req, env, url, ctx)],
  ["POST", /^\/api\/admin\/voice-room\/reports\/([^/]+)\/resolve$/, (req, env, url, m, ctx) => voiceroom.adminVoiceRoomReportResolve(req, env, decodeURIComponent(m[1]), true, ctx)],
  ["POST", /^\/api\/admin\/voice-room\/reports\/([^/]+)\/read$/, (req, env, url, m, ctx) => voiceroom.adminVoiceRoomReportResolve(req, env, decodeURIComponent(m[1]), false, ctx)],
  ["GET", /^\/api\/admin\/voice-room\/usage$/, (req, env, url) => voiceroom.adminVoiceRoomUsage(req, env, url)],
  ["GET", /^\/api\/admin\/voice-room\/mic-report$/, (req, env, url) => voiceroom.adminVoiceRoomMicReport(req, env, url)],
  ["GET", /^\/api\/admin\/voice-room\/chat$/, (req, env, url) => voiceroom.adminVoiceRoomChatList(req, env, url)],
  ["POST", /^\/api\/admin\/voice-room\/chat\/clear$/, voiceroom.adminVoiceRoomChatClear],
  ["POST", /^\/api\/admin\/voice-room\/chat\/([^/]+)\/delete$/, (req, env, url, m) => voiceroom.adminVoiceRoomChatDelete(req, env, decodeURIComponent(m[1]))],

  // Live Blind Cricket Matches (cricket.js): member events/matches,
  // Owner-approved requests, appointed scorer ball by ball.
  ["GET", /^\/api\/cricket$/, cricket.cricketHome],
  ["POST", /^\/api\/cricket\/manager-lookup$/, cricket.cricketManagerLookup],
  ["GET", /^\/api\/cricket\/events\/([^/]+)$/, (req, env, url, m) => cricket.cricketEvent(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/cricket\/events\/([^/]+)\/matches$/, (req, env, url, m) => cricket.cricketEventMatchAdd(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/cricket\/events\/([^/]+)\/managers$/, (req, env, url, m) => cricket.cricketEventManagers(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/cricket\/events\/([^/]+)\/player-of-tournament$/, (req, env, url, m) => cricket.cricketPlayerOfTournament(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/cricket\/events\/([^/]+)\/rules$/, (req, env, url, m) => cricket.cricketEventRules(req, env, decodeURIComponent(m[1]))],
  ["GET", /^\/api\/cricket\/matches\/([^/]+)$/, (req, env, url, m) => cricket.cricketMatch(req, env, decodeURIComponent(m[1]), url)],
  ["POST", /^\/api\/cricket\/matches\/([^/]+)\/follow$/, (req, env, url, m) => cricket.cricketFollow(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/cricket\/matches\/([^/]+)\/schedule$/, (req, env, url, m) => cricket.cricketMatchSchedule(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/cricket\/matches\/([^/]+)\/adjust$/, (req, env, url, m, ctx) => cricket.cricketMatchAdjust(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/cricket\/matches\/([^/]+)\/player-of-match$/, (req, env, url, m) => cricket.cricketPlayerOfMatch(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/cricket\/matches\/([^/]+)\/balls\/([^/]+)\/commentary$/, (req, env, url, m) => cricket.cricketBallCommentary(req, env, decodeURIComponent(m[1]), decodeURIComponent(m[2]))],
  ["POST", /^\/api\/cricket\/requests$/, (req, env, url, m, ctx) => cricket.cricketRequestCreate(req, env, ctx)],
  ["GET", /^\/api\/admin\/cricket\/requests$/, cricket.adminCricketRequests],
  ["POST", /^\/api\/admin\/cricket\/requests\/([^/]+)\/verify$/, (req, env, url, m) => cricket.adminCricketVerify(req, env, decodeURIComponent(m[1]))],
  ["POST", /^\/api\/admin\/cricket\/requests\/([^/]+)\/decide$/, (req, env, url, m, ctx) => cricket.adminCricketDecide(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/cricket\/matches\/([^/]+)\/setup$/, (req, env, url, m, ctx) => cricket.cricketMatchSetup(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/cricket\/matches\/([^/]+)\/second-innings$/, (req, env, url, m, ctx) => cricket.cricketSecondInnings(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/cricket\/matches\/([^/]+)\/balls$/, (req, env, url, m, ctx) => cricket.cricketBallCreate(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/cricket\/matches\/([^/]+)\/undo-ball$/, (req, env, url, m, ctx) => cricket.cricketUndoBall(req, env, decodeURIComponent(m[1]), ctx)],
  ["POST", /^\/api\/cricket\/matches\/([^/]+)\/control$/, (req, env, url, m, ctx) => cricket.cricketMatchControl(req, env, decodeURIComponent(m[1]), ctx)],

  ["GET", /^\/api\/videos$/, (req, env) => videos(env)],
  ["GET", /^\/api\/app\/version$/, (req, env) => appVersion(env, req)],
  ["GET", /^\/app\/bundle$/, (req, env) => appBundle(env, req)],
  ["GET", /^\/api\/app\/bundle$/, (req, env) => appBundle(env, req)],
  ["GET", /^\/api\/app\/bundle-file$/, (req, env) => appBundleFile(env, req)],
  ["GET", /^\/api\/app\/apk$/, (req, env) => appApkInfo(env, req)],
  ["GET", /^\/api\/app\/changelog$/, (req, env) => appChangelog(req, env)],
  ["GET", /^\/api\/app\/apk-file$/, (req, env) => appApkFile(env, req)],
  ["POST", /^\/api\/app\/notify-staged$/, (req, env) => notifyStaged(env, req)],
  ["GET", /^\/download\/bcw-tools-pro\.apk$/, (req, env) => publicApkDownload(env)],

  ["GET", /^\/api\/notes$/, (req, env) => notes(req, env, null)],
  ["POST", /^\/api\/notes$/, (req, env) => notes(req, env, null)],
  ["GET", /^\/api\/notes\/([^/]+)$/, (req, env, url, m) => notes(req, env, decodeURIComponent(m[1]))],
  ["PUT", /^\/api\/notes\/([^/]+)$/, (req, env, url, m) => notes(req, env, decodeURIComponent(m[1]))],
  ["PATCH", /^\/api\/notes\/([^/]+)$/, (req, env, url, m) => notes(req, env, decodeURIComponent(m[1]))],
  ["DELETE", /^\/api\/notes\/([^/]+)$/, (req, env, url, m) => notes(req, env, decodeURIComponent(m[1]))],

  ["GET", /^\/api\/files$/, (req, env) => files(req, env, null)],
  ["POST", /^\/api\/files$/, (req, env) => files(req, env, null)],
  ["GET", /^\/api\/files\/([^/]+)$/, (req, env, url, m) => files(req, env, decodeURIComponent(m[1]))],
  ["PUT", /^\/api\/files\/([^/]+)$/, (req, env, url, m) => files(req, env, decodeURIComponent(m[1]))],
  ["PATCH", /^\/api\/files\/([^/]+)$/, (req, env, url, m) => files(req, env, decodeURIComponent(m[1]))],
  ["DELETE", /^\/api\/files\/([^/]+)$/, (req, env, url, m) => files(req, env, decodeURIComponent(m[1]))],

  ["POST", /^\/api\/tool-events$/, toolEvent],
];

// Client-identity hardening (grace period): the real apps send
// X-BCW-Client: public/<version> or admin/<version> on every request.
// Requests to sensitive auth/admin endpoints without a valid header are
// FLAGGED in security_events (at most one row per IP per hour) but NOT
// rejected yet, so already-installed older bundles keep working. Once
// OTA adoption is confirmed, this can become a rejection.
const CLIENT_HEADER_PATHS = new Set([
  "/api/auth/register", "/api/auth/login", "/api/auth/verify",
  "/api/auth/forgot", "/api/auth/reset", "/api/admin/login",
  "/api/admin/recover",
]);
async function flagMissingClientHeader(request, env, path) {
  if (!CLIENT_HEADER_PATHS.has(path)) return;
  const header = String(request.headers.get("x-bcw-client") || "").trim();
  if (/^(public|admin)\/[0-9]+(\.[0-9]+){1,2}$/.test(header)) return;
  try {
    const ip = clientIp(request);
    const recent = await first(env,
      `SELECT id FROM security_events
        WHERE type = 'missing_client_header' AND ip = ?
          AND created_at > datetime('now', '-1 hour') LIMIT 1`, ip);
    if (!recent) {
      await logSecurityEvent(env, "missing_client_header",
        `${path} header=${header.slice(0, 40) || "(none)"}`, ip);
    }
  } catch { /* flagging must never break the request */ }
}

export default {
  async fetch(request, env, ctx) {
    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: corsHeaders(request, env) });
    }
    try {
      const url = new URL(request.url);
      const path = url.pathname.replace(/\/+$/, "") || "/";
      await flagMissingClientHeader(request, env, path);
      for (const [method, pattern, handler] of routes) {
        if (method !== request.method) continue;
        const match = path.match(pattern);
        // ctx carries waitUntil so push sends finish after the
        // response instead of delaying it (push.js schedulePush).
        if (match) {
          // Pending-outbox dedupe (owner 2026-12-24): a chat
          // message retried after a lost/slow response carries
          // the same client message id; return the first
          // response instead of posting the message twice.
          // The id is CLAIMED atomically before the handler
          // runs (audit 2026-12-24): the old check-then-insert
          // let two concurrent retries both pass the check and
          // both post. The key is scoped to this account +
          // path, so an id can never replay another account's
          // response. A claim whose handler failed is released
          // so a genuine retry can still send.
          const clientMsgId = request.method === "POST"
            ? String(request.headers.get("x-bcw-client-msg-id") || "")
            : "";
          let dedupeKey = "";
          let dedupeClaimed = false;
          if (clientMsgId) {
            try {
              const auth = String(
                request.headers.get("authorization") || "");
              const digest = await crypto.subtle.digest(
                "SHA-256",
                new TextEncoder().encode(
                  `${auth}\n${path}\n${clientMsgId}`));
              dedupeKey = [...new Uint8Array(digest)]
                .map((b) => b.toString(16).padStart(2, "0"))
                .join("");
              await run(env, `CREATE TABLE IF NOT EXISTS
                client_msg_dedupe (id TEXT PRIMARY KEY,
                status INTEGER, body TEXT,
                created_at TEXT DEFAULT (datetime('now')))`);
              // Rows stored before scoped keys used the raw
              // client id: honour one so a retry across the
              // update still cannot post twice.
              const legacy = await first(env,
                "SELECT status, body FROM client_msg_dedupe WHERE id = ?",
                clientMsgId);
              if (legacy && legacy.body) {
                return withCors(new Response(legacy.body, {
                  status: legacy.status || 200,
                  headers: {
                    "content-type": "application/json" },
                }), request, env);
              }
              // A claim left empty for 10+ minutes means the
              // first attempt died before storing its response;
              // release it so the outbox is not stuck on 429
              // forever. A live handler finishes far sooner.
              await run(env,
                `DELETE FROM client_msg_dedupe WHERE id = ?
                 AND body = ''
                 AND created_at < datetime('now', '-10 minutes')`,
                dedupeKey);
              const claim = await run(env,
                `INSERT OR IGNORE INTO client_msg_dedupe
                 (id, status, body) VALUES (?, 0, '')`,
                dedupeKey);
              dedupeClaimed =
                Number(claim?.meta?.changes || 0) === 1;
              if (!dedupeClaimed) {
                // First attempt is running or already done:
                // wait briefly for its stored response and
                // return that, never post a second copy.
                for (let i = 0; i < 40; i++) {
                  const seen = await first(env,
                    "SELECT status, body FROM client_msg_dedupe WHERE id = ?",
                    dedupeKey);
                  if (!seen) break; // claim released: send below
                  if (seen.body) {
                    return withCors(new Response(seen.body, {
                      status: seen.status || 200,
                      headers: {
                        "content-type": "application/json" },
                    }), request, env);
                  }
                  await new Promise((r) => setTimeout(r, 250));
                }
                // Still no stored response after waiting: the
                // first attempt may yet land, so refuse this
                // retry as busy (the outbox keeps it and tries
                // again) rather than risk a duplicate.
                const still = await first(env,
                  "SELECT body FROM client_msg_dedupe WHERE id = ?",
                  dedupeKey);
                if (still && !still.body) {
                  return withCors(new Response(JSON.stringify({
                    ok: false,
                    error: { code: "send_in_progress",
                      message: "This message is already sending. "
                        + "Please wait a moment." },
                  }), { status: 429,
                    headers: {
                      "content-type": "application/json" } }),
                    request, env);
                }
                if (still && still.body) {
                  const seen = await first(env,
                    "SELECT status, body FROM client_msg_dedupe WHERE id = ?",
                    dedupeKey);
                  return withCors(new Response(seen.body, {
                    status: seen.status || 200,
                    headers: {
                      "content-type": "application/json" },
                  }), request, env);
                }
                // Claim was released while waiting: claim again
                // and send normally below.
                const reclaim = await run(env,
                  `INSERT OR IGNORE INTO client_msg_dedupe
                   (id, status, body) VALUES (?, 0, '')`,
                  dedupeKey);
                dedupeClaimed =
                  Number(reclaim?.meta?.changes || 0) === 1;
                if (!dedupeClaimed) {
                  return withCors(new Response(JSON.stringify({
                    ok: false,
                    error: { code: "send_in_progress",
                      message: "This message is already sending. "
                        + "Please wait a moment." },
                  }), { status: 429,
                    headers: {
                      "content-type": "application/json" } }),
                    request, env);
                }
              }
            } catch { /* dedupe must never break sending */ }
          }
          let response;
          try {
            response = await handler(request, env, url, match, ctx);
          } catch (err) {
            if (dedupeClaimed && dedupeKey) {
              try {
                await run(env,
                  "DELETE FROM client_msg_dedupe WHERE id = ? AND body = ''",
                  dedupeKey);
              } catch { /* as above */ }
            }
            throw err;
          }
          if (dedupeClaimed && dedupeKey) {
            try {
              if (response.status < 300) {
                const text = await response.clone().text();
                await run(env,
                  `UPDATE client_msg_dedupe
                   SET status = ?, body = ? WHERE id = ?`,
                  response.status, text, dedupeKey);
              } else {
                await run(env,
                  "DELETE FROM client_msg_dedupe WHERE id = ? AND body = ''",
                  dedupeKey);
              }
            } catch { /* as above */ }
          }
          return withCors(response, request, env);
        }
      }
      const pathKnown = routes.some(([, pattern]) => pattern.test(path));
      throw new ApiError(
        pathKnown ? 405 : 404,
        pathKnown ? "method_not_allowed" : "not_found",
        pathKnown ? "Method not allowed." : "Not found.",
      );
    } catch (err) {
      return withCors(fail(err), request, env);
    }
  },
};

