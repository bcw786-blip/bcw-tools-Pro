// http.js - shared HTTP helper. It contains no screens and no endpoint
// list: each app defines only its own endpoints in its own api.js.
// Base URL: window.BCW_API_BASE from config.js ("" = same origin).
import { t } from "./i18n.js";

export function apiBase() {
  return String(window.BCW_API_BASE || "").replace(/\/$/, "");
}

export class ApiError extends Error {
  constructor(message, status, data) { super(message); this.status = status; this.data = data; }
}

// getToken: () => current session token for this app ("" when signed out).
export function makeRequest(getToken) {
  async function request(path, opts = {}) {
    const headers = { ...(opts.headers || {}) };
    let body = opts.body;
    if (body !== undefined && !(body instanceof FormData)) {
      headers["Content-Type"] = "application/json";
      body = JSON.stringify(body);
    }
    const token = getToken();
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
  return { request, post };
}
