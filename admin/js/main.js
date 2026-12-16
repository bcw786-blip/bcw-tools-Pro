// main.js - BCW Admin app shell and router (private owner app only).
// Opens on the admin dashboard when this phone is remembered (saved admin
// token; the backend still checks it on every request), otherwise on the
// admin login + recovery screen. Back returns focus to the control that
// opened the screen.
import "./admin-i18n.js";
import { announce } from "../../frontend/js/ui.js";
import { store } from "./store.js";
import { t, getLanguage, setLanguage } from "../../frontend/js/i18n.js";
import { adminLoginScreen } from "./screens/admin-login.js";
import { adminDashboardScreen } from "./screens/admin.js";

const appRoot = document.getElementById("app");
let currentRender = null;
let currentNode = null;
const stack = []; // { render, returnFocusId }

async function renderScreen(render, { focusId = "" } = {}) {
  if (currentNode && currentNode._cleanup) {
    try { currentNode._cleanup(); } catch { /* cleanup must never block navigation */ }
  }
  currentRender = render;
  const node = await render(ctx);
  currentNode = node;
  appRoot.replaceChildren(node);
  const target = (focusId && document.getElementById(focusId))
    || node.querySelector(".screen-heading") || appRoot;
  target.focus({ preventScroll: false });
  window.scrollTo(0, 0);
}

const nav = {
  show(render) {
    stack.push({
      render: currentRender,
      returnFocusId: document.activeElement ? document.activeElement.id : "",
    });
    return renderScreen(render);
  },
  back() {
    const previous = stack.pop();
    if (!previous || !previous.render) return renderScreen((c) => adminLoginScreen(c));
    return renderScreen(previous.render, { focusId: previous.returnFocusId });
  },
  reset(render) {
    stack.length = 0;
    return renderScreen(render);
  },
  rerender() {
    if (currentRender) return renderScreen(currentRender);
  },
};

const ctx = {
  nav,
  openLogin() { return nav.reset((c) => adminLoginScreen(c)); },
  openDashboard() { return nav.reset((c) => adminDashboardScreen(c)); },
};

// Language selector: switches the whole app, including RTL for Urdu/Arabic.
const languageSelect = document.getElementById("language-select");
languageSelect.addEventListener("change", () => {
  setLanguage(languageSelect.value);
  announce(t("language"));
  nav.rerender();
});

setLanguage(getLanguage());
if (store.adminToken) ctx.openDashboard();
else ctx.openLogin();
