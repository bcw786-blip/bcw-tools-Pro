// BCW hosted coding tool (owner expansion 2026-12-21, held bundle).
//
// The advanced development tool is NOT bundled in the app. It is
// served from BCW's own hosting (this Worker) at /dev-tool and
// opened from BCW Admin only by an admin holding the
// submitDevelopment right (default OFF, only the Owner gives it).
//
// Access model:
// - BCW Admin asks for a one-time opening code (5 minutes, single
//   use, stored hashed). The code travels in the URL fragment, so
//   it is not sent to or logged by the server as part of the page
//   request. The page exchanges it once for a tool session token
//   (2 hours, stored hashed) that works ONLY for the workspace
//   APIs below. It is not an admin session and cannot call any
//   other admin API.
// - Every workspace request re-checks that the admin is still
//   active and still holds the right, so taking the right away
//   or disabling the admin closes the tool at once.
// - Each admin sees only their own projects and files. That
//   includes the Owner: the Owner's workspace is the Owner's,
//   and a developer's unsubmitted work is not visible to anyone
//   else. Work reaches the Owner only through Submit to Owner,
//   which creates a quarantined development submission with the
//   same static security scan as an uploaded package.
// - There is deliberately NO download/export endpoint for the
//   developer. The only download of a submitted package is the
//   Owner's, in the Admin panel, to hand to Muse for checking.
//   Honest limit: a person who can read code on their own screen
//   can always copy it by hand or photograph it; no system can
//   prevent that. What this design prevents is a one-tap export
//   of the whole project and any access to anyone else's work,
//   member data, secrets or settings.
// - Code runs only in the developer's own browser, inside a
//   sandboxed preview frame with an opaque origin: no BCW
//   account, token, data or settings are reachable from it.
//   Internet use inside that sandbox is the developer's own code
//   talking to the internet from their own device; nothing runs
//   on BCW's server.
import {
  ApiError, ok, readBody, cleanString, pick, nowIso, clientIp,
  randomToken, sha256Hex, bearerToken,
} from "./util.js";
import { all, first, run, logSecurityEvent, rateLimit } from "./db.js";
import { hasPermission, adminDisplayName } from "./admin.js";
import {
  DEV_RIGHT, requireSubmitter, submitPackage,
} from "./development.js";
import { DEVTOOL_PAGE } from "./devtool-page.js";

export const TOOL_MAX_PROJECTS = 20;
export const TOOL_MAX_FILES = 100;
export const TOOL_MAX_FILE_BYTES = 512 * 1024;
export const TOOL_MAX_TOTAL_BYTES = 5 * 1024 * 1024;
const CODE_MINUTES = 5;
const SESSION_MINUTES = 120;

const TEXT_EXT = new Set((
  "java kt kts xml gradle properties pro json js mjs cjs ts tsx jsx "
  + "html htm css scss py rb php go rs c h cpp hpp cs swift m mm "
  + "sql md txt csv yml yaml toml ini cfg svg"
).split(" "));

let tablesReady = false;
export async function ensureDevToolTables(env) {
  if (tablesReady) return;
  await run(env, `CREATE TABLE IF NOT EXISTS dev_tool_sessions (
    id TEXT PRIMARY KEY,
    admin_id TEXT NOT NULL,
    code_hash TEXT,
    token_hash TEXT,
    state TEXT NOT NULL DEFAULT 'code'
      CHECK (state IN ('code','active','revoked')),
    expires_at TEXT NOT NULL,
    created_at TEXT NOT NULL
  )`);
  await run(env, `CREATE TABLE IF NOT EXISTS dev_projects (
    id TEXT PRIMARY KEY,
    admin_id TEXT NOT NULL,
    name TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
  )`);
  await run(env, `CREATE TABLE IF NOT EXISTS dev_project_files (
    id TEXT PRIMARY KEY,
    project_id TEXT NOT NULL,
    admin_id TEXT NOT NULL,
    path TEXT NOT NULL,
    content TEXT NOT NULL DEFAULT '',
    size_bytes INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    UNIQUE (project_id, path)
  )`);
  await run(env, "CREATE INDEX IF NOT EXISTS idx_dev_projects_admin "
    + "ON dev_projects (admin_id, updated_at)");
  await run(env, "CREATE INDEX IF NOT EXISTS idx_dev_pfiles_project "
    + "ON dev_project_files (project_id)");
  tablesReady = true;
}

