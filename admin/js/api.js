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
  adminUsers: ({ category = "waiting", search = "", page = 1,
      group = "", value = "" } = {}) => {
    const q = new URLSearchParams({ category, page: String(page) });
    if (search) q.set("search", search); // exact substring, sent as typed
    if (group) { q.set("group", group); q.set("value", value); }
    return request(`/api/admin/users?${q}`);
  },
  adminMemberCategories: () => request("/api/admin/member-categories"),
  adminApprove: (id) => post(`/api/admin/users/${encodeURIComponent(id)}/approve`, {}),
  adminBlock: (id, blocked = true) =>
    post(`/api/admin/users/${encodeURIComponent(id)}/${blocked ? "block" : "unblock"}`, {}),
  adminMarkEmailVerified: (id) =>
    post(`/api/admin/users/${encodeURIComponent(id)}/mark-email-verified`, {}),
  adminVisits: (page = 1, search = "") => {
    const q = new URLSearchParams({ page: String(page) });
    if (search) q.set("search", search); // exact substring, sent as typed
    return request(`/api/admin/visits?${q}`);
  },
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
  adminAddAdmin: (email, temporaryPassword, permissions, extraControlRights) =>
    post("/api/admin/admins", { email, temporaryPassword, permissions, extraControlRights }),
  adminSetAdminPermissions: (id, permissions, extraControlRights) =>
    post(`/api/admin/admins/${encodeURIComponent(id)}/permissions`, { permissions, extraControlRights }),
  adminResetAdminPassword: (id, temporaryPassword) =>
    post(`/api/admin/admins/${encodeURIComponent(id)}/reset-password`, { temporaryPassword }),
  adminDisableAdmin: (id) => post(`/api/admin/admins/${encodeURIComponent(id)}/disable`, {}),
  adminEnableAdmin: (id) => post(`/api/admin/admins/${encodeURIComponent(id)}/enable`, {}),
  // Chat (chatModeration right; backend enforces)
  adminChatThreads: () => request("/api/admin/chat/threads"),
  adminChatThread: (userId, q = {}) => {
    const p = new URLSearchParams();
    if (q.after) p.set("after", String(q.after));
    if (q.before) p.set("before", String(q.before));
    const qs = p.toString();
    return request(`/api/admin/chat/threads/${encodeURIComponent(userId)}${qs ? "?" + qs : ""}`);
  },
  adminChatReply: (userId, body) =>
    post(`/api/admin/chat/threads/${encodeURIComponent(userId)}/reply`, { body }),
  adminPublicChat: (q = {}) => {
    const p = new URLSearchParams();
    if (q.after) p.set("after", String(q.after));
    if (q.before) p.set("before", String(q.before));
    const qs = p.toString();
    return request(`/api/admin/chat/public${qs ? "?" + qs : ""}`);
  },
  adminChatDeletePublic: (messageId) =>
    post(`/api/admin/chat/public/${encodeURIComponent(messageId)}/delete`, {}),
  adminChatMute: (userId) =>
    post(`/api/admin/chat/users/${encodeURIComponent(userId)}/mute`, {}),
  adminChatUnmute: (userId) =>
    post(`/api/admin/chat/users/${encodeURIComponent(userId)}/unmute`, {}),
  adminRemoveAdmin: (id) => post(`/api/admin/admins/${encodeURIComponent(id)}/remove`, {}),
};
