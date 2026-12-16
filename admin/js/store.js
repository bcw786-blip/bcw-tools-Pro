// store.js - remembered admin login for the private BCW Admin app.
// The token lives in localStorage so the owner's phone is recognised on
// reopen. No admin password or recovery key is ever stored here.
const KEY = "bcw_admin_token";
const ROLE_KEY = "bcw_admin_role";
const EMAIL_KEY = "bcw_admin_email";
const PERMS_KEY = "bcw_admin_permissions";
export const store = {
  get adminToken() { return localStorage.getItem(KEY) || ""; },
  set adminToken(v) { v ? localStorage.setItem(KEY, v) : localStorage.removeItem(KEY); },
  get adminRole() { return localStorage.getItem(ROLE_KEY) || ""; },
  set adminRole(v) { v ? localStorage.setItem(ROLE_KEY, v) : localStorage.removeItem(ROLE_KEY); },
  get adminEmail() { return localStorage.getItem(EMAIL_KEY) || ""; },
  set adminEmail(v) { v ? localStorage.setItem(EMAIL_KEY, v) : localStorage.removeItem(EMAIL_KEY); },
  get adminPermissions() {
    try { return JSON.parse(localStorage.getItem(PERMS_KEY) || "null"); }
    catch { return null; }
  },
  set adminPermissions(v) {
    v ? localStorage.setItem(PERMS_KEY, JSON.stringify(v))
      : localStorage.removeItem(PERMS_KEY);
  },
  // Owner always has every right; team admin rights come from the server
  // (adminMe) and are refreshed on dashboard load. Server enforces too.
  can(key) {
    if (this.adminRole === "owner") return true;
    const p = this.adminPermissions;
    return Boolean(p && p[key]);
  },
  clearAdmin() {
    this.adminToken = ""; this.adminRole = ""; this.adminEmail = "";
    this.adminPermissions = null;
  },
};
