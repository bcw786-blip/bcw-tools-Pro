// admin.js - BCW Admin dashboard (private owner app only), user categories/lists/detail, visits,
// announcements/settings, and setting a custom recovery key.
//
// TalkBack rules followed here (from the admin's own specification):
//  - each category is ONE swipe stop: "Waiting for approval users, 5"
//  - each user row is ONE stop: "Name, date, status", 20 per page
//  - user detail: every field is its own plain swipe stop,
//    NO per-field copy buttons; one "Copy full details" button only
//  - search is exact-substring only: typing 534 matches only a field that
//    contains 534 together, never 5...3...4 spread out. All fields searched.
import { el, button, heading, field, textInput, announce, copyText, formatDate } from "../../../frontend/js/ui.js";
import { api } from "../api.js";
import { store } from "../store.js";
import { deviceSummary } from "../../../frontend/js/device.js";
import { t } from "../../../frontend/js/i18n.js";
import { chatAdminHubScreen } from "./chat-admin.js";

const PAGE_SIZE = 20;
// Per-admin rights the owner can turn on/off for each team admin.
// Owner order 2026-12-21: every right defaults OFF.
export const PERMISSION_DEFS = [
  { key: "viewUsers", label: "View users and statistics", def: false },
  { key: "memberSurvey", label: "Members by category: survey counts and member lists by country, city, gender, device and more. Also needs View users (only Owner can give or take this right)", def: false },
  { key: "viewPhone", label: "See phone number of users", def: false },
  { key: "viewEmail", label: "See email of users", def: false },
  { key: "approveUsers", label: "Approve users", def: false },
  { key: "blockUsers", label: "Block and unblock users", def: false },
  { key: "copyUsers", label: "Copy user details", def: false },
  { key: "viewVisits", label: "View visits and analytics", def: false },
  { key: "markEmailVerified", label: "Mark email verified without code", def: false },
  { key: "profileApprovals", label: "Profile approvals: approve or reject profile and name changes", def: false },
  { key: "manageAnnouncements", label: "Announcements: write and change the announcement", def: false },
  { key: "manageFeatureControl", label: "Feature control: turn tools and app features on, off or hidden", def: false },
  { key: "manageExtraControls", label: "Extra controls: small on, off, limit, text, order and style controls. Turn this on, then choose each control below", def: false },
  { key: "manageSettings", label: "General settings (old broad right)", def: false },
  { key: "emailSettings", label: "Email settings and test email", def: false },
  { key: "otaPublish", label: "Publish app updates (OTA)", def: false },
  { key: "manageAdmins", label: "Manage admin team and rights", def: false },
  { key: "chatModeration", label: "Chat moderation: delete and clear chat messages, mute users, block admin team messages", def: false },
  { key: "chatReply", label: "Chat reply: read Message Admin team threads and reply by text or voice", def: false },
  { key: "reportsModeration", label: "Reports: see message and Live Voice Room reports, mark seen and resolved", def: false },
  { key: "communityModeration", label: "Community: approve WhatsApp groups and YouTube channels", def: false },
  { key: "cricketApprove", label: "Live Blind Cricket Matches: see requests, record call verification, and approve, reject or ask for changes", def: false },
  { key: "passwordHelp", label: "Password help: see password help requests and give a one-time temporary password after confirming identity", def: false },
  { key: "unblockUsers", label: "Unblock users (only Owner can give or take this right)", def: false },
  { key: "deleteUsers", label: "Delete member accounts permanently (only Owner can give or take this right)", def: false },
  { key: "emailChange", label: "Gmail change requests (only Owner can give or take this right)", def: false },
  { key: "pollDelete", label: "Delete polls: delete ordinary polls. The official Owner poll can never be deleted by an Admin (only Owner can give or take this right)", def: false },
  { key: "submitDevelopment", label: "Submit your development: submit feature/code for Owner review only (only Owner can give or take this right)", def: false },
];
export const EXTRA_CONTROL_DEFS = [
  { key: "registrationsOpen", label: "Account and approvals: New registrations" },
  { key: "profileChangeRequestsOpen", label: "Account and approvals: Profile change requests" },
  { key: "communitySubmissionsOpen", label: "Account and approvals: Community group and channel submissions" },
  { key: "publicChatPostingOpen", label: "Chat: Public chat posting by members" },
  { key: "publicChatLinksOpen", label: "Chat: Links in Public chat" },
  { key: "adminTeamVoiceNotesOpen", label: "Chat: Voice notes to Admin team" },
  { key: "voiceNotesDailyLimit", label: "Chat: Member voice notes per day" },
  { key: "voiceNotesDailyMb", label: "Chat: Member voice note size per day" },
  { key: "cricketMatchRequestsOpen", label: "Live Blind Cricket Matches: New cricket event requests" },
  { key: "cricketScoringOpen", label: "Live Blind Cricket Matches: Cricket scoring changes" },
  { key: "announcementVisible", label: "Announcement: Show announcement to members" },
  { key: "homeSectionOrder", label: "Interface: Home section order" },
  { key: "announcementPosition", label: "Interface: Announcement position on Home" },
  { key: "homeWelcomeText", label: "Interface: Home welcome text, English" },
  { key: "homeWelcomeTextUr", label: "Interface: Home welcome text, Urdu" },
  { key: "joinHeadingText", label: "Interface: Join section heading text" },
  { key: "toolsButtonText", label: "Interface: Tools button text" },
  { key: "communityHeadingText", label: "Interface: Community heading text" },
  { key: "interfaceAccent", label: "Interface: App accent colour" },
  { key: "buttonCorners", label: "Interface: Button corners" },
  { key: "buttonDensity", label: "Interface: Button spacing" },
  { key: "homeTextSize", label: "Interface: App text size" },
  { key: "showHomeHints", label: "Interface: Show Home hint lines" },
  { key: "showVersionOnHome", label: "Interface: Show app version on Home" },
  { key: "latestVideosCount", label: "Interface: Latest videos shown on Home" },
];
function permissionCheckboxes(current, currentExtra) {
  const boxes = {};
  const nodes = [];
  for (const def of PERMISSION_DEFS) {
    const id = `perm-${def.key}-${Math.random().toString(36).slice(2, 8)}`;
    const box = el("input", { type: "checkbox", id });
    box.checked = current && def.key in current ? Boolean(current[def.key]) : def.def;
    boxes[def.key] = box;
    const label = el("label", { for: id });
    label.append(box, document.createTextNode(` ${def.label}`));
    nodes.push(label);
    if (def.key === "manageExtraControls") {
      const extraBox = el("div", {});
      extraBox.append(el("h4", { text: "Extra controls for this admin" }));
      extraBox.append(el("p", { class: "hint",
        text: "Turn on only the controls this admin may change. Every control starts off." }));
      for (const extra of EXTRA_CONTROL_DEFS) {
        const eid = `extra-${extra.key}-${Math.random().toString(36).slice(2, 8)}`;
        const ebox = el("input", { type: "checkbox", id: eid });
        ebox.checked = Boolean(currentExtra && currentExtra[extra.key]);
        boxes[`extra:${extra.key}`] = ebox;
        const elabel = el("label", { for: eid });
        elabel.append(ebox, document.createTextNode(` ${extra.label}`));
        extraBox.append(elabel);
      }
      extraBox.hidden = !box.checked;
      box.addEventListener("change", () => {
        extraBox.hidden = !box.checked;
        announce(box.checked
          ? "Extra controls list opened below. Choose each control for this admin."
          : "Extra controls list closed.");
      });
      nodes.push(extraBox);
    }
  }
  return { nodes,
    read: () => Object.fromEntries(
      PERMISSION_DEFS.map((d) => [d.key, boxes[d.key].checked])),
    readExtra: () => Object.fromEntries(
      EXTRA_CONTROL_DEFS.map((d) =>
        [d.key, boxes[`extra:${d.key}`].checked])) };
}
const CATEGORIES = [
  { key: "waiting", label: "Waiting for approval users" },
  { key: "registered", label: "Registered users" },
  { key: "approved", label: "Approved users" },
  { key: "blocked", label: "Blocked users" },
  { key: "today", label: "Registered today users" },
];

