// http.js - shared HTTP helper. It contains no screens and no endpoint
// list: each app defines only its own endpoints in its own api.js.
// Base URL: window.BCW_API_BASE from config.js ("" = same origin).
import { t } from "./i18n.js";

export function apiBase() {
  return String(window.BCW_API_BASE || "").replace(/\/$/, "");
}

export class ApiError extends Error {
  constructor(message, status, data) {
    super(errorMessage(message, data));
    this.status = status; this.data = data;
    this.code = (data && data.error && typeof data.error === "object" && data.error.code) || (data && data.code) || "";
  }
}

// Backend errors arrive as { error: { code, message }, message }.
// Always reduce any error shape to a human string — never "[object Object]".
export function errorMessage(err, data) {
  const pick = (v) => {
    if (!v) return "";
    if (typeof v === "string") return v;
    if (typeof v === "object") return pick(v.message) || pick(v.error) || "";
    return "";
  };
  return pick(err) || pick(data && data.error) || pick(data && data.message) ||
    pick(err && err.message) || t("errorGeneric");
}

// getToken: () => current session token for this app ("" when signed out).
// client: "public" or "admin" — sent as X-BCW-Client so the backend can
// tell real-app traffic from other callers (flagged only for now).
export const CLIENT_VERSION = "1.3.4";
export function makeRequest(getToken, client = "public") {
  async function request(path, opts = {}) {
    const headers = { "X-BCW-Client": `${client}/${CLIENT_VERSION}`, ...(opts.headers || {}) };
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
      throw new ApiError(errorMessage(null, data), res.status, data);
    }
    return data;
  }
  const post = (path, body, opts = {}) => request(path, { ...opts, method: "POST", body });
  return { request, post };
}
