// admin-login.js - first screen of the private BCW Admin app.
// This app is only for the owner; it is never given to public users.
// Before first setup it shows the one-time setup form (setup code +
// owner's own admin password + owner's own recovery key). After setup
// that form never appears again: only email + password login, plus
// recovery with the admin's own recovery key. Secrets typed here go
// only to the backend; the frontend never stores password/key/code.
import { el, button, heading, field, textInput, announce } from "../../../frontend/js/ui.js";
import { api } from "../api.js";
import { store } from "../store.js";
import { t } from "../../../frontend/js/i18n.js";
import { adminDashboardScreen } from "./admin.js";

export async function adminLoginScreen(ctx, notice = "") {
  const status = el("p", {
    class: notice ? "success" : "hint", role: "status", text: notice || undefined,
  });
  const fail = (e) => {
    status.className = "error";
    status.textContent = e.message || t("errorGeneric");
    announce(status.textContent, true);
  };
  const succeed = (message) => {
    status.className = "success";
    status.textContent = message;
    announce(message);
  };

  // Ask the backend whether first-time setup is still open. If the
  // check itself fails (offline), fall back to the normal login form.
  let needsSetup = false;
  let setupEmail = "";
  try {
    const data = await api.adminSetupStatus();
    needsSetup = Boolean(data && data.needsSetup);
    setupEmail = (data && data.adminEmail) || "";
  } catch { /* login form below still works once setup exists */ }

  if (needsSetup) {
    const code = textInput({ type: "text", autocomplete: "off" });
    const email = textInput({
      type: "email", autocomplete: "email", inputmode: "email", value: setupEmail,
    });
    const password = textInput({ type: "password", autocomplete: "new-password" });
    const password2 = textInput({ type: "password", autocomplete: "new-password" });
    const recovery = textInput({ type: "password", autocomplete: "off" });
    const recovery2 = textInput({ type: "password", autocomplete: "off" });
    const setupBtn = button(t("setupSave"), async () => {
      if (!code.value.trim() || !email.value.trim() || !password.value || !recovery.value) {
        fail(new Error(
          `${t("setupCode")}. ${t("adminEmail")}. ${t("newAdminPassword")}. ${t("ownRecoveryKey")}.`));
        return;
      }
      if (password.value !== password2.value) { fail(new Error(t("passwordMismatch"))); return; }
      if (recovery.value !== recovery2.value) { fail(new Error(t("recoveryMismatch"))); return; }
      setupBtn.disabled = true;
      try {
        await api.adminSetup({
          setupToken: code.value.trim(),
          email: email.value.trim(),
          password: password.value,
          recoveryKey: recovery.value,
        });
        code.value = ""; password.value = ""; password2.value = "";
        recovery.value = ""; recovery2.value = "";
        // Setup is now permanently locked on the backend. Go to the
        // normal admin login so the owner signs in with what he set.
        ctx.nav.reset((c) => adminLoginScreen(c, t("setupDone")));
      } catch (e) { fail(e); } finally { setupBtn.disabled = false; }
    }, { primary: true });

    return el("section", {}, [
      heading(t("adminPanel")),
      el("h3", { text: t("adminSetup") }),
      el("p", { class: "hint", text: t("adminSetupHint") }),
      field(t("setupCode"), code),
      field(t("adminEmail"), email),
      field(t("newAdminPassword"), password),
      field(t("repeatAdminPassword"), password2),
      field(t("ownRecoveryKey"), recovery, t("recoveryKeyHint")),
      field(t("repeatRecoveryKey"), recovery2),
      status, setupBtn,
    ]);
  }

  const email = textInput({ type: "email", autocomplete: "email", inputmode: "email" });
  const password = textInput({ type: "password", autocomplete: "current-password" });
  const loginBtn = button(t("adminLogin"), async () => {
    if (!email.value.trim() || !password.value) { fail(new Error(`${t("adminEmail")}. ${t("adminPassword")}.`)); return; }
    loginBtn.disabled = true;
    try {
      const data = await api.adminLogin(email.value.trim(), password.value);
      if (data && data.token) store.adminToken = data.token;
      if (data) { store.adminRole = data.role || ""; store.adminEmail = data.email || ""; }
      if (data && data.mustChangePassword) {
        ctx.nav.reset((c) => adminForcedPasswordScreen(c));
      } else {
        ctx.nav.reset((c) => adminDashboardScreen(c));
      }
    } catch (e) {
      fail(e);
      // Backend says setup is still open (e.g. status check was offline):
      // reload this screen so the setup form appears.
      if (e && e.data && e.data.needsSetup) {
        ctx.nav.reset((c) => adminLoginScreen(c));
      }
    } finally { loginBtn.disabled = false; }
  }, { primary: true });

  // Recovery: recovery key + new password (separate cluster, own heading).
  const recEmail = textInput({ type: "email", autocomplete: "email", inputmode: "email" });
  const recKey = textInput({ type: "password", autocomplete: "off" });
  const recPassword = textInput({ type: "password", autocomplete: "new-password" });
  const recBtn = button(t("setAdminPassword"), async () => {
    if (!recEmail.value.trim() || !recKey.value || !recPassword.value) {
      fail(new Error(`${t("adminEmail")}. ${t("recoveryKey")}. ${t("newPassword")}.`)); return;
    }
    recBtn.disabled = true;
    try {
      const data = await api.adminRecover(recEmail.value.trim(), recKey.value, recPassword.value);
      recKey.value = ""; recPassword.value = "";
      if (data && data.token) {
        store.adminToken = data.token;
        ctx.nav.reset((c) => adminDashboardScreen(c));
      } else {
        succeed(t("setAdminPassword"));
      }
    } catch (e) { fail(e); } finally { recBtn.disabled = false; }
  });

  return el("section", {}, [
    heading(t("adminPanel")),
    el("h3", { text: t("adminLogin") }),
    field(t("adminEmail"), email),
    field(t("adminPassword"), password),
    status, loginBtn,
    el("h3", { text: t("adminRecovery") }),
    el("p", { class: "hint", text: t("recoverHint") }),
    field(t("adminEmail"), recEmail),
    field(t("recoveryKey"), recKey),
    field(t("newPassword"), recPassword),
    recBtn,
  ]);
}

