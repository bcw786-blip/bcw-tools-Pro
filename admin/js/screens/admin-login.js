// admin-login.js - first screen of the private BCW Admin app.
// This app is only for the owner; it is never given to public users.
// Email + password, plus recovery with the admin's own recovery key.
// The recovery key is typed here only; it is never stored by the frontend.
import { el, button, heading, field, textInput, announce } from "../../../frontend/js/ui.js";
import { api } from "../api.js";
import { store } from "../store.js";
import { t } from "../../../frontend/js/i18n.js";
import { adminDashboardScreen } from "./admin.js";

export function adminLoginScreen(ctx) {
  const status = el("p", { class: "hint", role: "status" });
  const fail = (e) => {
    status.className = "error";
    status.textContent = e.message || t("errorGeneric");
    announce(status.textContent, true);
  };
  const email = textInput({ type: "email", autocomplete: "email", inputmode: "email" });
  const password = textInput({ type: "password", autocomplete: "current-password" });
  const loginBtn = button(t("adminLogin"), async () => {
    if (!email.value.trim() || !password.value) { fail(new Error(`${t("adminEmail")}. ${t("adminPassword")}.`)); return; }
    loginBtn.disabled = true;
    try {
      const data = await api.adminLogin(email.value.trim(), password.value);
      if (data && data.token) store.adminToken = data.token;
      ctx.nav.reset((c) => adminDashboardScreen(c));
    } catch (e) { fail(e); } finally { loginBtn.disabled = false; }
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
        status.className = "success";
        status.textContent = t("setAdminPassword");
        announce(status.textContent);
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