function statusOf(user) {
  return String(user.status || user.state || "waiting").toLowerCase();
}
function userFields(user) {
  const d = (user.device && typeof user.device === "object") ? user.device : {};
  const loc = (user.location && typeof user.location === "object") ? user.location : {};
  const company = user.deviceCompany || d.company || "";
  const model = user.deviceName || d.model || "";
  const osName = user.os || d.os || "";
  const osVer = user.osVersion || d.osVersion || "";
  const osText = osName && osVer && !osName.includes(osVer) ? `${osName} ${osVer}` : osName;
  const locText = [loc.city, loc.region, loc.country].filter(Boolean).join(", ");
  const dup = user.duplicateDevice
    ? `Yes, ${user.accountsOnDevice || 2} accounts on this device`
    : (user.duplicateFlag || user.fakeFlag || "No");
  const rows = [
    ["Name", user.name], ["Email", user.email], ["WhatsApp", user.whatsapp || user.phone],
    ["Status", statusOf(user)],
    ["Registered", formatDate(user.createdAt || user.registeredAt)],
    ["Email verified", user.emailVerified === undefined ? "" : (user.emailVerified ? "Yes" : "No")],
    ["City (written by user)", user.userCity || "Not given"],
    ["Location (from phone location)", user.gpsCity || "Not shared"],
    ["Approximate location (from internet connection, may show internet company city)", locText || "Not known yet, will appear when the user next opens the app"],
    ["Device company", company || "Not known yet"],
    ["Device model", model || "Not known yet"],
    ["Operating system", osText || "Not known yet"],
    ["App language", user.language || d.language || ""],
    ["Last login", formatDate(user.lastLoginAt)],
    ["Visits", user.visits === undefined ? "" : String(user.visits)],
    ["Last visit", formatDate(user.lastVisitAt)],
    ["Tools used", Array.isArray(user.toolsUsed) ? (user.toolsUsed.join(", ") || "None yet") : user.toolsUsed],
    ["Duplicate or fake flag", dup],
    ["User ID", user.id],
  ];
  return rows.filter(([, v]) => v !== undefined && v !== null && String(v) !== "");
}
export function userToText(user) {
  return userFields(user).map(([k, v]) => `${k}: ${v}`).join("\n");
}
// Exact contiguous substring across every field (case-insensitive).
function matchesExact(user, search) {
  if (!search) return true;
  const needle = search.toLowerCase();
  const values = userFields(user).map(([, v]) => String(v).toLowerCase());
  values.push(JSON.stringify(user).toLowerCase());
  return values.some((v) => v.includes(needle));
}
function errorBox(ctx, e) {
  if (e.status === 401) { store.clearAdmin(); ctx.openLogin(); return el("p", { text: t("adminLogin") }); }
  const p = el("p", { class: "error", role: "alert", text: e.message || t("errorGeneric") });
  announce(p.textContent, true);
  return p;
}

