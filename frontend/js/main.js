// main.js - app shell and router.
// Opens on login/register, or straight into the app when this phone is
// remembered (saved token + GET /api/me). Waiting users land on the
// auto-polling waiting screen; approved users land on Home (Tools first).
// Back returns focus to the control that opened the screen.
import { el, heading, announce } from "./ui.js";
import { api } from "./api.js";
import { store } from "./store.js";
import { deviceInfo } from "./device.js";
import { t, getLanguage, setLanguage } from "./i18n.js";
import { loginScreen, routeAfterAuth } from "./screens/auth.js";
import { homeScreen } from "./screens/home.js";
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
    if (!previous || !previous.render) return renderScreen((c) => loginScreen(c));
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
  openHome(user) { return nav.reset((c) => homeScreen(c, user || {})); },
  openLogin() { return nav.reset((c) => loginScreen(c)); },
  openAdminLogin() { return nav.reset((c) => adminLoginScreen(c)); },
};

// Language selector: switches the whole app, including RTL for Urdu/Arabic.
const languageSelect = document.getElementById("language-select");
languageSelect.addEventListener("change", () => {
  setLanguage(languageSelect.value);
  announce(t("language"));
  nav.rerender();
});

// Admin Panel button: always visible in the header, from any screen/phone.
document.getElementById("admin-panel-button").addEventListener("click", () => {
  if (store.adminToken) nav.show((c) => adminDashboardScreen(c));
  else nav.show((c) => adminLoginScreen(c));
});

async function boot() {
  setLanguage(getLanguage());
  // One visit record per browser session (admin "recent visits" / counts).
  if (!store.visitRecorded) {
    store.visitRecorded = true;
    api.recordVisit({
      device: deviceInfo(), language: getLanguage(), path: location.pathname,
    }).catch(() => { /* visits must never block opening the app */ });
  }
  if (!store.userToken) { ctx.openLogin(); return; }
  // Remembered login on this phone: confirm with the backend, then route
  // to Home / waiting / verify / blocked exactly as after a fresh login.
  await renderScreen(() => el("section", {}, [
    heading("BCW Tools Pro"), el("p", { text: t("loading") }),
  ]));
  try {
    const data = await api.me();
    routeAfterAuth(ctx, data);
  } catch (e) {
    if (e.status === 401) store.clearUser();
    ctx.openLogin();
    if (e.status !== 401) announce(e.message || t("errorGeneric"), true);
  }
}
boot();
