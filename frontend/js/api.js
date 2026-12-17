// api.js - the ONLY place the public app talks to the backend.
// It defines user endpoints only.
import { store } from "./store.js";
import { makeRequest, apiBase, ApiError } from "./http.js";

export { apiBase, ApiError };
const { request, post } = makeRequest(() => store.userToken, "public");

export const api = {
  // --- auth ---
  register: (payload) => post("/api/auth/register", payload, { auth: false }),
  verify: (email, code) => post("/api/auth/verify", { email, code }, { auth: false }),
  resend: (email) => post("/api/auth/resend", { email }, { auth: false }),
  login: (payload) => post("/api/auth/login", payload, { auth: false }),
  forgot: (email) => post("/api/auth/forgot", { email }, { auth: false }),
  reset: (email, code, password) => post("/api/auth/reset", { email, code, password }, { auth: false }),
  me: () => request("/api/me"),
  updateCity: (payload) => post("/api/me/city", payload),
  // Existing users (registered before gender was required) set their own.
  updateGender: (gender) => post("/api/me/gender", { gender }),
  recordVisit: (payload) => post("/api/visits", payload),
  // --- text chat (approved users) ---
  publicChat: (q = {}) => {
    const p = new URLSearchParams();
    if (q.after) p.set("after", String(q.after));
    if (q.before) p.set("before", String(q.before));
    const qs = p.toString();
    return request(`/api/chat/public${qs ? "?" + qs : ""}`);
  },
  sendPublicChat: (body) => post("/api/chat/public", { body }),
  adminThread: (q = {}) => {
    const p = new URLSearchParams();
    if (q.after) p.set("after", String(q.after));
    if (q.before) p.set("before", String(q.before));
    const qs = p.toString();
    return request(`/api/chat/admin-thread${qs ? "?" + qs : ""}`);
  },
  sendAdminThread: (body) => post("/api/chat/admin-thread", { body }),
  chatSummary: () => request("/api/chat/summary"),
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
};