export function adminDashboardScreen(ctx) {
  const body = el("div", {}, el("p", { text: t("loading") }));
  const node = el("section", {}, [heading(t("adminPanel")), body]);
  (async () => {
    let stats = {};
    let me = { role: store.adminRole, email: store.adminEmail };
    try {
      const meData = await api.adminMe();
      if (meData && meData.admin) me = meData.admin;
      store.adminRole = me.role || ""; store.adminEmail = me.email || "";
      store.adminPermissions = me.permissions || null;
      if (me.mustChangePassword) {
        const { adminForcedPasswordScreen } = await import("./admin-login.js");
        ctx.nav.reset((c) => adminForcedPasswordScreen(c));
        return;
      }
    } catch (e) {
      if (e && e.data && e.data.mustChangePassword) {
        const { adminForcedPasswordScreen } = await import("./admin-login.js");
        ctx.nav.reset((c) => adminForcedPasswordScreen(c));
        return;
      }
      if (e.status === 401) { body.replaceChildren(errorBox(ctx, e)); return; }
    }
    const isOwner = me.role === "owner";
    try {
      const data = await api.adminStats();
      stats = (data && (data.stats || data.counts)) || data || {};
    } catch (e) {
      if (e.status !== 403) { body.replaceChildren(errorBox(ctx, e)); return; }
      stats = {}; // no view rights: show only the sections allowed below
    }
    const count = (key, alt) => {
      const cats = stats.categories || {};
      const v = cats[key] ?? stats[key] ?? stats[`${key}Users`]
        ?? (alt ? (cats[alt] ?? stats[alt]) : undefined);
      return v === undefined || v === null ? "" : `, ${v}`;
    };
    const children = [];
    if (me.email) {
      children.push(el("p", { class: "detail-field",
        text: `${t("signedInAs")}: ${me.email}, ${isOwner ? t("ownerRole") : t("teamAdminRole")}` }));
    }
    if (store.can("viewUsers")) {
      children.push(el("h3", { text: "Users" }));
      for (const cat of CATEGORIES) {
        const label = `${cat.label}${count(cat.key, cat.key === "today" ? "registeredToday" : "")}`;
        children.push(button(label, () =>
          ctx.nav.show((c) => adminUserListScreen(c, cat.key, cat.label))));
      }
    }
    if (store.can("viewUsers") && store.can("memberSurvey")) {
      children.push(button("Members by category, survey", () =>
        ctx.nav.show((c) => adminMemberCategoriesScreen(c))));
    }
    if (store.can("viewVisits")) {
      // Same pattern as the user categories above: one button, name and
      // count together, with a word before every number so the digits
      // never run together ("Recent visits, 45" alone was unclear).
      children.push(el("h3", { text: "Visits" }));
      const visitsTotal = stats.visitsTotal ?? stats.visits;
      children.push(button(
        visitsTotal === undefined || visitsTotal === null
          ? "Recent visits"
          : `Recent visits, total ${visitsTotal} visits`, () =>
        ctx.nav.show((c) => adminVisitsScreen(c))));
    }
    if (store.can("viewVisits") && stats.accountHolderVisitsTotal !== undefined) {
      children.push(el("p", { class: "detail-field",
        text: `Account holder visits: total ${stats.accountHolderVisitsTotal} visits, `
          + `today ${stats.accountHolderVisitsToday || 0} visits` }));
      children.push(el("p", { class: "detail-field",
        text: `Guest visits, no account: total ${stats.guestVisitsTotal || 0} visits, `
          + `today ${stats.guestVisitsToday || 0} visits` }));
    }
    if ((store.can("chatReply") || store.can("chatModeration") || store.can("reportsModeration"))) {
      children.push(el("h3", { text: t("chat") }));
      const chatBtn = button(t("chat"), () =>
        ctx.nav.show((c) => chatAdminHubScreen(c)), { id: "admin-chat" });
      children.push(chatBtn);
      api.adminChatThreads().then((data) => {
        const n = Number(data && data.unreadTotal) || 0;
        if (n > 0) chatBtn.textContent = `${t("chat")}, ${n} ${t("unread")}`;
      }).catch(() => { /* plain label offline */ });
    }
    // Sections by rights; the backend enforces the same on every call.
    if (store.can("manageAdmins")) {
      children.push(el("h3", { text: t("adminTeam") }));
      children.push(button(t("adminTeam"), () =>
        ctx.nav.show((c) => adminTeamScreen(c))));
    }
    if (store.can("emailSettings")) {
      children.push(el("h3", { text: "Email settings" }));
      children.push(button("Email settings", () =>
        ctx.nav.show((c) => adminEmailSettingsScreen(c))));
    }
    if ((store.can("manageSettings") || store.can("manageAnnouncements") || store.can("manageFeatureControl") || store.can("manageExtraControls"))) {
      children.push(el("h3", { text: "Announcements and settings" }));
      children.push(button("Announcements and settings", () =>
        ctx.nav.show((c) => adminSettingsScreen(c))));
    }
    children.push(el("h3", { text: "Recovery key" }));
    children.push(button("Set my recovery key", () =>
      ctx.nav.show((c) => adminRecoveryKeyScreen(c))));
    children.push(el("h3", { text: t("account") }));
    children.push(button("Admin log out", () => { store.clearAdmin(); ctx.openLogin(); }));
    body.replaceChildren(...children);
  })();
  return node;
}

export function adminUserListScreen(ctx, category, label, group = "", value = "") {
  let page = 1, search = "", totalPages = 1, users = [];
  const listBox = el("div", {}, el("p", { text: t("loading") }));
  const pageInfo = el("p", { class: "detail-field", role: "status" });
  const searchInput = textInput({ type: "search", autocomplete: "off" });
  const jumpInput = textInput({ type: "number", min: 1, inputmode: "numeric" });

  async function load() {
    listBox.replaceChildren(el("p", { text: t("loading") }));
    try {
      const data = await api.adminUsers({ category, search, page, group, value });
      const all = (data && (data.users || data.items)) || [];
      users = all.filter((u) => matchesExact(u, search)).slice(0, PAGE_SIZE);
      totalPages = Math.max(1, Number(data && (data.totalPages || data.pages)) || 1);
      const total = data && (data.total ?? data.count);
      pageInfo.textContent = `${t("page")} ${page} ${t("of")} ${totalPages}`
        + (total !== undefined ? `, ${total} users` : `, ${users.length} users`);
      if (!users.length) {
        listBox.replaceChildren(el("p", { text: search ? "No user matches that exact search." : "No users in this category." }));
      } else {
        const ul = el("ul", { class: "plain-list" });
        for (const user of users) {
          const rowLabel = `${user.name || user.email || "User"}, `
            + `${formatDate(user.createdAt || user.registeredAt)}, ${statusOf(user)}`;
          const li = el("li");
          li.append(button(rowLabel, () =>
            ctx.nav.show((c) => adminUserDetailScreen(c, user)),
            { id: `user-row-${user.id}` }));
          ul.append(li);
        }
        listBox.replaceChildren(ul);
      }
      announce(`${label}. ${pageInfo.textContent}.`);
    } catch (e) { listBox.replaceChildren(errorBox(ctx, e)); }
  }

  const copyPageBtn = button("Copy this page, 20 users", async () => {
    await copyText(users.map(userToText).join("\n\n---\n\n"), `${t("copied")}. ${users.length} users.`);
  });
  const copyAllBtn = button("Copy all users in this category", async () => {
    copyAllBtn.disabled = true;
    try {
      const collected = [];
      for (let p = 1; p <= totalPages; p += 1) {
        announce(`Copying page ${p} ${t("of")} ${totalPages}`);
        const data = await api.adminUsers({ category, search, page: p, group, value });
        const rows = ((data && (data.users || data.items)) || [])
          .filter((u) => matchesExact(u, search));
        collected.push(...rows);
      }
      await copyText(collected.map(userToText).join("\n\n---\n\n"),
        `${t("copied")}. ${collected.length} users.`);
    } catch (e) { announce(e.message || t("errorGeneric"), true); }
    finally { copyAllBtn.disabled = false; }
  });

  const node = el("section", {}, [
    heading(label),
    field(t("search"), searchInput,
      "Exact search only, in all fields. For example, 534 finds only 534 together."),
    button(t("search"), () => { search = searchInput.value.trim(); page = 1; load(); }, { primary: true }),
    button("Clear search", () => { searchInput.value = ""; search = ""; page = 1; load(); }),
    el("h3", { text: "Users" }),
    listBox, pageInfo,
    el("div", { class: "pager" }, [
      button(t("previousPage"), () => { if (page > 1) { page -= 1; load(); } }),
      button(t("nextPage"), () => { if (page < totalPages) { page += 1; load(); } }),
    ]),
    field("Jump to page number", jumpInput),
    button(t("goToPage"), () => {
      const target = parseInt(jumpInput.value, 10);
      if (!target || target < 1 || target > totalPages) {
        announce(`${t("page")} 1 ${t("of")} ${totalPages}`, true); return;
      }
      page = target; load();
    }),
    ...(store.can("copyUsers")
      ? [el("h3", { text: t("copy") }), copyPageBtn, copyAllBtn] : []),
    button(t("back"), () => ctx.nav.back()),
  ]);
  load();
  return node;
}


