// main.js - app shell and router.
// Opens on login/register, or straight into the app when this phone is
// remembered (saved token + GET /api/me). Waiting users land on the
// auto-polling waiting screen; approved users land on Home (Tools first).
// Back returns focus to the control that opened the screen.
import { el, heading, announce } from "./ui.js";
import { api } from "./api.js";
import { store } from "./store.js";
import { deviceInfo, storedGps } from "./device.js";
import { t, getLanguage, setLanguage } from "./i18n.js";
import { loginScreen, routeAfterAuth } from "./screens/auth.js";
import { homeScreen } from "./screens/home.js";
import { TOOLS } from "./tools/registry.js";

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
  openHome(user) {
    const done = nav.reset((c) => homeScreen(c, user || {}));
    // Native shell deep link: #tool=<id> opens that tool directly
    // (File Manager / Audio Editor / Video Editor until native phase 2).
    const m = /#tool=([a-z-]+)/.exec(window.location.hash || "");
    if (m) {
      const tool = TOOLS.find((t) => t.id === m[1]);
      if (tool) done.then(() => nav.show((c) => tool.render(c)));
    }
    return done;
  },
  openLogin() { return nav.reset((c) => loginScreen(c)); },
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

async function boot() {
  setLanguage(getLanguage());
  applyTagline();
  // One visit record per browser session (visit counts).
  if (!store.visitRecorded) {
    store.visitRecorded = true;
    api.recordVisit({
      device: deviceInfo(), language: getLanguage(), ...(storedGps() || {}),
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
