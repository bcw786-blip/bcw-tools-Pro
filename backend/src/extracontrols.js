// Extra controls (owner order 2026-12-21): small on/off, limit,
// text, order and style controls the Owner (or an admin given the
// Extra controls right AND that individual control) can change in
// BCW Admin without a code change or app update. Interface values
// are a closed list of safe choices and plain text only: this is
// remote configuration, never remote code. The phone caches the
// last received interface, so a new layout stays after one online
// connection and keeps working offline.
// Every control is enforced on the server at the action it guards;
// the public settings copy is only so the app can explain a closed
// control before the member tries. Defaults preserve today's
// behaviour exactly, so adding this system changes nothing until
// the Owner deliberately moves a control.
import { ApiError } from "./util.js";
import { getJsonSetting, setSetting } from "./db.js";

export const EXTRA_CONTROL_DEFS = [
  // Account and approvals
  { key: "registrationsOpen", group: "Account and approvals",
    type: "boolean", def: true,
    label: "New registrations",
    help: "Off pauses new account registration. Existing members can still log in." },
  { key: "profileChangeRequestsOpen", group: "Account and approvals",
    type: "boolean", def: true,
    label: "Profile change requests",
    help: "Off pauses new profile and name change requests. Requests already waiting stay waiting." },
  { key: "communitySubmissionsOpen", group: "Account and approvals",
    type: "boolean", def: true,
    label: "Community group and channel submissions",
    help: "Off pauses new WhatsApp group and YouTube channel submissions while the approved lists stay visible." },
  // Chat
  { key: "publicChatPostingOpen", group: "Chat",
    type: "boolean", def: true,
    label: "Public chat posting by members",
    help: "Off pauses member posting in Public chat. Reading stays open and the Owner and Admin team can still post." },
  { key: "publicChatLinksOpen", group: "Chat",
    type: "boolean", def: true,
    label: "Links in Public chat",
    help: "Off stops members posting web links in Public chat. The Owner and Admin team can still post links." },
  { key: "adminTeamVoiceNotesOpen", group: "Chat",
    type: "boolean", def: true,
    label: "Voice notes to Admin team",
    help: "Off pauses member voice notes in Message Admin team. Written messages and safety reports still work." },
  { key: "voiceNotesDailyLimit", group: "Chat",
    type: "number", def: 20, min: 0, max: 200, unit: "voice notes per day",
    label: "Member voice notes per day",
    help: "Daily voice note count for ordinary members in Message Admin team. 0 means no daily count limit." },
  { key: "voiceNotesDailyMb", group: "Chat",
    type: "number", def: 10, min: 0, max: 200, unit: "MB per day",
    label: "Member voice note size per day",
    help: "Daily voice note size for ordinary members in Message Admin team, in MB. 0 means no daily size limit." },
  // Cricket
  { key: "cricketMatchRequestsOpen", group: "Live Blind Cricket Matches",
    type: "boolean", def: true,
    label: "New cricket event requests",
    help: "Off pauses new event requests. Matches and scores stay visible." },
  { key: "cricketScoringOpen", group: "Live Blind Cricket Matches",
    type: "boolean", def: true,
    label: "Cricket scoring changes",
    help: "Off pauses scoring and match changes by managers and scorers. Everyone can still view matches and scores." },
  // Announcement
  { key: "announcementVisible", group: "Announcement",
    type: "boolean", def: true,
    label: "Show announcement to members",
    help: "Off hides the announcement without deleting its text. Turn it on to show the same announcement again." },
  // Interface (safe remote configuration; cached on the phone)
  { key: "homeSectionOrder", group: "Interface", type: "choice",
    def: "default", label: "Home section order",
    help: "Choose which Home section comes first after My profile. The phone keeps this order offline after it connects once.",
    options: [
      { value: "default", label: "Default order" },
      { value: "chatFirst", label: "Chat first" },
      { value: "toolsFirst", label: "Tools first" },
      { value: "communityFirst", label: "Community first" },
      { value: "videosFirst", label: "Latest videos first" },
    ] },
  { key: "announcementPosition", group: "Interface", type: "choice",
    def: "top", label: "Announcement position on Home",
    help: "Choose where the announcement appears on Home.",
    options: [
      { value: "top", label: "At the top" },
      { value: "afterProfile", label: "After My profile" },
      { value: "afterJoin", label: "After Join section" },
    ] },
  { key: "homeWelcomeText", group: "Interface", type: "text",
    def: "", maxLength: 160, label: "Home welcome text, English",
    help: "Plain text shown near the top of Home. Leave empty for no welcome text." },
  { key: "homeWelcomeTextUr", group: "Interface", type: "text",
    def: "", maxLength: 160, label: "Home welcome text, Urdu",
    help: "Plain Urdu text shown under the English welcome text. Leave empty for none." },
  { key: "joinHeadingText", group: "Interface", type: "text",
    def: "", maxLength: 80, label: "Join section heading text",
    help: "Plain heading for the Join section. Leave empty to use the built-in heading in each language." },
  { key: "toolsButtonText", group: "Interface", type: "text",
    def: "", maxLength: 60, label: "Tools button text",
    help: "Plain text for the Tools button; the tool count is still added. Leave empty for the built-in text." },
  { key: "communityHeadingText", group: "Interface", type: "text",
    def: "", maxLength: 80, label: "Community heading text",
    help: "Plain heading for the Community section. Leave empty to use the built-in heading in each language." },
  { key: "interfaceAccent", group: "Interface", type: "choice",
    def: "default", label: "App accent colour",
    help: "Choose the accent colour used for headings and selected controls. Dark mode choice stays with each member.",
    options: [
      { value: "default", label: "Default" },
      { value: "green", label: "Green" },
      { value: "blue", label: "Blue" },
      { value: "purple", label: "Purple" },
      { value: "orange", label: "Orange" },
    ] },
  { key: "buttonCorners", group: "Interface", type: "choice",
    def: "rounded", label: "Button corners",
    help: "Choose rounded, square or pill shaped buttons.",
    options: [
      { value: "rounded", label: "Rounded" },
      { value: "square", label: "Square" },
      { value: "pill", label: "Pill" },
    ] },
  { key: "buttonDensity", group: "Interface", type: "choice",
    def: "comfortable", label: "Button spacing",
    help: "Comfortable is the present spacing. Compact puts buttons a little closer together.",
    options: [
      { value: "comfortable", label: "Comfortable" },
      { value: "compact", label: "Compact" },
    ] },
  { key: "homeTextSize", group: "Interface", type: "choice",
    def: "normal", label: "App text size",
    help: "Normal is the present size. Large makes app text and buttons a little larger.",
    options: [
      { value: "normal", label: "Normal" },
      { value: "large", label: "Large" },
    ] },
  { key: "showHomeHints", group: "Interface", type: "boolean",
    def: true, label: "Show Home hint lines",
    help: "Off hides the small explanation lines on Home. Buttons and headings stay." },
  { key: "showVersionOnHome", group: "Interface", type: "boolean",
    def: true, label: "Show app version on Home",
    help: "Off hides the version line in the Account section of Home." },
  { key: "voiceRoomMicLayout", group: "Live Voice Room",
    type: "choice", def: "grid4",
    label: "Voice room mic layout",
    help: "How mic seats are shown in the Live Voice Room. Four in a row is the present design; swiping still moves from one mic to the next in order.",
    options: [
      { value: "grid4", label: "Four mics in a row" },
      { value: "grid3", label: "Three mics in a row" },
      { value: "list", label: "One mic in a row, list" },
    ] },
  { key: "latestVideosCount", group: "Interface", type: "number",
    def: 10, min: 1, max: 10, unit: "videos",
    label: "Latest videos shown on Home",
    help: "How many latest videos Home shows, from 1 to 10." },
];