// Members by category / survey (held): only values members
// actually have, counts in one swipe, new values appear alone.
export function adminMemberCategoriesScreen(ctx) {
  const body = el("div", {}, el("p", { text: t("loading") }));
  const node = el("section", {}, [
    heading("Members by category"), body,
    button(t("back"), () => ctx.nav.back()),
  ]);
  (async () => {
    try {
      const data = await api.adminMemberCategories();
      const children = [el("p", { class: "detail-field",
        text: `Total members, ${data.totalMembers || 0}` })];
      for (const group of data.groups || []) {
        children.push(button(
          `${group.selectLabel}, ${(group.options || []).length} choices, ${group.total || 0} members`,
          () => ctx.nav.show((c) =>
            adminMemberCategoryOptionsScreen(c, group))));
      }
      body.replaceChildren(...children);
    } catch (e) { body.replaceChildren(errorBox(ctx, e)); }
  })();
  return node;
}
export function adminMemberCategoryOptionsScreen(ctx, group) {
  const searchInput = textInput({ type: "search", autocomplete: "off" });
  const box = el("div");
  function paint() {
    const q = searchInput.value.trim().toLowerCase();
    const children = [];
    for (const option of group.options || []) {
      if (q && !String(option.label).toLowerCase().includes(q)) continue;
      children.push(button(`${option.label}, ${option.count} members`,
        () => ctx.nav.show((c) => adminUserListScreen(
          c, "registered", `${option.label} members`,
          group.key, option.value))));
    }
    if (!children.length) {
      children.push(el("p", { text: q
        ? "No choice matches that exact search." : "No members yet." }));
    }
    box.replaceChildren(...children);
  }
  const node = el("section", {}, [
    heading(group.selectLabel),
    field(t("search"), searchInput,
      "Exact search in this list. For example, Pak finds Pakistan."),
    button(t("search"), paint, { primary: true }),
    button("Clear search", () => { searchInput.value = ""; paint(); }),
    el("h3", { text: group.selectLabel }), box,
    button(t("back"), () => ctx.nav.back()),
  ]);
  paint();
  return node;
}
export function adminUserDetailScreen(ctx, user) {
  const status = el("p", { class: "hint", role: "status" });
  const fieldsBox = el("div");
  // Plain swipe stops only - deliberately no copy button on any field.
  for (const [k, v] of userFields(user)) {
    fieldsBox.append(el("p", { class: "detail-field", text: `${k}: ${v}` }));
  }
  async function act(fn, doneMsg) {
    try { await fn(); announce(doneMsg); ctx.nav.back(); }
    catch (e) {
      status.className = "error"; status.textContent = e.message || t("errorGeneric");
      announce(status.textContent, true);
    }
  }
  const children = [heading(user.name || user.email || "User"), fieldsBox, status];
  if (store.can("copyUsers")) {
    children.push(button("Copy full details", () =>
      copyText(userToText(user), `${t("copied")}. ${user.name || ""}`), { primary: true }));
  }
  const unverified = statusOf(user) === "unverified" || user.emailVerified === false;
  if (unverified && statusOf(user) !== "blocked" && store.can("markEmailVerified")) {
    children.push(button(
      `Mark email verified, ${user.name || user.email || "user"}, without code`,
      () => act(() => api.adminMarkEmailVerified(user.id),
        `Email marked verified. ${user.name || ""} is now waiting for approval.`),
      { good: true }));
  }
  if (statusOf(user) !== "approved" && store.can("approveUsers")) {
    children.push(button(`${t("approve")} ${user.name || ""}`.trim(),
      () => act(() => api.adminApprove(user.id), `${t("approve")}. ${user.name || ""}`), { good: true }));
  }
  if (statusOf(user) === "blocked" ? store.can("unblockUsers")
      : store.can("blockUsers")) {
    if (statusOf(user) === "blocked") {
      children.push(button(`${t("unblock")} ${user.name || ""}`.trim(),
        () => act(() => api.adminBlock(user.id, false), `${t("unblock")}. ${user.name || ""}`)));
    } else {
      children.push(button(`${t("block")} ${user.name || ""}`.trim(),
        () => act(() => api.adminBlock(user.id, true), `${t("block")}. ${user.name || ""}`), { danger: true }));
    }
  }
  if ((store.can("chatReply") || store.can("chatModeration") || store.can("reportsModeration"))) {
    let muted = Boolean(user.chatMuted);
    const muteBtn = button("", async () => {
      muteBtn.disabled = true;
      try {
        const data = muted ? await api.adminChatUnmute(user.id) : await api.adminChatMute(user.id);
        muted = Boolean(data.muted);
        user.chatMuted = muted;
        paint();
        announce(data.message || muteBtn.textContent);
      } catch (e) {
        announce(e.message || t("errorGeneric"), true);
      } finally { muteBtn.disabled = false; }
    }, { danger: true });
    const paint = () => {
      muteBtn.textContent = muted
        ? `${t("unmuteInPublicChat")}, ${user.name || ""}`.trim()
        : `${t("muteInPublicChat")}, ${user.name || ""}`.trim();
    };
    paint();
    children.push(muteBtn);
  }
  children.push(button(t("back"), () => ctx.nav.back()));
  return el("section", {}, children);
}

