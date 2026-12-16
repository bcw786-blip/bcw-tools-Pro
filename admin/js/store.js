// store.js - remembered admin login for the private BCW Admin app.
// The token lives in localStorage so the owner's phone is recognised on
// reopen. No admin password or recovery key is ever stored here.
const KEY = "bcw_admin_token";
export const store = {
  get adminToken() { return localStorage.getItem(KEY) || ""; },
  set adminToken(v) { v ? localStorage.setItem(KEY, v) : localStorage.removeItem(KEY); },
  clearAdmin() { this.adminToken = ""; },
};
