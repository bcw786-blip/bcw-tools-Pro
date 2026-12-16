// api.js - the ONLY place the private BCW Admin app talks to the backend.
// Same backend and database as the public app, so approve/block/settings
// changes reflect in BCW Tools Pro immediately.
import { store } from "./store.js";
import { makeRequest, apiBase, ApiError } from "../../frontend/js/http.js";

export { apiBase, ApiError };
const { request, post } = makeRequest(() => store.adminToken, "admin");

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
    post(`/api/admin/users/${encodeURIComponent(id)}/${blocked ? "block" : "unblock"}`, {}),
  adminMarkEmailVerified: (id) =>
    post(`/api/admin/users/${encodeURIComponent(id)}/mark-email-verified`, {}),
  adminVisits: (page = 1) => request(`/api/admin/visits?page=${page}`),
  adminUser: (id) => request(`/api/admin/users/${encodeURIComponent(id)}`),
  adminGetSettings: () => request("/api/admin/settings"),
  adminSaveSettings: (payload) =>
    request("/api/admin/settings", { method: "PUT", body: payload }),
  adminGetEmailSettings: () => request("/api/admin/email-settings"),
  adminSaveEmailSettings: (brevoApiKey, senderEmail) =>
    post("/api/admin/email-settings", { brevoApiKey, senderEmail }),
  adminTestEmail: () => post("/api/admin/test-email", {}),
  adminEmailDiagnostics: () => request("/api/admin/email-diagnostics"),
  adminSetRecoveryKey: (currentPassword, recoveryKey) =>
    post("/api/admin/recovery-key", { currentPassword, recoveryKey }),
  adminMe: () => request("/api/admin/me"),
  adminChangePassword: (payload) => post("/api/admin/change-password", payload),
  // Admin team management (owner only; backend enforces it too)
  adminListAdmins: () => request("/api/admin/admins"),
  adminAddAdmin: (email, temporaryPassword, permissions) =>
    post("/api/admin/admins", { email, temporaryPassword, permissions }),
  adminSetAdminPermissions: (id, permissions) =>
    post(`/api/admin/admins/${encodeURIComponent(id)}/permissions`, { permissions }),
  adminResetAdminPassword: (id, temporaryPassword) =>
    post(`/api/admin/admins/${encodeURIComponent(id)}/reset-password`, { temporaryPassword }),
  adminDisableAdmin: (id) => post(`/api/admin/admins/${encodeURIComponent(id)}/disable`, {}),
  adminEnableAdmin: (id) => post(`/api/admin/admins/${encodeURIComponent(id)}/enable`, {}),
  adminRemoveAdmin: (id) => post(`/api/admin/admins/${encodeURIComponent(id)}/remove`, {}),
};