// One visit as plain labelled lines, used for copy. Words before every
// number; never a raw ID, path or user-agent.
function visitFields(v) {
  const langNames = { en: "English", ur: "Urdu", ar: "Arabic", hi: "Hindi" };
  const lang = langNames[String(v.language || "").slice(0, 2).toLowerCase()]
    || v.language || "";
  const osText = [v.os, v.osVersion].filter(Boolean)
    .filter((x, i, a) => a.indexOf(x) === i).join(" ");
  const locText = [v.city, v.region, v.country].filter(Boolean).join(", ");
  const rows = v.userId ? [
    ["Visitor", v.name || v.email || "Account holder"],
    ["Visitor type", "Account holder"],
    ["Visit time", formatDate(v.visitedAt || v.createdAt || v.at)],
    ["Status", v.userStatus || ""],
    ["Registered", formatDate(v.registeredAt)],
    ["Email", v.email || ""],
  ] : [
    ["Visitor", "Guest, no account"],
    ["Visit time", formatDate(v.visitedAt || v.createdAt || v.at)],
    ["Device company", v.deviceCompany || "Not known"],
    ["Device model", v.deviceName || "Not known"],
    ["Operating system", osText || "Not known"],
    ["App language", lang || "Not known"],
    ["Approximate location (from internet connection, may show internet company city)",
      locText || "Not known"],
    ["App version", v.appVersion || ""],
  ];
  return rows.filter(([, val]) => val !== undefined && val !== null && String(val) !== "");
}
function visitToText(v) {
  return visitFields(v).map(([k, val]) => `${k}: ${val}`).join("\n");
}
// Row label: one swipe stop, same shape as the user rows, but every
// number is introduced by its word so dates/times/status cannot merge
// into one run of digits.
function visitRowLabel(v) {
  const visitTime = formatDate(v.visitedAt || v.createdAt || v.at);
  if (v.userId) {
    const parts = [`${v.name || v.email || "Account holder"}, account holder`];
    if (visitTime) parts.push(`Visit time: ${visitTime}`);
    const registered = formatDate(v.registeredAt);
    if (registered) parts.push(`Registered: ${registered}`);
    if (v.userStatus) parts.push(`Status: ${v.userStatus}`);
    return parts.join(". ");
  }
  const parts = ["Guest, no account"];
  if (visitTime) parts.push(`Visit time: ${visitTime}`);
  const device = [v.deviceCompany, v.deviceName].filter(Boolean)
    .filter((x, i, a) => a.indexOf(x) === i).join(" ");
  if (device) parts.push(`Device: ${device}`);
  const loc = [v.city, v.country].filter(Boolean).join(", ");
  if (loc) parts.push(`Approximate location: ${loc}`);
  return parts.join(". ");
}

export function adminVisitsScreen(ctx) {
  let page = 1, search = "", totalPages = 1, visits = [];
  const listBox = el("div", {}, el("p", { text: t("loading") }));
  const pageInfo = el("p", { class: "detail-field", role: "status" });
  const searchInput = textInput({ type: "search", autocomplete: "off" });
  const jumpInput = textInput({ type: "number", min: 1, inputmode: "numeric" });
  async function load() {
    listBox.replaceChildren(el("p", { text: t("loading") }));
    try {
      const data = await api.adminVisits(page, search);
      visits = (data && (data.visits || data.items)) || [];
      totalPages = Math.max(1, Number(data && (data.totalPages || data.pages)) || 1);
      const total = data && (data.total ?? data.count);
      pageInfo.textContent = `${t("page")} ${page} ${t("of")} ${totalPages}`
        + (total !== undefined ? `, total ${total} visits` : `, ${visits.length} visits on this page`);
      if (!visits.length) {
        listBox.replaceChildren(el("p", { text: search
          ? "No visit matches that exact search." : "No visits yet." }));
      } else {
        const ul = el("ul", { class: "plain-list" });
        for (const v of visits) {
          const li = el("li");
          li.append(button(visitRowLabel(v),
            () => ctx.nav.show((c) => adminVisitDetailScreen(c, v)),
            { id: `visit-row-${v.id}` }));
          ul.append(li);
        }
        listBox.replaceChildren(ul);
      }
      announce(`Recent visits. ${pageInfo.textContent}.`);
    } catch (e) { listBox.replaceChildren(errorBox(ctx, e)); }
  }
  const copyPageBtn = button("Copy this page, 20 visits", async () => {
    await copyText(visits.map(visitToText).join("\n\n---\n\n"),
      `${t("copied")}. ${visits.length} visits.`);
  });
  const copyAllBtn = button("Copy all visits", async () => {
    copyAllBtn.disabled = true;
    try {
      const collected = [];
      for (let p = 1; p <= totalPages; p += 1) {
        announce(`Copying page ${p} ${t("of")} ${totalPages}`);
        const data = await api.adminVisits(p, search);
        collected.push(...((data && (data.visits || data.items)) || []));
      }
      await copyText(collected.map(visitToText).join("\n\n---\n\n"),
        `${t("copied")}. ${collected.length} visits.`);
    } catch (e) { announce(e.message || t("errorGeneric"), true); }
    finally { copyAllBtn.disabled = false; }
  });
  const node = el("section", {}, [
    heading("Recent visits"),
    field(t("search"), searchInput,
      "Exact search only, in all fields. For example, a name, Guest, or a city."),
    button(t("search"), () => { search = searchInput.value.trim(); page = 1; load(); }, { primary: true }),
    button("Clear search", () => { searchInput.value = ""; search = ""; page = 1; load(); }),
    el("h3", { text: "Visits" }),
    listBox, pageInfo,
    el("div", { class: "pager" }, [
      button(t("previousPage"), () => { if (page > 1) { page -= 1; load(); } }),
      button(t("nextPage"), () => { if (page < totalPages) { page += 1; load(); } }),
    ]),
    field("Jump to page number", jumpInput),
    button(t("goToPage"), () => {
      const target = parseInt(jumpInput.value, 10);
      if (!target || target < 1 || target > totalPages) {
        announce(`${t("page")} 1 ${t("of")} ${totalPages}`, true); return;
      }
      page = target; load();
    }),
    ...(store.can("copyUsers")
      ? [el("h3", { text: t("copy") }), copyPageBtn, copyAllBtn] : []),
    button(t("back"), () => ctx.nav.back()),
  ]);
  load();
  return node;
}


