// api.js - the ONLY place that talks to the backend.
// Base URL: window.BCW_API_BASE from config.js ("" = same origin).
// Endpoint contract is documented in frontend/README.md.
import { store } from "./store.js";
import { t } from "./i18n.js";

export function apiBase() {
  return String(window.BCW_API_BASE || "").replace(/\/$/, "");
}

export class ApiError extends Error {
  constructor(message, status, data) { super(message); this.status = status; this.data = data; }
}

async function request(path, opts = {}) {
  const headers = { ...(opts.headers || {}) };
  let body = opts.body;
  if (body !== undefined && !(body instanceof FormData)) {
    headers["Content-Type"] = "application/json";
    body = JSON.stringify(body);
  }
  const token = opts.admin ? store.adminToken : store.userToken;
  if (token && opts.auth !== false) headers.Authorization = `Bearer ${token}`;
  let res;
  try {
    res = await fetch(apiBase() + path, { method: opts.method || "GET", headers, body });
  } catch {
    throw new ApiError(t("networkError"), 0, null);
  }
  const text = await res.text();
  let data = null;
  try { data = text ? JSON.parse(text) : null; } catch { data = { message: text }; }
  if (!res.ok) {
    const msg = (data && (data.error || data.message)) || t("errorGeneric");
    throw new ApiError(msg, res.status, data);
  }
  return data;
}
const post = (path, body, opts = {}) => request(path, { ...opts, method: "POST", body });

export const api = {
  // --- auth ---
  register: (payload) => post("/api/auth/register", payload, { auth: false }),
  verify: (email, code) => post("/api/auth/verify", { email, code }, { auth: false }),
  resend: (email) => post("/api/auth/resend", { email }, { auth: false }),
  login: (payload) => post("/api/auth/login", payload, { auth: false }),
  forgot: (email) => post("/api/auth/forgot", { email }, { auth: false }),
  reset: (email, code, password) => post("/api/auth/reset", { email, code, password }, { auth: false }),
  me: () => request("/api/me"),
  recordVisit: (payload) => post("/api/visits", payload),
  // --- videos ---
  videos: () => request("/api/videos", { auth: false }),
  // --- notes / files (signed-in user) ---
  listNotes: () => request("/api/notes"),
  createNote: (payload) => post("/api/notes", payload),
  updateNote: (id, payload) => request(`/api/notes/${encodeURIComponent(id)}`, { method: "PUT", body: payload }),
  deleteNote: (id) => request(`/api/notes/${encodeURIComponent(id)}`, { method: "DELETE" }),
  listFiles: () => request("/api/files"),
  uploadFile: (file) => {
    const form = new FormData(); form.append("file", file);
    return post("/api/files", form);
  },
  deleteFile: (id) => request(`/api/files/${encodeURIComponent(id)}`, { method: "DELETE" }),
  fileDownloadUrl: (id) => `${apiBase()}/api/files/${encodeURIComponent(id)}/download`,
  // --- admin ---
  adminLogin: (email, password) => post("/api/admin/login", { email, password }, { auth: false }),
  adminRecover: (email, recoveryKey, newPassword) =>
    post("/api/admin/recover", { email, recoveryKey, newPassword }, { auth: false }),
  adminStats: () => request("/api/admin/stats", { admin: true }),
  adminUsers: ({ category = "waiting", search = "", page = 1 } = {}) => {
    const q = new URLSearchParams({ category, page: String(page) });
    if (search) q.set("search", search); // exact substring, sent as typed
    return request(`/api/admin/users?${q}`, { admin: true });
  },
  adminApprove: (id) => post(`/api/admin/users/${encodeURIComponent(id)}/approve`, {}, { admin: true }),
  adminBlock: (id, blocked = true) =>
    post(`/api/admin/users/${encodeURIComponent(id)}/block`, { blocked }, { admin: true }),
  adminVisits: (page = 1) => request(`/api/admin/visits?page=${page}`, { admin: true }),
  adminGetSettings: () => request("/api/admin/settings", { admin: true }),
  adminSaveSettings: (payload) =>
    request("/api/admin/settings", { method: "PUT", body: payload, admin: true }),
  adminTestEmail: () => post("/api/admin/settings/test-email", {}, { admin: true }),
  adminSetRecoveryKey: (currentPassword, recoveryKey) =>
    post("/api/admin/recovery-key", { currentPassword, recoveryKey }, { admin: true }),
};
