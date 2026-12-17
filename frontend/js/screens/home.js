// home.js - after approval. Order is fixed and deliberate:
//   1. Tools (16) first - each tool one swipe stop, name + description
//   2. YouTube channel: subscribe + latest videos (backend /api/videos,
//      with a plain channel link as fallback when that fails or is empty)
//   3. Account
import { el, button, heading, announce, field, textInput } from "../ui.js";
import { api } from "../api.js";
import { store } from "../store.js";
import { t, getLanguage } from "../i18n.js";
import { locationChoice, requestGpsOnce, declineLocation } from "../device.js";
import { TOOLS, toolName, toolDescription } from "../tools/registry.js";
import { chatHubScreen } from "./chat.js";

export const CHANNEL_URL = "https://www.youtube.com/@blindcommunicationworld";

export function homeScreen(ctx, user = {}) {
  const lang = getLanguage();
  const homeHeading = heading("BCW Tools Pro");
  const children = [homeHeading];

  // One-time location ask for existing approved users who were never asked
  // (they registered/logged in before the register-screen ask existed, or
  // never chose there). Home is fully usable underneath; choosing either
  // button removes this and the choice is remembered, so it is asked once.
  // Declining never blocks the app (approximate connection city is used);
  // it can be changed later in the Permission Centre tool.
  if (!locationChoice()) {
    const locNodes = [];
    const finish = (message) => {
      locNodes.forEach((n) => n.remove());
      announce(message);
      homeHeading.focus({ preventScroll: false });
    };
    const shareBtn = button(t("shareLocation"), async () => {
      shareBtn.disabled = true; noBtn.disabled = true;
      announce(t("loading"));
      try {
        const gps = await requestGpsOnce();
        // Send the GPS city to the server now (POST /api/me/city already
        // stores gpsCity/gpsLat/gpsLng on the user). If sending fails, the
        // GPS stays stored on the phone and is resent with the next visit
        // record and login, so the city still reaches the server.
        try { await api.updateCity(gps); } catch { /* resent on next open/login */ }
        finish(t("locationShared"));
      } catch {
        declineLocation(); // same as register: a refusal/failure is remembered
        finish(t("locationDeclined"));
      }
    }, { primary: true });
    const noBtn = button(t("noLocation"), () => {
      declineLocation();
      finish(t("locationDeclined"));
    });
    locNodes.push(el("p", { class: "hint", text: t("locationWhy") }), shareBtn, noBtn);
    children.push(...locNodes);
  }

  // 0) Chat first (two buttons only, so members find it without swiping
  //    through all 16 tools): public chat + message the admin team.
  children.push(el("h3", { text: t("chat") }));
  const chatBtn = button(t("chat"), () =>
    ctx.nav.show((c) => chatHubScreen(c, user)), { id: "home-chat", primary: true });
  children.push(chatBtn);
  api.chatSummary().then((data) => {
    const n = Number(data && data.unreadAdminReplies) || 0;
    if (n > 0) chatBtn.textContent = `${t("chat")}, ${n} ${t("unread")}`;
  }).catch(() => { /* plain label offline */ });

  // 1) Tools.
  children.push(el("h3", { text: `${t("tools")}, ${TOOLS.length}` }));
  const toolList = el("ul", { class: "plain-list" });
  for (const tool of TOOLS) {
    const name = toolName(tool, lang);
    const desc = toolDescription(tool, lang);
    const li = el("li");
    // aria-label carries name + description so one swipe speaks both.
    li.append(button(`${name}. ${desc}`,
      () => ctx.nav.show((c) => tool.render(c)),
      { id: `tool-${tool.id}`, visible: `${name} — ${desc}` }));
    toolList.append(li);
  }
  children.push(toolList);

  // 2) YouTube channel.
  children.push(el("h3", { text: t("youtube") }));
  children.push(el("p", {
    class: "detail-field",
    text: "Blind Communication World, @blindcommunicationworld",
  }));
  children.push(el("a", {
    class: "btn btn-primary", href: `${CHANNEL_URL}?sub_confirmation=1`,
    target: "_blank", rel: "noopener",
    text: t("subscribe"),
  }));
  const videosBox = el("div", {}, el("p", { text: t("loading") }));
  children.push(el("h3", { text: t("latestVideos") }), videosBox);
  (async () => {
    let videos = [];
    try {
      const data = await api.videos();
      videos = (data && (data.videos || data.items)) || (Array.isArray(data) ? data : []);
    } catch { videos = []; }
    if (!videos.length) {
      // Fallback: never a dead end, always the channel's videos page.
      videosBox.replaceChildren(el("a", {
        class: "btn", href: `${CHANNEL_URL}/videos`, target: "_blank", rel: "noopener",
        text: t("watchOnYoutube"),
      }));
      return;
    }
    const ul = el("ul", { class: "plain-list" });
    for (const v of videos.slice(0, 10)) {
      const title = v.title || "Video";
      const url = v.url || (v.id ? `https://www.youtube.com/watch?v=${v.id}` : `${CHANNEL_URL}/videos`);
      const li = el("li");
      li.append(el("a", {
        class: "btn", href: url, target: "_blank", rel: "noopener",
        text: `${title}${v.publishedAt ? ", " + new Date(v.publishedAt).toLocaleDateString() : ""}`,
      }));
      ul.append(li);
    }
    videosBox.replaceChildren(ul);
  })();

  // 3) Account.
  children.push(el("h3", { text: t("account") }));
  if (user.name || user.email) {
    children.push(el("p", {
      class: "detail-field",
      text: `${t("loggedInAs")}: ${user.name || ""}${user.email ? ", " + user.email : ""}`,
    }));
  }
  const cityInput = textInput({ autocomplete: "address-level2" });
  cityInput.value = user.userCity || "";
  children.push(field(t("yourCity"), cityInput));
  children.push(button(t("save"), async () => {
    try {
      await api.updateCity({ city: cityInput.value.trim() });
      announce(t("save"));
    } catch (e) { announce(e.message || t("errorGeneric"), true); }
  }));
  children.push(button(t("logout"), () => {
    store.clearUser();
    announce(t("logout"));
    ctx.openLogin();
  }));
  return el("section", {}, children);
}