// Detail for one tapped visit. This visit's own labelled fields come
// first (separate swipes), then for an account holder the same full user
// detail as the user sections. Guest: what is known, clearly no account.
export function adminVisitDetailScreen(ctx, visit) {
  const body = el("div", {}, el("p", { text: t("loading") }));
  const who = visit.name || visit.email
    || (visit.userId ? "Account holder" : "Guest visitor");
  const backBtn = button(t("back"), () => ctx.nav.back());
  const node = el("section", {}, [heading(who), body, backBtn]);
  const visitBox = () => {
    const box = el("div", {}, el("h3", { text: "This visit" }));
    for (const [k, v] of visitFields(visit)) {
      box.append(el("p", { class: "detail-field", text: `${k}: ${v}` }));
    }
    return box;
  };
  (async () => {
    if (visit.userId) {
      try {
        const data = await api.adminUser(visit.userId);
        const user = (data && data.user) || null;
        if (!user) throw new Error("User not found.");
        backBtn.remove(); // user detail brings its own heading and Back
        node.querySelector("h2")?.remove();
        body.replaceChildren(visitBox(), adminUserDetailScreen(ctx, user));
        announce(`${who}. Visit time: ${formatDate(visit.visitedAt || visit.createdAt || visit.at)}`);
        return;
      } catch (e) { body.replaceChildren(errorBox(ctx, e)); return; }
    }
    const children = [visitBox()];
    if (store.can("copyUsers")) {
      children.push(button("Copy full details", () =>
        copyText(visitToText(visit), `${t("copied")}. Guest visit.`), { primary: true }));
    }
    body.replaceChildren(...children);
    announce(`Guest, no account. Visit time: ${formatDate(visit.visitedAt || visit.createdAt || visit.at)}`);
  })();
  return node;
}

export function adminSettingsScreen(ctx) {
  const status = el("p", { class: "hint", role: "status" });
  const annTitle = textInput({});
  const annBody = el("textarea", {});
  const verifyOn = el("input", { type: "checkbox", id: "email-verification-on" });
  const body = el("div", {}, el("p", { text: t("loading") }));
  const node = el("section", {}, [heading("Announcements and settings"), body]);

  const saveBtn = button("Save settings", async () => {
    const payload = {
      announcementTitle: annTitle.value.trim(),
      announcementBody: annBody.value.trim(),
      emailVerificationEnabled: verifyOn.checked,
    };
    saveBtn.disabled = true;
    try {
      await api.adminSaveSettings(payload);
      status.className = "success"; status.textContent = "Settings saved.";
      announce(status.textContent);
    } catch (e) { body.prepend(errorBox(ctx, e)); }
    finally { saveBtn.disabled = false; }
  }, { primary: true });

  (async () => {
    let s = {};
    try {
      const data = await api.adminGetSettings();
      s = (data && (data.settings || data)) || {};
    } catch (e) { body.replaceChildren(errorBox(ctx, e)); return; }
    annTitle.value = s.announcementTitle || "";
    annBody.value = s.announcementBody || "";
    verifyOn.checked = s.emailVerificationEnabled !== false;
    const verifyLabel = el("label", { for: "email-verification-on" });
    verifyLabel.append(verifyOn, document.createTextNode(
      " Email verification"));
    // Native checkbox state is spoken itself; label must not repeat on/off.
    body.replaceChildren(
      el("h3", { text: "Announcement for users" }),
      field("Announcement title", annTitle),
      field("Announcement message", annBody),
      el("h3", { text: "Email verification" }),
      verifyLabel,
      el("p", { class: "hint",
        text: "The Brevo API key is set in Email settings, from the main admin screen." }),
      status, saveBtn,
      button(t("back"), () => ctx.nav.back()),
    );
  })();
  return node;
}