export const EXTRA_CONTROL_KEYS =
  EXTRA_CONTROL_DEFS.map((d) => d.key);
const DEF_BY_KEY = Object.fromEntries(
  EXTRA_CONTROL_DEFS.map((d) => [d.key, d]));

export function extraControlDefaults() {
  return Object.fromEntries(
    EXTRA_CONTROL_DEFS.map((d) => [d.key, d.def]));
}

/** Clean one value; returns undefined when it is not acceptable. */
export function cleanExtraControlValue(key, value) {
  const def = DEF_BY_KEY[key];
  if (!def) return undefined;
  if (def.type === "boolean") {
    if (value === true || value === 1 || value === "1"
        || value === "on" || value === "true") return true;
    if (value === false || value === 0 || value === "0"
        || value === "off" || value === "false") return false;
    return undefined;
  }
  if (def.type === "choice") {
    const v = String(value ?? "").trim();
    return def.options.some((o) => o.value === v) ? v : undefined;
  }
  if (def.type === "text") {
    if (typeof value !== "string") return undefined;
    const v = value.replace(/[\u0000-\u001f\u007f]/g, " ")
      .replace(/\s+/g, " ").trim();
    return v.length <= def.maxLength ? v : undefined;
  }
  const n = Number(value);
  if (!Number.isFinite(n)) return undefined;
  const rounded = Math.round(n);
  if (rounded < def.min || rounded > def.max) return undefined;
  return rounded;
}

export async function getExtraControls(env) {
  const saved = await getJsonSetting(env, "extra_controls", {});
  const out = extraControlDefaults();
  if (saved && typeof saved === "object" && !Array.isArray(saved)) {
    for (const key of EXTRA_CONTROL_KEYS) {
      if (saved[key] === undefined) continue;
      const clean = cleanExtraControlValue(key, saved[key]);
      if (clean !== undefined) out[key] = clean;
    }
  }
  return out;
}

