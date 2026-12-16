// chat-admin.js - BCW Admin chat section (private app only, 2026-12-17).
// Gated by the chatModeration right (owner always); server enforces too.
//  - Admin team messages: one swipe per user thread (name, last time,
//    unread count), tap opens the thread, reply box at the end
//  - Public chat moderation: delete any message, mute/unmute its author
//  - every message is ONE swipe stop; polling appends without moving focus
import { el, button, heading, announce, field, formatDate } from "../../../frontend/js/ui.js";
import { api } from "../api.js";
import { store } from "../store.js";
import { t } from "../../../frontend/js/i18n.js";

const POLL_MS = 10000;

function errorText(e) { return (e && e.message) || t("errorGeneric"); }

export function chatAdminHubScreen(ctx) {
  const threadsBtn = button(t("adminTeamMessages"), () =>
    ctx.nav.show((c) => chatThreadsScreen(c)), { id: "admin-chat-threads", primary: true });
  api.adminChatThreads().then((data) => {
    const n = Number(data && data.unreadTotal) || 0;
    if (n > 0) threadsBtn.textContent = `${t("adminTeamMessages")}, ${n} ${t("unread")}`;
  }).catch(() => { /* plain label offline */ });
  return el("section", {}, [
    heading(t("chat")),
    threadsBtn,
    button(t("publicChatModeration"), () =>
      ctx.nav.show((c) => publicChatModerationScreen(c)), { id: "admin-chat-public" }),
    button(t("back"), () => ctx.nav.back()),
  ]);
}

export function chatThreadsScreen(ctx) {
  const listBox = el("div", {}, el("p", { text: t("loading") }));
  const status = el("p", { class: "hint", role: "status" });
  let stopped = false;

  async function load(announceIt = false) {
    try {
      const data = await api.adminChatThreads();
      if (stopped) return;
      const threads = (data && data.threads) || [];
      if (!threads.length) {
        listBox.replaceChildren(el("p", {
          class: "detail-field", text: t("noAdminMessages"),
        }));
      } else {
        const ul = el("ul", { class: "plain-list" });
        for (const th of threads) {
          const label = `${th.name}, ${t("lastMessage")} ${formatDate(th.lastMessageAt)}`
            + (th.unread ? `, ${th.unread} ${t("unread")}` : "")
            + (th.muted ? `, ${t("mutedInPublicChat")}` : "");
          const li = el("li");
          li.append(button(label, () =>
            ctx.nav.show((c) => chatThreadScreen(c, th))));
          ul.append(li);
        }
        listBox.replaceChildren(ul);
      }
      if (announceIt) announce(`${threads.length} ${t("adminTeamMessages")}`);
    } catch (e) {
      if (stopped) return;
      status.className = "error";
      status.textContent = errorText(e);
      announce(status.textContent, true);
    }
  }

  const node = el("section", {}, [
    heading(t("adminTeamMessages")),
    listBox,
    button(t("refreshMessages"), () => load(true)),
    status,
    button(t("back"), () => ctx.nav.back()),
  ]);
  load();
  const timer = setInterval(() => { if (!document.hidden) load(); }, 30000);
  node._cleanup = () => { stopped = true; clearInterval(timer); };
  return node;
}

function threadMessageNode(m, userName) {
  const who = m.senderType === "admin" ? t("adminTeam") : userName;
  return el("p", {
    class: "detail-field chat-message",
    text: `${who}, ${formatDate(m.createdAt)}: ${m.body}`,
  });
}

