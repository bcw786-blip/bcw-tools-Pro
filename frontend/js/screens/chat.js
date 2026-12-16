// chat.js - text chat for approved users (2026-12-17).
// Public chat under the registration name + private "Message Admin team"
// thread. Accessibility rules:
//  - every message is ONE swipe stop: "Name, date time Pakistan time: text"
//  - own messages start with "You"
//  - new messages arrive by polling and are appended WITHOUT moving focus;
//    a polite announcement names the sender, nothing is stolen mid-read
//  - compose field and Send button have exact labels; result announced
import { el, button, heading, announce, field, formatDate } from "../ui.js";
import { api } from "../api.js";
import { t } from "../i18n.js";

const POLL_MS = 8000;

export function chatHubScreen(ctx, user = {}) {
  const adminBtn = button(t("messageAdminTeam"), () =>
    ctx.nav.show((c) => adminThreadScreen(c, user)), { id: "chat-admin-team" });
  // Unread admin replies join the button label (one swipe: name + count).
  api.chatSummary().then((data) => {
    const n = Number(data && data.unreadAdminReplies) || 0;
    if (n > 0) adminBtn.textContent = `${t("messageAdminTeam")}, ${n} ${t("unread")}`;
  }).catch(() => { /* label stays plain offline */ });
  return el("section", {}, [
    heading(t("chat")),
    el("p", { class: "hint", text: t("chatHint") }),
    button(t("publicChat"), () =>
      ctx.nav.show((c) => publicChatScreen(c, user)), { id: "chat-public", primary: true }),
    adminBtn,
    button(t("back"), () => ctx.nav.back()),
  ]);
}

function messageNode(m, { adminThread = false } = {}) {
  let who;
  if (adminThread) {
    who = m.senderType === "admin" ? t("adminTeam") : t("you");
  } else {
    who = m.mine ? `${t("you")}, ${m.name}` : m.name;
  }
  return el("p", {
    class: "detail-field chat-message",
    text: `${who}, ${formatDate(m.createdAt)}: ${m.body}`,
  });
}