// Email Settings: the owner pastes the Brevo API key here once, inside
// BCW Admin — no Cloudflare dashboard needed. One large field, Save, and
// Send test email; the result is announced beside the buttons. The saved
// key is never displayed, and an empty field never erases it (the backend
// enforces the same rule).
export function adminEmailSettingsScreen(ctx) {
  const status = el("p", { class: "hint", role: "status" });
  const keyInput = textInput({ type: "password", autocomplete: "off" });
  keyInput.className = "large-field";
  const senderInput = textInput({ type: "email", autocomplete: "off" });
  senderInput.className = "large-field";
  const show = (message, isError = false) => {
    status.className = isError ? "error" : "success";
    status.textContent = message;
    announce(message, isError);
  };
  const describe = (data) => {
    const email = (data && data.email) || {};
    if (data && data.message) return data.message;
    return email.configured
      ? "Email verification is on. The key is saved. Now send a test email; it will go to your admin email."
      : "Email is not set up yet. Paste your Brevo API key and tap Save.";
  };

  const saveBtn = button("Save", async () => {
    const key = keyInput.value.trim();
    saveBtn.disabled = true;
    try {
      const data = await api.adminSaveEmailSettings(key, senderInput.value.trim());
      keyInput.value = "";
      show(describe(data));
    } catch (e) {
      show(e.message || t("errorGeneric"), true);
    } finally { saveBtn.disabled = false; }
  }, { primary: true });

  const testBtn = button("Send test email", async () => {
    testBtn.disabled = true;
    try {
      const data = await api.adminTestEmail();
      show((data && data.message) ||
        "Brevo accepted the test email. Accepted is not the same as delivered. " +
        "Wait one minute, then tap Check email delivery.");
    } catch (e) {
      show(e.message || t("errorGeneric"), true);
    } finally { testBtn.disabled = false; }
  });

  // Delivery check: key saved, Brevo reachable, sender verified, and what
  // happened to recent emails. Each line is its own swipe stop.
  const diagBox = el("div", {});
  const checkBtn = button("Check email delivery", async () => {
    checkBtn.disabled = true;
    try {
      const data = await api.adminEmailDiagnostics();
      const d = (data && data.diagnostics) || {};
      const summary = (d.lines || []).filter(Boolean);
      const emails = d.recentEmails || [];
      const children = [
        el("h3", { text: "Email delivery check" }),
        ...summary.map((line) => el("p", { text: line })),
      ];
      if (emails.length) {
        children.push(el("h3", { text: `Recent emails (${emails.length})` }));
        children.push(el("ul", { class: "email-events" }, emails.map((e) =>
          el("li", { text:
            `${e.recipient || "Unknown recipient"}, ${e.subject || "No subject"}, ` +
            `${e.statusLabel || e.status || "Unknown"}, ${e.timePkt || e.date || ""}` +
            (e.reason ? `. Reason: ${e.reason}` : "") }))));
      } else {
        children.push(el("p", { text: "No recent emails found in the last 7 days." }));
      }
      if (d.nextStep) children.push(el("p", { text: d.nextStep }));
      diagBox.replaceChildren(...children);
      show(`Email delivery check finished. ${emails.length} recent emails listed below. ` +
        (summary[0] || ""));
    } catch (e) {
      show(e.message || t("errorGeneric"), true);
    } finally { checkBtn.disabled = false; }
  });

  (async () => {
    try {
      const data = await api.adminGetEmailSettings();
      if (data && data.email && data.email.senderEmail) {
        senderInput.value = data.email.senderEmail;
      }
      status.className = "hint";
      status.textContent = describe(data);
    } catch (e) {
      if (e.status === 401) { store.clearAdmin(); ctx.openLogin(); return; }
      status.className = "error";
      status.textContent = e.message || t("errorGeneric");
    }
  })();

  return el("section", {}, [
    heading("Email settings"),
    el("p", { text: "Paste your Brevo API key here once and tap Save. "
      + "Registration and password-reset codes will then be sent by the "
      + "server, even when your phone is off. The saved key is never "
      + "shown here, and leaving the field empty never erases it." }),
    field("Brevo API key (paste the key here)", keyInput,
      "Sender name is BCW. The test email goes to your admin email."),
    field("Sender email (mail is sent from this address)", senderInput,
      "This address must be verified once in Brevo as a sender. " +
      "Verification is one-time only; after that, all future mail works. " +
      "Change it only if you want mail sent from a different address."),
    saveBtn, testBtn, checkBtn, status, diagBox,
    button(t("back"), () => ctx.nav.back()),
  ]);
}

export function adminRecoveryKeyScreen(ctx) {
  const status = el("p", { class: "hint", role: "status" });
  const current = textInput({ type: "password", autocomplete: "current-password" });
  const key = textInput({ type: "password", autocomplete: "off" });
  const confirm = textInput({ type: "password", autocomplete: "off" });
  const btn = button("Set my recovery key", async () => {
    const fail = (msg) => {
      status.className = "error"; status.textContent = msg; announce(msg, true);
    };
    if (!current.value) { fail("Enter your current admin password."); return; }
    if (key.value.length < 12) {
      fail("Recovery key is too short. Use a long phrase only you know, at least 12 characters.");
      return;
    }
    if (key.value !== confirm.value) { fail("Recovery key and confirmation do not match."); return; }
    btn.disabled = true;
    try {
      await api.adminSetRecoveryKey(current.value, key.value);
      current.value = ""; key.value = ""; confirm.value = "";
      status.className = "success";
      status.textContent = "Recovery key saved. Keep it safe; it is not stored in this app.";
      announce(status.textContent);
    } catch (e) { fail(e.message || t("errorGeneric")); }
    finally { btn.disabled = false; }
  }, { primary: true });
  return el("section", {}, [
    heading("Set my recovery key"),
    el("p", { text: "Choose a long, memorable phrase that only you know. "
      + "Do not use the app name or anything another person could guess. "
      + "Type it here only; never send it to anyone." }),
    field("Current admin password", current),
    field("New recovery key", key),
    field("Type the new recovery key again", confirm),
    status, btn,
    button(t("back"), () => ctx.nav.back()),
  ]);
}

// ---------- Admin team (OWNER ONLY) ----------
// The owner adds team admins here — no setup code ever again. Give the
// new admin the BCW Admin app + the temporary password typed here; on
// first log in they must set their own password. The backend enforces
// owner-only on every one of these calls, not just this screen.
function roleLabel(a) { return a.role === "owner" ? t("ownerRole") : t("teamAdminRole"); }
function adminRowLabel(a) {
  return `${a.email}, ${roleLabel(a)}, `
    + `${a.status === "disabled" ? t("disabledStatus") : t("activeStatus")}`;
}
function passwordField(labelText, input) {
  const toggle = button(t("showPassword"), () => {
    const showing = input.type === "text";
    input.type = showing ? "password" : "text";
    toggle.textContent = showing ? t("showPassword") : t("hidePassword");
    toggle.setAttribute("aria-label", toggle.textContent);
    announce(toggle.textContent);
    input.focus();
  });
  return el("div", {}, [field(labelText, input), toggle]);
}

