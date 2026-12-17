// store.js - remembered admin login for the private BCW Admin app.
// The token lives in localStorage so the owner's phone is recognised on
// reopen. No admin password or recovery key is ever stored here.
const KEY = "bcw_admin_token";
const ROLE_KEY = "bcw_admin_role";
const EMAIL_KEY = "bcw_admin_email";
export const store = {
  get adminToken() { return localStorage.getItem(KEY) || ""; },
  set adminToken(v) { v ? localStorage.setItem(KEY, v) : localStorage.removeItem(KEY); },
  get adminRole() { return localStorage.getItem(ROLE_KEY) || ""; },
  set adminRole(v) { v ? localStorage.setItem(ROLE_KEY, v) : localStorage.removeItem(ROLE_KEY); },
  get adminEmail() { return localStorage.getItem(EMAIL_KEY) || ""; },
  set adminEmail(v) { v ? localStorage.setItem(EMAIL_KEY, v) : localStorage.removeItem(EMAIL_KEY); },
  clearAdmin() { this.adminToken = ""; this.adminRole = ""; this.adminEmail = ""; },
};