function extOf(name) {
  const dot = String(name || "").lastIndexOf(".");
  return dot > 0 ? name.slice(dot + 1).toLowerCase() : "";
}
function cleanPath(raw) {
  const path = String(raw || "").trim().replace(/\\/g, "/")
    .replace(/\/{2,}/g, "/").replace(/^\.\//, "");
  if (!path || path.length > 180 || path.startsWith("/")
      || path.split("/").some((p) => p === ".." || p === "."
        || p === "" || p.length > 80)
      || /[\u0000-\u001f\u007f<>:"|?*]/.test(path)) {
    throw new ApiError(400, "devtool_path",
      "Use a simple file path like index.html or src/app.js, "
      + "with no .. in it.");
  }
  if (!TEXT_EXT.has(extOf(path))) {
    throw new ApiError(400, "devtool_file_type",
      "The coding tool holds code and text files. This kind of "
      + "file cannot be created here: " + path);
  }
  return path;
}
const byteLen = (text) => new TextEncoder().encode(text).length;

// ---------- opening the tool ----------

/** BCW Admin asks for a one-time opening code. Admin auth + the
 *  submitDevelopment right are both required; the code itself
 *  only ever opens this one admin's own workspace. */
export async function devToolSession(request, env) {
  const admin = await requireSubmitter(request, env);
  await ensureDevToolTables(env);
  await run(env,
    `UPDATE dev_tool_sessions SET state = 'revoked'
     WHERE admin_id = ? AND state = 'code'`, admin.id);
  const code = randomToken(24);
  const expires = new Date(Date.now() + CODE_MINUTES * 60000)
    .toISOString();
  await run(env,
    `INSERT INTO dev_tool_sessions
       (id, admin_id, code_hash, state, expires_at, created_at)
     VALUES (?, ?, ?, 'code', ?, ?)`,
    randomToken(18), admin.id, await sha256Hex(code), expires,
    nowIso());
  await logSecurityEvent(env, "development_tool_opened",
    `Coding tool opening code issued to ${admin.email}`,
    clientIp(request));
  return ok({ path: "/dev-tool", code,
    expiresInMinutes: CODE_MINUTES,
    message: "Open the coding tool now. This opening code works "
      + "once and expires in " + CODE_MINUTES + " minutes." });
}

/** The hosted page itself. No data is in the page; everything
 *  loads through the scoped workspace APIs after the one-time
 *  code exchange. Strict headers: the page may only talk to
 *  BCW's own hosting, and the sandboxed preview frame is the
 *  only place allowed to reach the wider internet. */
export function devToolPage() {
  return new Response(DEVTOOL_PAGE, {
    headers: {
      "content-type": "text/html; charset=utf-8",
      "cache-control": "no-store",
      "x-content-type-options": "nosniff",
      "referrer-policy": "no-referrer",
      "x-frame-options": "DENY",
      "content-security-policy":
        "default-src 'self'; script-src 'unsafe-inline'; "
        + "style-src 'unsafe-inline'; connect-src 'self'; "
        + "img-src 'self' data: blob:; frame-src blob: data: "
        + "https: http:; object-src 'none'; base-uri 'none'; "
        + "form-action 'self'",
    },
  });
}

/** Exchange the one-time code for a scoped tool session. */
export async function devToolExchange(request, env) {
  await ensureDevToolTables(env);
  await rateLimit(env, `devtool-exchange:${clientIp(request)}`,
    20, 600);
  const body = await readBody(request);
  const code = cleanString(pick(body, "code"), 200);
  if (!code) {
    throw new ApiError(400, "devtool_code_missing",
      "Open the coding tool from BCW Admin so it can sign you in.");
  }
  const row = await first(env,
    `SELECT * FROM dev_tool_sessions
     WHERE code_hash = ? AND state = 'code'`,
    await sha256Hex(code));
  if (!row || row.expires_at < nowIso()) {
    throw new ApiError(401, "devtool_code_expired",
      "This opening code has expired or was already used. "
      + "Open the coding tool again from BCW Admin.");
  }
  const admin = await first(env,
    "SELECT * FROM admins WHERE id = ?", row.admin_id);
  assertToolAdmin(admin);
  const token = randomToken(32);
  const expires = new Date(Date.now() + SESSION_MINUTES * 60000)
    .toISOString();
  await run(env,
    `UPDATE dev_tool_sessions
     SET state = 'active', code_hash = NULL, token_hash = ?,
         expires_at = ? WHERE id = ?`,
    await sha256Hex(token), expires, row.id);
  return ok({ token, expiresAt: expires,
    admin: { name: adminDisplayName(admin), role: admin.role },
    limits: { projects: TOOL_MAX_PROJECTS,
      filesPerProject: TOOL_MAX_FILES,
      fileKb: TOOL_MAX_FILE_BYTES / 1024,
      totalMb: TOOL_MAX_TOTAL_BYTES / (1024 * 1024) },
    note: "Your workspace is private to you. There is no "
      + "download or export here: finished work goes to the "
      + "Owner with Submit to Owner." });
}

function assertToolAdmin(admin) {
  if (!admin || admin.status !== "active"
      || (admin.role !== "owner"
        && !hasPermission(admin, DEV_RIGHT))) {
    throw new ApiError(403, "devtool_right_removed",
      "The coding tool is closed for this admin. The Owner "
      + "controls the Submit your development right.");
  }
}

/** Scoped session check for every workspace request. The right
 *  and the admin's active status are re-read each time. */
async function requireToolAdmin(request, env) {
  await ensureDevToolTables(env);
  const token = bearerToken(request);
  if (!token) {
    throw new ApiError(401, "devtool_login_required",
      "Open the coding tool from BCW Admin so it can sign you in.");
  }
  const session = await first(env,
    `SELECT * FROM dev_tool_sessions
     WHERE token_hash = ? AND state = 'active'`,
    await sha256Hex(token));
  if (!session || session.expires_at < nowIso()) {
    throw new ApiError(401, "devtool_session_expired",
      "Your coding tool session has ended. Open it again from "
      + "BCW Admin. Your saved work is still here.");
  }
  const admin = await first(env,
    "SELECT * FROM admins WHERE id = ?", session.admin_id);
  assertToolAdmin(admin);
  return { admin, session };
}

export async function devToolLogout(request, env) {
  const { session } = await requireToolAdmin(request, env);
  await run(env,
    "UPDATE dev_tool_sessions SET state = 'revoked' WHERE id = ?",
    session.id);
  return ok({ message: "Coding tool session closed. Your saved "
    + "work stays in your private workspace." });
}

// ---------- private workspace: projects and files ----------

async function ownProject(env, admin, id) {
  const row = await first(env,
    "SELECT * FROM dev_projects WHERE id = ? AND admin_id = ?",
    id, admin.id);
  if (!row) {
    throw new ApiError(404, "devtool_project_not_found",
      "This project was not found in your workspace.");
  }
  return row;
}
const projectOut = (row, fileCount, totalBytes) => ({
  id: row.id, name: row.name, description: row.description,
  fileCount: fileCount || 0, totalBytes: totalBytes || 0,
  createdAt: row.created_at, updatedAt: row.updated_at,
});

export async function devToolProjects(request, env) {
  const { admin } = await requireToolAdmin(request, env);
  const rows = await all(env,
    `SELECT p.*, COUNT(f.id) AS file_count,
       COALESCE(SUM(f.size_bytes), 0) AS total_bytes
     FROM dev_projects p
     LEFT JOIN dev_project_files f ON f.project_id = p.id
     WHERE p.admin_id = ?
     GROUP BY p.id ORDER BY p.updated_at DESC`, admin.id);
  return ok({ projects: rows.map((r) => projectOut(
    r, Number(r.file_count || 0), Number(r.total_bytes || 0))) });
}

const TEMPLATES = {
  blank: [{ path: "README.md",
    content: "# New project\n\nWrite what this feature does, "
      + "what access it needs, and how to test it.\n" }],
  web: [
    { path: "index.html", content:
      "<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n"
      + "<meta charset=\"utf-8\">\n"
      + "<meta name=\"viewport\" content=\"width=device-width, "
      + "initial-scale=1\">\n<title>My feature</title>\n"
      + "<link rel=\"stylesheet\" href=\"style.css\">\n</head>\n"
      + "<body>\n<h1>My feature</h1>\n"
      + "<p id=\"message\">Hello.</p>\n"
      + "<button id=\"go\" type=\"button\">Press me</button>\n"
      + "<script src=\"app.js\"></" + "script>\n</body>\n</html>\n" },
    { path: "style.css", content:
      "body { font-family: sans-serif; margin: 24px; }\n"
      + "button { font-size: 20px; padding: 14px 22px; }\n" },
    { path: "app.js", content:
      "document.getElementById('go').addEventListener('click', "
      + "function () {\n  var m = document.getElementById("
      + "'message');\n  m.textContent = 'Button pressed at ' "
      + "+ new Date().toLocaleTimeString();\n  console.log("
      + "'Button pressed');\n});\n" },
  ],
  module: [
    { path: "feature.js", content:
      "// Write the feature logic here.\n"
      + "function greet(name) {\n"
      + "  return 'Assalam-o-Alaikum, ' + name;\n}\n" },
    { path: "feature.test.js", content:
      "test('greet says salaam with the name', function () {\n"
      + "  assertEqual(greet('Arslan'), "
      + "'Assalam-o-Alaikum, Arslan');\n});\n" },
  ],
};

export async function devToolCreateProject(request, env) {
  const { admin } = await requireToolAdmin(request, env);
  const body = await readBody(request);
  const name = cleanString(pick(body, "name", "title"), 120);
  const description = cleanString(pick(body, "description"), 2000);
  const template = cleanString(pick(body, "template"), 20);
  if (!name) {
    throw new ApiError(400, "devtool_name_missing",
      "Write a project name first.");
  }
  const count = await first(env,
    "SELECT COUNT(*) AS n FROM dev_projects WHERE admin_id = ?",
    admin.id);
  if (Number(count?.n || 0) >= TOOL_MAX_PROJECTS) {
    throw new ApiError(429, "devtool_project_limit",
      `Your workspace holds at most ${TOOL_MAX_PROJECTS} `
      + "projects. Delete an old project first.");
  }
  const id = randomToken(18);
  const now = nowIso();
  await run(env,
    `INSERT INTO dev_projects
       (id, admin_id, name, description, created_at, updated_at)
     VALUES (?, ?, ?, ?, ?, ?)`,
    id, admin.id, name, description, now, now);
  for (const f of TEMPLATES[template] || TEMPLATES.blank) {
    await run(env,
      `INSERT INTO dev_project_files
         (id, project_id, admin_id, path, content, size_bytes,
          created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
      randomToken(18), id, admin.id, f.path, f.content,
      byteLen(f.content), now, now);
  }
  const row = await ownProject(env, admin, id);
  return ok({ project: projectOut(row,
      (TEMPLATES[template] || TEMPLATES.blank).length, 0),
    message: "Project created in your private workspace." }, 201);
}

export async function devToolProject(request, env, id) {
  const { admin } = await requireToolAdmin(request, env);
  const row = await ownProject(env, admin, id);
  const files = await all(env,
    `SELECT path, size_bytes, updated_at FROM dev_project_files
     WHERE project_id = ? ORDER BY path ASC`, id);
  return ok({ project: projectOut(row, files.length,
      files.reduce((s, f) => s + Number(f.size_bytes || 0), 0)),
    files: files.map((f) => ({ path: f.path,
      sizeBytes: Number(f.size_bytes || 0),
      updatedAt: f.updated_at })) });
}

export async function devToolDeleteProject(request, env, id) {
  const { admin } = await requireToolAdmin(request, env);
  const row = await ownProject(env, admin, id);
  await run(env,
    "DELETE FROM dev_project_files WHERE project_id = ?", id);
  await run(env, "DELETE FROM dev_projects WHERE id = ?", id);
  await logSecurityEvent(env, "development_project_deleted",
    `${row.name} deleted by ${admin.email}`, clientIp(request));
  return ok({ message: "Project deleted from your workspace." });
}

export async function devToolGetFile(request, env, id, url) {
  const { admin } = await requireToolAdmin(request, env);
  await ownProject(env, admin, id);
  const path = cleanPath(url?.searchParams?.get("path"));
  const file = await first(env,
    `SELECT * FROM dev_project_files
     WHERE project_id = ? AND path = ?`, id, path);
  if (!file) {
    throw new ApiError(404, "devtool_file_not_found",
      "This file was not found in the project.");
  }
  return ok({ path: file.path, content: file.content,
    sizeBytes: Number(file.size_bytes || 0),
    updatedAt: file.updated_at });
}

export async function devToolSaveFile(request, env, id) {
  const { admin } = await requireToolAdmin(request, env);
  await ownProject(env, admin, id);
  const body = await readBody(request, TOOL_MAX_FILE_BYTES + 65536);
  const path = cleanPath(pick(body, "path"));
  const content = typeof body.content === "string"
    ? body.content : "";
  const size = byteLen(content);
  if (size > TOOL_MAX_FILE_BYTES) {
    throw new ApiError(413, "devtool_file_too_large",
      "One file can be at most "
      + (TOOL_MAX_FILE_BYTES / 1024) + " KB in the coding tool.");
  }
  const existing = await first(env,
    `SELECT * FROM dev_project_files
     WHERE project_id = ? AND path = ?`, id, path);
  if (!existing) {
    const count = await first(env,
      `SELECT COUNT(*) AS n FROM dev_project_files
       WHERE project_id = ?`, id);
    if (Number(count?.n || 0) >= TOOL_MAX_FILES) {
      throw new ApiError(429, "devtool_file_limit",
        `One project holds at most ${TOOL_MAX_FILES} files.`);
    }
  }
  const totals = await first(env,
    `SELECT COALESCE(SUM(size_bytes), 0) AS total
     FROM dev_project_files WHERE admin_id = ?`, admin.id);
  const newTotal = Number(totals?.total || 0)
    - Number(existing?.size_bytes || 0) + size;
  if (newTotal > TOOL_MAX_TOTAL_BYTES) {
    throw new ApiError(413, "devtool_workspace_full",
      "Your private workspace is full ("
      + (TOOL_MAX_TOTAL_BYTES / (1024 * 1024))
      + " MB). Delete old work or submit and clear a project.");
  }
  const now = nowIso();
  if (existing) {
    await run(env,
      `UPDATE dev_project_files
       SET content = ?, size_bytes = ?, updated_at = ?
       WHERE id = ?`, content, size, now, existing.id);
  } else {
    await run(env,
      `INSERT INTO dev_project_files
         (id, project_id, admin_id, path, content, size_bytes,
          created_at, updated_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?)`,
      randomToken(18), id, admin.id, path, content, size, now,
      now);
  }
  await run(env,
    "UPDATE dev_projects SET updated_at = ? WHERE id = ?",
    now, id);
  return ok({ path, sizeBytes: size, savedAt: now,
    message: "Saved " + path + " in your private workspace." });
}

export async function devToolRenameFile(request, env, id) {
  const { admin } = await requireToolAdmin(request, env);
  await ownProject(env, admin, id);
  const body = await readBody(request);
  const from = cleanPath(pick(body, "from", "path"));
  const to = cleanPath(pick(body, "to", "newPath"));
  const clash = await first(env,
    `SELECT id FROM dev_project_files
     WHERE project_id = ? AND path = ?`, id, to);
  if (clash) {
    throw new ApiError(409, "devtool_file_exists",
      "A file with that name already exists in this project.");
  }
  const file = await first(env,
    `SELECT * FROM dev_project_files
     WHERE project_id = ? AND path = ?`, id, from);
  if (!file) {
    throw new ApiError(404, "devtool_file_not_found",
      "This file was not found in the project.");
  }
  await run(env,
    `UPDATE dev_project_files SET path = ?, updated_at = ?
     WHERE id = ?`, to, nowIso(), file.id);
  return ok({ path: to, message: "Renamed to " + to + "." });
}

export async function devToolDeleteFile(request, env, id) {
  const { admin } = await requireToolAdmin(request, env);
  await ownProject(env, admin, id);
  const body = await readBody(request);
  const path = cleanPath(pick(body, "path"));
  await run(env,
    `DELETE FROM dev_project_files
     WHERE project_id = ? AND path = ?`, id, path);
  await run(env,
    "UPDATE dev_projects SET updated_at = ? WHERE id = ?",
    nowIso(), id);
  return ok({ message: "Deleted " + path + " from the project." });
}

/** Submit the project (or chosen files of it) to the Owner.
 *  This is the ONLY way work leaves the private workspace, and
 *  it goes to the Owner's review queue with the security scan —
 *  never live, and with no download back to the developer. */
export async function devToolSubmit(request, env, id, ctx) {
  const { admin } = await requireToolAdmin(request, env);
  const project = await ownProject(env, admin, id);
  const body = await readBody(request);
  const chosen = Array.isArray(body.paths) && body.paths.length
    ? body.paths.map((p) => cleanPath(p)) : null;
  const rows = chosen
    ? await all(env,
      `SELECT * FROM dev_project_files WHERE project_id = ?
       AND path IN (${chosen.map(() => "?").join(",")})
       ORDER BY path ASC`, id, ...chosen)
    : await all(env,
      `SELECT * FROM dev_project_files WHERE project_id = ?
       ORDER BY path ASC`, id);
  if (!rows.length) {
    throw new ApiError(400, "devtool_no_files",
      "This project has no files to submit yet.");
  }
  const result = await submitPackage(env, admin, {
    title: cleanString(pick(body, "title"), 120) || project.name,
    description: cleanString(pick(body, "description"), 4000)
      || project.description
      || "Submitted from the BCW coding tool.",
    requestedAccess: cleanString(
      pick(body, "requestedAccess", "access"), 2000),
    files: rows.map((r) => ({
      name: r.path.replace(/\//g, "__"),
      bytes: new TextEncoder().encode(r.content),
    })),
  }, clientIp(request), ctx);
  return ok({ submission: result.submission, risk: result.risk,
    message: "Submitted to the Owner for review. The security "
      + "scan risk is " + result.risk + ". Approval would only "
      + "accept it for review; nothing goes live by itself, and "
      + "your workspace copy stays private to you." });
}