export function adminTeamScreen(ctx) {
  const status = el("p", { class: "hint", role: "status" });
  const listBox = el("div", {}, el("p", { text: t("loading") }));
  const show = (message, isError = false) => {
    status.className = isError ? "error" : "success";
    status.textContent = message;
    announce(message, isError);
  };
  async function load() {
    try {
      const data = await api.adminListAdmins();
      const admins = (data && data.admins) || [];
      const ul = el("ul", { class: "plain-list" });
      for (const a of admins) {
        const li = el("li");
        li.append(button(adminRowLabel(a), () =>
          ctx.nav.show((c) => adminTeamDetailScreen(c, a)),
          { id: `admin-row-${a.id}` }));
        ul.append(li);
      }
      listBox.replaceChildren(ul);
      announce(`${t("adminTeam")}, ${admins.length}`);
    } catch (e) { listBox.replaceChildren(errorBox(ctx, e)); }
  }

  // Add-admin form: email + temporary password (typed twice).
  const email = textInput({ type: "email", autocomplete: "email", inputmode: "email" });
  const temp = textInput({ type: "password", autocomplete: "new-password" });
  const temp2 = textInput({ type: "password", autocomplete: "new-password" });
  const rights = permissionCheckboxes(null);
  const addBtn = button(t("addAdmin"), async () => {
    if (!email.value.trim() || !temp.value) {
      show(`${t("teamEmail")}. ${t("temporaryPassword")}.`, true); return;
    }
    if (temp.value !== temp2.value) { show(t("passwordMismatch"), true); return; }
    addBtn.disabled = true;
    try {
      const data = await api.adminAddAdmin(email.value.trim(), temp.value, rights.read(), rights.readExtra());
      email.value = ""; temp.value = ""; temp2.value = "";
      show((data && data.message) || t("addAdmin"));
      await load();
    } catch (e) { show(e.message || t("errorGeneric"), true); }
    finally { addBtn.disabled = false; }
  }, { primary: true });

  const node = el("section", {}, [
    heading(t("adminTeam")),
    el("p", { class: "hint", text: t("addAdminHint") }),
    listBox,
    el("h3", { text: t("addAdmin") }),
    field(t("teamEmail"), email),
    passwordField(t("temporaryPassword"), temp),
    field(t("repeatTemporaryPassword"), temp2),
    el("h3", { text: "Rights for this admin" }),
    el("p", { class: "hint",
      text: "Turn each right on or off. You can change these later: tap the admin, then Rights." }),
    ...rights.nodes,
    status, addBtn,
    button(t("back"), () => ctx.nav.back()),
  ]);
  load();
  return node;
}

export function adminTeamDetailScreen(ctx, admin) {
  const status = el("p", { class: "hint", role: "status" });
  const show = (message, isError = false) => {
    status.className = isError ? "error" : "success";
    status.textContent = message;
    announce(message, isError);
  };
  const fieldsBox = el("div");
  // Plain swipe stops only - no per-field copy buttons.
  const rows = [
    ["Email", admin.email], ["Role", roleLabel(admin)],
    ["Status", admin.status === "disabled" ? t("disabledStatus") : t("activeStatus")],
    ["Created", formatDate(admin.createdAt)],
    ["Last login", formatDate(admin.lastLoginAt)],
  ];
  for (const [k, v] of rows) {
    if (v) fieldsBox.append(el("p", { class: "detail-field", text: `${k}: ${v}` }));
  }
  const children = [heading(admin.email), fieldsBox, status];
  if (admin.role === "owner") {
    children.push(el("p", { class: "hint",
      text: "The owner has all rights. The owner admin cannot be removed, disabled, demoted or restricted." }));
    children.push(button(t("back"), () => ctx.nav.back()));
    return el("section", {}, children);
  }

  // Rights toggles for this admin (owner / manager; server enforces).
  const rights = permissionCheckboxes(admin.permissions || null, admin.extraControlRights || null);
  const saveRightsBtn = button(`Save rights, ${admin.email}`, async () => {
    saveRightsBtn.disabled = true;
    try {
      const data = await api.adminSetAdminPermissions(admin.id, rights.read(), rights.readExtra());
      if (data && data.admin) admin.permissions = data.admin.permissions;
      show((data && data.message) || "Rights saved.");
    } catch (e) { show(e.message || t("errorGeneric"), true); }
    finally { saveRightsBtn.disabled = false; }
  }, { primary: true });
  children.push(el("h3", { text: "Rights" }));
  children.push(el("p", { class: "hint",
    text: "Turn each right on or off, then tap Save rights. Changes apply at once." }));
  children.push(...rights.nodes, saveRightsBtn);

  // Reset temporary password.
  const temp = textInput({ type: "password", autocomplete: "new-password" });
  const temp2 = textInput({ type: "password", autocomplete: "new-password" });
  const resetBtn = button(t("resetAdminPassword"), async () => {
    if (!temp.value) { show(t("temporaryPassword"), true); return; }
    if (temp.value !== temp2.value) { show(t("passwordMismatch"), true); return; }
    resetBtn.disabled = true;
    try {
      const data = await api.adminResetAdminPassword(admin.id, temp.value);
      temp.value = ""; temp2.value = "";
      show((data && data.message) || t("resetAdminPassword"));
    } catch (e) { show(e.message || t("errorGeneric"), true); }
    finally { resetBtn.disabled = false; }
  }, { primary: true });
  children.push(el("h3", { text: t("resetAdminPassword") }));
  children.push(passwordField(t("temporaryPassword"), temp));
  children.push(field(t("repeatTemporaryPassword"), temp2));
  children.push(resetBtn);

  async function act(fn) {
    try {
      const data = await fn();
      show((data && data.message) || "");
      ctx.nav.back();
    } catch (e) { show(e.message || t("errorGeneric"), true); }
  }
  if (admin.status === "disabled") {
    children.push(button(`${t("enableAdmin")}, ${admin.email}`,
      () => act(() => api.adminEnableAdmin(admin.id)), { good: true }));
  } else {
    children.push(button(`${t("disableAdmin")}, ${admin.email}`,
      () => act(() => api.adminDisableAdmin(admin.id)), { danger: true }));
  }
  // Remove needs a second tap to confirm (no accidental removal).
  let confirmRemove = false;
  const removeBtn = button(`${t("removeAdmin")}, ${admin.email}`, async () => {
    if (!confirmRemove) {
      confirmRemove = true;
      removeBtn.textContent = t("confirmRemoveAdmin");
      removeBtn.setAttribute("aria-label", t("confirmRemoveAdmin"));
      announce(t("confirmRemoveAdmin"), true);
      return;
    }
    removeBtn.disabled = true;
    await act(() => api.adminRemoveAdmin(admin.id));
    removeBtn.disabled = false;
  }, { danger: true });
  children.push(removeBtn);
  children.push(button(t("back"), () => ctx.nav.back()));
  return el("section", {}, children);
}