// Forced first-login step for a team admin on a temporary password:
// set their own new password (and optionally their own recovery key)
// before the dashboard opens. The backend blocks every other admin
// endpoint until this is done.
export function adminForcedPasswordScreen(ctx) {
  const status = el("p", { class: "hint", role: "status" });
  const fail = (e) => {
    status.className = "error";
    status.textContent = e.message || t("errorGeneric");
    announce(status.textContent, true);
  };
  const current = textInput({ type: "password", autocomplete: "current-password" });
  const password = textInput({ type: "password", autocomplete: "new-password" });
  const password2 = textInput({ type: "password", autocomplete: "new-password" });
  const recovery = textInput({ type: "password", autocomplete: "off" });
  const recovery2 = textInput({ type: "password", autocomplete: "off" });
  const saveBtn = button(t("saveOwnPassword"), async () => {
    if (!current.value || !password.value) {
      fail(new Error(`${t("currentTemporaryPassword")}. ${t("newAdminPassword")}.`));
      return;
    }
    if (password.value !== password2.value) { fail(new Error(t("passwordMismatch"))); return; }
    if (recovery.value && recovery.value !== recovery2.value) {
      fail(new Error(t("recoveryMismatch"))); return;
    }
    saveBtn.disabled = true;
    try {
      const payload = { currentPassword: current.value, newPassword: password.value };
      if (recovery.value) payload.recoveryKey = recovery.value;
      const data = await api.adminChangePassword(payload);
      if (data && data.token) store.adminToken = data.token;
      if (data) { store.adminRole = data.role || ""; store.adminEmail = data.email || ""; }
      current.value = ""; password.value = ""; password2.value = "";
      recovery.value = ""; recovery2.value = "";
      ctx.nav.reset((c) => adminDashboardScreen(c));
    } catch (e) { fail(e); } finally { saveBtn.disabled = false; }
  }, { primary: true });
  return el("section", {}, [
    heading(t("adminPanel")),
    el("h3", { text: t("setOwnPassword") }),
    el("p", { class: "hint", text: t("setOwnPasswordHint") }),
    field(t("currentTemporaryPassword"), current),
    field(t("newAdminPassword"), password),
    field(t("repeatAdminPassword"), password2),
    field(t("ownRecoveryKeyOptional"), recovery, t("recoveryKeyHint")),
    field(t("repeatRecoveryKey"), recovery2),
    status, saveBtn,
    button(t("adminLogin"), () => { store.clearAdmin(); ctx.openLogin(); }),
  ]);
}
