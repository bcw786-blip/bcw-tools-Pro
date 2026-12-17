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
import { adminDashboardScreen, adminUserListScreen } from "./screens/admin.js";
import { api } from "./api.js";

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
function applyTagline() {
  for (const id of ["tagline", "tagline-footer"]) {
    const node = document.getElementById(id);
    if (node) node.textContent = t("tagline");
  }
}
languageSelect.addEventListener("change", () => {
  setLanguage(languageSelect.value);
  applyTagline();
  announce(t("language"));
  nav.rerender();
});

setLanguage(getLanguage());
applyTagline();
if (store.adminToken) ctx.openDashboard();
else ctx.openLogin();

// ---- New approval request alerts (while BCW Admin is open) ----
// Polls the waiting count every 60 seconds. When it increases, the owner
// hears an announcement and sees a one-swipe banner button above the
// screen; the page title shows the count too. (Real notification-shade
// push needs Firebase/FCM + a new Admin APK; the server also emails the
// owner for every new verified request, which does reach the shade.)
const waitingBanner = document.createElement("button");
waitingBanner.type = "button";
waitingBanner.className = "waiting-banner";
waitingBanner.hidden = true;
waitingBanner.setAttribute("role", "status");
waitingBanner.setAttribute("aria-live", "polite");
waitingBanner.addEventListener("click", () => {
  nav.show((c) => adminUserListScreen(c, "waiting", "Waiting for approval users"));
});
appRoot.before(waitingBanner);

let lastWaitingCount = null;
async function pollWaiting() {
  if (!store.adminToken || document.hidden) return;
  try {
    const data = await api.adminStats();
    const stats = (data && (data.stats || data.counts)) || data || {};
    const cats = stats.categories || {};
    const waiting = Number(cats.waiting ?? stats.waiting ?? stats.waitingUsers
      ?? stats.pendingUsers ?? 0) || 0;
    waitingBanner.hidden = waiting <= 0;
    if (waiting > 0) {
      waitingBanner.textContent =
        `${waiting} waiting for approval. Tap to review.`;
    }
    document.title = waiting > 0 ? `(${waiting}) BCW Admin` : "BCW Admin";
    if (lastWaitingCount !== null && waiting > lastWaitingCount) {
      announce(
        `New approval request. ${waiting} waiting for approval.`, true);
    }
    lastWaitingCount = waiting;
  } catch { /* silent: next poll retries; login screen handles 401 */ }
}
pollWaiting();
setInterval(pollWaiting, 60_000);
document.addEventListener("visibilitychange", () => {
  if (!document.hidden) pollWaiting();
});