export function chatThreadScreen(ctx, thread) {
  const userId = thread.userId;
  const userName = thread.name || "Member";
  let muted = Boolean(thread.muted);
  const listBox = el("div", {});
  const status = el("p", { class: "hint", role: "status" });
  const olderBtn = button(t("loadOlderMessages"), () => loadOlder());
  olderBtn.hidden = true;
  const reply = el("textarea", { rows: "3", maxlength: "1000" });
  const sendBtn = button(`${t("sendReply")}, ${userName}`, () => send(), { primary: true });
  const muteBtn = button("", () => toggleMute(), { danger: true });
  function paintMute() {
    muteBtn.textContent = muted
      ? `${t("unmuteInPublicChat")}, ${userName}`
      : `${t("muteInPublicChat")}, ${userName}`;
  }
  paintMute();

  const seen = new Set();
  let firstSeq = null;
  let lastSeq = 0;
  let hasOlder = false;
  let stopped = false;

  function appendMessages(messages, announceNew = false) {
    const fresh = (messages || []).filter((m) => !seen.has(m.id));
    for (const m of fresh) {
      seen.add(m.id);
      if (firstSeq === null || m.seq < firstSeq) firstSeq = m.seq;
      if (m.seq > lastSeq) lastSeq = m.seq;
      listBox.append(threadMessageNode(m, userName));
    }
    if (fresh.length) {
      const empty = listBox.querySelector(".chat-empty");
      if (empty) empty.remove();
      if (announceNew && fresh.some((m) => m.senderType === "user")) {
        announce(`${t("newMessageFrom")} ${userName}`);
      }
    }
  }

  async function loadInitial() {
    status.textContent = t("loading");
    try {
      const data = await api.adminChatThread(userId, {});
      if (stopped) return;
      appendMessages(data.messages);
      hasOlder = Boolean(data.hasOlder);
      olderBtn.hidden = !hasOlder;
      muted = Boolean(data.muted);
      paintMute();
      if (!seen.size) {
        listBox.append(el("p", { class: "detail-field chat-empty", text: t("noAdminMessages") }));
      }
      status.textContent = "";
    } catch (e) {
      if (stopped) return;
      status.className = "error";
      status.textContent = errorText(e);
      announce(status.textContent, true);
    }
  }

  async function loadOlder() {
    if (!hasOlder || firstSeq === null) return;
    olderBtn.disabled = true;
    try {
      const data = await api.adminChatThread(userId, { before: firstSeq });
      const fresh = (data.messages || []).filter((m) => !seen.has(m.id));
      const nodes = fresh.map((m) => {
        seen.add(m.id);
        if (m.seq < firstSeq) firstSeq = m.seq;
        return threadMessageNode(m, userName);
      });
      listBox.prepend(...nodes);
      hasOlder = Boolean(data.hasOlder);
      olderBtn.hidden = !hasOlder;
      announce(`${fresh.length} ${t("olderMessagesLoaded")}`);
    } catch (e) {
      announce(errorText(e), true);
    } finally {
      olderBtn.disabled = false;
    }
  }

  async function poll() {
    if (stopped || document.hidden || !lastSeq) return;
    try {
      const data = await api.adminChatThread(userId, { after: lastSeq });
      if (!stopped) appendMessages(data.messages, true);
    } catch { /* silent retry */ }
  }

  async function send() {
    const text = reply.value.trim();
    if (!text) { announce(t("writeMessageFirst"), true); reply.focus(); return; }
    sendBtn.disabled = true;
    try {
      const data = await api.adminChatReply(userId, text);
      reply.value = "";
      if (data && data.message) appendMessages([data.message]);
      status.className = "success";
      status.textContent = t("messageSent");
      announce(t("messageSent"));
      reply.focus();
    } catch (e) {
      status.className = "error";
      status.textContent = errorText(e);
      announce(status.textContent, true);
    } finally {
      sendBtn.disabled = false;
    }
  }

  async function toggleMute() {
    muteBtn.disabled = true;
    try {
      const data = muted
        ? await api.adminChatUnmute(userId)
        : await api.adminChatMute(userId);
      muted = Boolean(data.muted);
      paintMute();
      status.className = "success";
      status.textContent = data.message || "";
      announce(status.textContent);
    } catch (e) {
      announce(errorText(e), true);
    } finally {
      muteBtn.disabled = false;
    }
  }

  const node = el("section", {}, [
    heading(userName),
    olderBtn,
    listBox,
    field(`${t("replyTo")} ${userName}`, reply, t("messageMaxHint")),
    sendBtn,
    muteBtn,
    status,
    button(t("back"), () => ctx.nav.back()),
  ]);
  loadInitial();
  const timer = setInterval(poll, POLL_MS);
  node._cleanup = () => { stopped = true; clearInterval(timer); };
  return node;
}