/** Save a partial map after validating every entry. */
export async function setExtraControls(env, partial) {
  if (!partial || typeof partial !== "object"
      || Array.isArray(partial)) {
    throw new ApiError(400, "extra_controls_invalid",
      "Extra controls must be sent as named on, off or number values.");
  }
  const clean = {};
  for (const [key, value] of Object.entries(partial)) {
    const cleaned = cleanExtraControlValue(key, value);
    if (cleaned === undefined) {
      const def = DEF_BY_KEY[key];
      throw new ApiError(400, "extra_controls_invalid",
        def
          ? `${def.label} must be ${def.type === "boolean"
              ? "on or off"
              : def.type === "choice"
                ? `one of: ${def.options.map((o) => o.label).join(", ")}`
                : def.type === "text"
                  ? `plain text up to ${def.maxLength} characters`
                  : `a whole number from ${def.min} to ${def.max}`}.`
          : "One extra control name is not known.");
    }
    clean[key] = cleaned;
  }
  const saved = await getJsonSetting(env, "extra_controls", {});
  const next = (saved && typeof saved === "object"
    && !Array.isArray(saved)) ? { ...saved } : {};
  for (const key of Object.keys(next)) {
    if (!EXTRA_CONTROL_KEYS.includes(key)) delete next[key];
  }
  const before = await getExtraControls(env);
  const changed = {};
  for (const [key, value] of Object.entries(clean)) {
    if (before[key] !== value) changed[key] = value;
  }
  Object.assign(next, clean);
  await setSetting(env, "extra_controls", JSON.stringify(next));
  return { controls: await getExtraControls(env), changed };
}

const CLOSED_MESSAGES = {
  registrationsOpen:
    "New registrations are paused for now. Please try again later. "
    + "نئی رجسٹریشن فی الحال بند ہے۔ بعد میں دوبارہ کوشش کریں۔",
  profileChangeRequestsOpen:
    "Profile change requests are paused for now. Your profile "
    + "stays as it is. پروفائل تبدیلی کی درخواستیں فی الحال بند ہیں۔",
  communitySubmissionsOpen:
    "New group and channel submissions are paused for now. "
    + "نئی گروپ اور چینل درخواستیں فی الحال بند ہیں۔",
  publicChatPostingOpen:
    "Posting in Public chat is paused for now. You can still read "
    + "messages and message the Admin team. "
    + "Public chat میں پیغام بھیجنا فی الحال بند ہے۔",
  publicChatLinksOpen:
    "Links are not allowed in Public chat right now. Please write "
    + "your message without the link. "
    + "Public chat میں فی الحال لنک بھیجنا بند ہے۔",
  adminTeamVoiceNotesOpen:
    "Voice notes to the Admin team are paused for now. Please "
    + "write a text message. ایڈمن ٹیم کو وائس نوٹ فی الحال بند ہیں۔",
  cricketMatchRequestsOpen:
    "New cricket event requests are paused for now. "
    + "کرکٹ ایونٹ کی نئی درخواستیں فی الحال بند ہیں۔",
  cricketScoringOpen:
    "Cricket scoring changes are paused for now. Matches and "
    + "scores can still be viewed. "
    + "کرکٹ اسکورنگ میں تبدیلی فی الحال بند ہے۔",
};

/** Throw a plain paused error when a boolean control is off. */
export async function assertExtraControlOpen(env, key) {
  const controls = await getExtraControls(env);
  if (controls[key] !== true) {
    throw new ApiError(403, "extra_control_closed",
      CLOSED_MESSAGES[key]
        || "This is paused for now. یہ سہولت فی الحال بند ہے۔");
  }
  return controls;
}

/** Definitions safe to show in BCW Admin (labels, help, choices). */
export function extraControlDefinitions() {
  return EXTRA_CONTROL_DEFS.map((d) => ({ ...d }));
}

/** The copy phones receive and cache. Interface values plus the
 *  closed/open states the app explains before a member tries.
 *  No secrets and no executable content ever belong here. */
export function publicExtraControls(controls) {
  const all = { ...extraControlDefaults(), ...(controls || {}) };
  const keys = [
    "registrationsOpen", "profileChangeRequestsOpen",
    "communitySubmissionsOpen", "publicChatPostingOpen",
    "publicChatLinksOpen", "adminTeamVoiceNotesOpen",
    "cricketMatchRequestsOpen", "cricketScoringOpen",
    "announcementVisible", "homeSectionOrder",
    "announcementPosition", "homeWelcomeText", "homeWelcomeTextUr",
    "joinHeadingText", "toolsButtonText", "communityHeadingText",
    "interfaceAccent", "buttonCorners", "buttonDensity",
    "homeTextSize", "showHomeHints", "showVersionOnHome",
    "latestVideosCount", "voiceRoomMicLayout",
  ];
  return Object.fromEntries(keys.map((k) => [k, all[k]]));
}
