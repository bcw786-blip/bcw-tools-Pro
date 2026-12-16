// store.js - remembered login and small local state for the public app.
// Tokens live in localStorage so the same phone is recognised on reopen.
// No password or recovery key is ever stored here.
const KEYS = {
  userToken: "bcw_user_token",
  pendingEmail: "bcw_pending_email", // email awaiting verification / reset code
  visited: "bcw_visit_recorded_session",
};
export const store = {
  get userToken() { return localStorage.getItem(KEYS.userToken) || ""; },
  set userToken(v) { v ? localStorage.setItem(KEYS.userToken, v) : localStorage.removeItem(KEYS.userToken); },
  get pendingEmail() { return sessionStorage.getItem(KEYS.pendingEmail) || ""; },
  set pendingEmail(v) { v ? sessionStorage.setItem(KEYS.pendingEmail, v) : sessionStorage.removeItem(KEYS.pendingEmail); },
  get visitRecorded() { return sessionStorage.getItem(KEYS.visited) === "1"; },
  set visitRecorded(v) { v ? sessionStorage.setItem(KEYS.visited, "1") : sessionStorage.removeItem(KEYS.visited); },
  clearUser() { this.userToken = ""; this.pendingEmail = ""; },
};