// Shared list+compose behaviour for public chat and the admin thread.
// opts: title, emptyText, composeLabel, sendLabel, load(after/before), send(text)
function chatRoom(ctx, opts) {
  const listBox = el("div", {});
  const status = el("p", { class: "hint", role: "status" });
  const olderBtn = button(t("loadOlderMessages"), () => loadOlder());
  olderBtn.hidden = true;
  const compose = el("textarea", { rows: "3", maxlength: "1000" });
  const sendBtn = button(opts.sendLabel, () => send(), { primary: true });
  const notice = el("p", { class: "error", role: "alert" });
  notice.hidden = true;

  const seen = new Set();
  let firstSeq = null;
  let lastSeq = 0;
  let hasOlder = false;
  let stopped = false;

  function appendMessages(messages, { announceNew = false } = {}) {
    const fresh = (messages || []).filter((m) => !seen.has(m.id));
    for (const m of fresh) {
      seen.add(m.id);
      if (firstSeq === null || m.seq < firstSeq) firstSeq = m.seq;
      if (m.seq > lastSeq) lastSeq = m.seq;
      listBox.append(messageNode(m, opts));
    }
    if (fresh.length) {
      const empty = listBox.querySelector(".chat-empty");
      if (empty) empty.remove();
      if (announceNew) {
        const last = fresh[fresh.length - 1];
        const who = opts.adminThread
          ? (last.senderType === "admin" ? t("adminTeam") : t("you"))
          : (last.mine ? t("you") : last.name);
        announce(`${t("newMessageFrom")} ${who}`);
      }
    }
    return fresh.length;
  }

  function showEmptyIfNeeded() {
    if (!seen.size && !listBox.querySelector(".chat-empty")) {
      listBox.append(el("p", { class: "detail-field chat-empty", text: opts.emptyText }));
    }
  }

  async function loadInitial() {
    status.textContent = t("loading");
    try {
      const data = await opts.load({});
      if (stopped) return;
      appendMessages(data.messages);
      hasOlder = Boolean(data.hasOlder);
      olderBtn.hidden = !hasOlder;
      if (data.muted && opts.publicRoom) setMuted();
      showEmptyIfNeeded();
      status.textContent = "";
    } catch (e) {
      if (stopped) return;
      status.className = "error";
      status.textContent = e.message || t("errorGeneric");
      announce(status.textContent, true);
    }
  }

  async function loadOlder() {
    if (!hasOlder || firstSeq === null) return;
    olderBtn.disabled = true;
    try {
      const data = await opts.load({ before: firstSeq });
      const fresh = (data.messages || []).filter((m) => !seen.has(m.id));
      const nodes = fresh.map((m) => {
        seen.add(m.id);
        if (m.seq < firstSeq) firstSeq = m.seq;
        return messageNode(m, opts);
      });
      listBox.prepend(...nodes);
      hasOlder = Boolean(data.hasOlder);
      olderBtn.hidden = !hasOlder;
      announce(`${fresh.length} ${t("olderMessagesLoaded")}`);
    } catch (e) {
      announce(e.message || t("errorGeneric"), true);
    } finally {
      olderBtn.disabled = false;
    }
  }

  async function poll() {
    if (stopped || document.hidden || !lastSeq) return;
    try {
      const data = await opts.load({ after: lastSeq });
      if (stopped) return;
      appendMessages(data.messages, { announceNew: true });
      if (data.muted && opts.publicRoom) setMuted();
    } catch { /* silent: next poll retries, focus never moves */ }
  }

  function setMuted() {
    notice.textContent = t("chatMutedNotice");
    notice.hidden = false;
    compose.disabled = true;
    sendBtn.disabled = true;
  }

  async function send() {
    const text = compose.value.trim();
    if (!text) { announce(t("writeMessageFirst"), true); compose.focus(); return; }
    sendBtn.disabled = true;
    try {
      const data = await opts.send(text);
      compose.value = "";
      if (data && data.message) appendMessages([data.message]);
      status.className = "success";
      status.textContent = t("messageSent");
      announce(t("messageSent"));
      compose.focus();
    } catch (e) {
      status.className = "error";
      status.textContent = e.message || t("errorGeneric");
      announce(status.textContent, true);
      if (e.code === "chat_muted" && opts.publicRoom) setMuted();
    } finally {
      if (!compose.disabled) sendBtn.disabled = false;
    }
  }

  const node = el("section", {}, [
    heading(opts.title),
    el("p", { class: "hint", text: opts.hint }),
    olderBtn,
    listBox,
    notice,
    field(opts.composeLabel, compose, t("messageMaxHint")),
    sendBtn,
    status,
    button(t("back"), () => ctx.nav.back()),
  ]);
  loadInitial();
  const timer = setInterval(poll, POLL_MS);
  node._cleanup = () => { stopped = true; clearInterval(timer); };
  return node;
}

export function publicChatScreen(ctx, user = {}) {
  return chatRoom(ctx, {
    title: t("publicChat"),
    hint: t("publicChatHint"),
    emptyText: t("publicChatEmpty"),
    composeLabel: t("writePublicMessage"),
    sendLabel: t("sendMessage"),
    publicRoom: true,
    load: (q) => api.publicChat(q),
    send: (text) => api.sendPublicChat(text),
  });
}

export function adminThreadScreen(ctx, user = {}) {
  return chatRoom(ctx, {
    title: t("messageAdminTeam"),
    hint: t("adminThreadHint"),
    emptyText: t("adminThreadEmpty"),
    composeLabel: t("writeAdminMessage"),
    sendLabel: t("sendMessage"),
    adminThread: true,
    load: (q) => api.adminThread(q),
    send: (text) => api.sendAdminThread(text),
  });
}
