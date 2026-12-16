// api.js - the ONLY place the private BCW Admin app talks to the backend.
// Same backend and database as the public app, so approve/block/settings
// changes reflect in BCW Tools Pro immediately.
import { store } from "./store.js";
import { makeRequest, apiBase, ApiError } from "../../frontend/js/http.js";

export { apiBase, ApiError };
const { request, post } = makeRequest(() => store.adminToken);

export const api = {
  adminSetupStatus: () => request("/api/admin/setup-status", { auth: false }),
  adminSetup: (payload) => post("/api/admin/setup", payload, { auth: false }),
  adminLogin: (email, password) => post("/api/admin/login", { email, password }, { auth: false }),
  adminRecover: (email, recoveryKey, newPassword) =>
    post("/api/admin/recover", { email, recoveryKey, newPassword }, { auth: false }),
  adminStats: () => request("/api/admin/stats"),
  adminUsers: ({ category = "waiting", search = "", page = 1 } = {}) => {
    const q = new URLSearchParams({ category, page: String(page) });
    if (search) q.set("search", search); // exact substring, sent as typed
    return request(`/api/admin/users?${q}`);
  },
  adminApprove: (id) => post(`/api/admin/users/${encodeURIComponent(id)}/approve`, {}),
  adminBlock: (id, blocked = true) =>
    post(`/api/admin/users/${encodeURIComponent(id)}/block`, { blocked }),
  adminVisits: (page = 1) => request(`/api/admin/visits?page=${page}`),
  adminGetSettings: () => request("/api/admin/settings"),
  adminSaveSettings: (payload) =>
    request("/api/admin/settings", { method: "PUT", body: payload }),
  adminGetEmailSettings: () => request("/api/admin/email-settings"),
  adminSaveEmailSettings: (brevoApiKey) =>
    post("/api/admin/email-settings", { brevoApiKey }),
  adminTestEmail: () => post("/api/admin/test-email", {}),
  adminSetRecoveryKey: (currentPassword, recoveryKey) =>
    post("/api/admin/recovery-key", { currentPassword, recoveryKey }),
};