export function publicChatModerationScreen(ctx) {
  const listBox = el("div", {});
  const status = el("p", { class: "hint", role: "status" });
  const olderBtn = button(t("loadOlderMessages"), () => loadOlder());
  olderBtn.hidden = true;
  const seen = new Set();
  let firstSeq = null;
  let lastSeq = 0;
  let hasOlder = false;
  let stopped = false;

  function messageBlock(m) {
    const wrap = el("div", { class: "card" });
    wrap.append(el("p", {
      class: "detail-field chat-message",
      text: `${m.name}${m.muted ? `, ${t("mutedInPublicChat")}` : ""}, `
        + `${formatDate(m.createdAt)}: ${m.body}`,
    }));
    const delBtn = button(`${t("deleteMessageFrom")} ${m.name}`, async () => {
      if (delBtn.dataset.armed !== "1") {
        delBtn.dataset.armed = "1";
        delBtn.textContent = `${t("confirmDeleteMessage")}, ${m.name}`;
        announce(delBtn.textContent);
        return;
      }
      delBtn.disabled = true;
      try {
        await api.adminChatDeletePublic(m.id);
        wrap.remove();
        announce(t("messageDeleted"));
      } catch (e) {
        delBtn.disabled = false;
        announce(errorText(e), true);
      }
    }, { danger: true });
    wrap.append(delBtn);
    const muteBtn = button(
      m.muted ? `${t("unmuteInPublicChat")}, ${m.name}` : `${t("muteInPublicChat")}, ${m.name}`,
      async () => {
        muteBtn.disabled = true;
        try {
          const data = m.muted
            ? await api.adminChatUnmute(m.userId)
            : await api.adminChatMute(m.userId);
          m.muted = Boolean(data.muted);
          muteBtn.textContent = m.muted
            ? `${t("unmuteInPublicChat")}, ${m.name}`
            : `${t("muteInPublicChat")}, ${m.name}`;
          announce(data.message || muteBtn.textContent);
        } catch (e) {
          announce(errorText(e), true);
        } finally {
          muteBtn.disabled = false;
        }
      });
    wrap.append(muteBtn);
    return wrap;
  }

  function appendMessages(messages, announceNew = false) {
    const fresh = (messages || []).filter((m) => !seen.has(m.id));
    for (const m of fresh) {
      seen.add(m.id);
      if (firstSeq === null || m.seq < firstSeq) firstSeq = m.seq;
      if (m.seq > lastSeq) lastSeq = m.seq;
      listBox.append(messageBlock(m));
    }
    if (fresh.length) {
      const empty = listBox.querySelector(".chat-empty");
      if (empty) empty.remove();
      if (announceNew) announce(`${t("newMessageFrom")} ${fresh[fresh.length - 1].name}`);
    }
  }

  async function loadInitial() {
    status.textContent = t("loading");
    try {
      const data = await api.adminPublicChat({});
      if (stopped) return;
      appendMessages(data.messages);
      hasOlder = Boolean(data.hasOlder);
      olderBtn.hidden = !hasOlder;
      if (!seen.size) {
        listBox.append(el("p", { class: "detail-field chat-empty", text: t("publicChatEmpty") }));
      }
      status.textContent = "";
    } catch (e) {
      if (stopped) return;
      status.className = "error";
      status.textContent = errorText(e);
      announce(status.textContent, true);
    }
  }

  async function loadOlder() {
    if (!hasOlder || firstSeq === null) return;
    olderBtn.disabled = true;
    try {
      const data = await api.adminPublicChat({ before: firstSeq });
      const fresh = (data.messages || []).filter((m) => !seen.has(m.id));
      const nodes = fresh.map((m) => {
        seen.add(m.id);
        if (m.seq < firstSeq) firstSeq = m.seq;
        return messageBlock(m);
      });
      listBox.prepend(...nodes);
      hasOlder = Boolean(data.hasOlder);
      olderBtn.hidden = !hasOlder;
      announce(`${fresh.length} ${t("olderMessagesLoaded")}`);
    } catch (e) {
      announce(errorText(e), true);
    } finally {
      olderBtn.disabled = false;
    }
  }

  async function poll() {
    if (stopped || document.hidden || !lastSeq) return;
    try {
      const data = await api.adminPublicChat({ after: lastSeq });
      if (!stopped) appendMessages(data.messages, true);
    } catch { /* silent retry */ }
  }

  const node = el("section", {}, [
    heading(t("publicChatModeration")),
    olderBtn,
    listBox,
    status,
    button(t("back"), () => ctx.nav.back()),
  ]);
  loadInitial();
  const timer = setInterval(poll, POLL_MS);
  node._cleanup = () => { stopped = true; clearInterval(timer); };
  return node;
}
