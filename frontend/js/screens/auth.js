// auth.js - login, register, email verification code, waiting-for-approval
// (auto-poll), forgot password by email code. The app opens here.
// The verification screen deliberately has ONLY: instruction, code field,
// Verify, Send a new code. (Email/password are never asked again there.)
import { el, button, heading, field, textInput, announce } from "../ui.js";
import { api } from "../api.js";
import { errorMessage } from "../http.js";
import { store } from "../store.js";
import { deviceInfo, locationChoice, storedGps, requestGpsOnce, declineLocation, detectDialCode } from "../device.js";

// Registration rules (owner, 2026-12-17), same wording as the backend.
const GMAIL_ONLY_MESSAGE =
  "Please use a Gmail address ending in @gmail.com. " +
  "براہ کرم @gmail.com پر ختم ہونے والا Gmail ایڈریس استعمال کریں۔";
const GENDER_REQUIRED_MESSAGE =
  "Please select your gender: Male, Female or Other. " +
  "براہ کرم اپنی جنس منتخب کریں: مرد، عورت یا دیگر۔";
const GENDER_OPTIONS = [
  ["male", "Male مرد"], ["female", "Female عورت"], ["other", "Other دیگر"],
];
import { t, getLanguage } from "../i18n.js";

export function pickUser(data) { return (data && data.user) || data || {}; }
export function userStatus(user) {
  const s = String((user && (user.status || user.state)) || "").toLowerCase();
  if (["approved", "active"].includes(s)) return "approved";
  if (["blocked", "banned"].includes(s)) return "blocked";
  if (["unverified", "email_unverified", "verify"].includes(s)) return "unverified";
  return "waiting"; // waiting / pending / anything else = not yet approved
}

// Route after any successful auth response that carries a token + user.
export function routeAfterAuth(ctx, data) {
  const user = pickUser(data);
  if (data && data.token) store.userToken = data.token;
  const status = userStatus(user);
  if (status === "approved") { ctx.openHome(user); return; }
  if (status === "blocked") { announce(t("blocked"), true); ctx.openLogin(); return; }
  if (status === "unverified") {
    if (user.email) store.pendingEmail = user.email;
    ctx.nav.reset((c) => verifyScreen(c)); return;
  }
  ctx.nav.reset((c) => waitingScreen(c));
}

function statusLine() {
  const p = el("p", { class: "hint", role: "status" });
  return {
    node: p,
    ok(msg) { msg = errorMessage(msg); p.className = "success"; p.textContent = msg; announce(msg); },
    err(msg) { msg = errorMessage(msg); p.className = "error"; p.textContent = msg; announce(msg, true); },
    info(msg) { msg = errorMessage(msg); p.className = "hint"; p.textContent = msg; announce(msg); },
  };
}
async function run(btn, status, fn) {
  btn.disabled = true;
  try { await fn(); }
  catch (e) {
    let msg = errorMessage(e);
    const left = e.data && (e.data.attemptsRemaining ?? e.data.attempts_left);
    if (left !== undefined && left !== null) msg += ` Attempts remaining: ${left}.`;
    const wait = e.data && (e.data.retryAfterSeconds ?? e.data.retry_after_seconds);
    if (wait) msg += ` Please wait ${wait} seconds.`;
    status.err(msg);
  } finally { btn.disabled = false; }
}

export function loginScreen(ctx) {
  const status = statusLine();
  const email = textInput({ type: "email", autocomplete: "email", inputmode: "email" });
  const password = textInput({ type: "password", autocomplete: "current-password" });
  const loginBtn = button(t("login"), () => run(loginBtn, status, async () => {
    if (!email.value.trim() || !password.value) { status.err(`${t("email")}. ${t("password")}.`); return; }
    store.pendingEmail = email.value.trim();
    const data = await api.login({
      email: email.value.trim(), password: password.value, ...(storedGps() || {}),
      device: deviceInfo(), language: getLanguage(),
    });
    routeAfterAuth(ctx, data);
  }), { primary: true });
  const node = el("section", {}, [
    heading(t("login")),
    field(t("email"), email),
    field(t("password"), password),
    status.node,
    loginBtn,
    button(t("forgotPassword"), () => ctx.nav.show((c) => forgotScreen(c))),
    button(t("noAccount"), () => ctx.nav.show((c) => registerScreen(c))),
  ]);
  return node;
}

export function registerScreen(ctx) {
  const status = statusLine();
  const name = textInput({ autocomplete: "name" });
  const email = textInput({ type: "email", autocomplete: "email", inputmode: "email" });
  const whatsapp = textInput({ type: "tel", autocomplete: "tel", inputmode: "tel" });
  // Example starts with the detected country's dial code (default +92);
  // the user types their own full number with country code.
  const dialCode = detectDialCode();
  const whatsappHint =
    `Write your full WhatsApp number with country code. Example: ${dialCode}3001234567. ` +
    `مکمل واٹس ایپ نمبر ملکی کوڈ کے ساتھ لکھیں۔ مثال: ${dialCode}3001234567۔`;
  // Gender: heading + three plain buttons, each its own swipe stop,
  // exactly like the native app. (Radio inputs inside labels in a
  // fieldset were skipped by some screen readers' swipe order, and
  // the legend was not a stop at all; the user then only heard
  // "select gender" from Create account. 2026-12-18.)
  let genderValue = "";
  const genderHeading = el("h3", {
    tabindex: "-1", class: "gender-heading", text: "Gender جنس",
  });
  const genderButtons = GENDER_OPTIONS.map(([value, label]) => {
    const btn = button(label, () => {
      genderValue = value;
      paintGender();
      announce(label + ", selected");
    });
    btn.classList.add("gender-option");
    btn.setAttribute("aria-pressed", "false");
    return { value, label, btn };
  });
  function paintGender() {
    for (const g of genderButtons) {
      const sel = g.value === genderValue;
      g.btn.textContent = g.label + (sel ? ", selected" : "");
      g.btn.setAttribute("aria-pressed", sel ? "true" : "false");
    }
  }
  const genderNodes = [
    genderHeading,
    el("p", { class: "hint", text: "Choose your gender: Male, Female or Other. This is asked only once. اپنی جنس منتخب کریں: مرد، عورت یا دیگر۔ یہ صرف ایک بار پوچھا جاتا ہے۔" }),
    ...genderButtons.map((g) => g.btn),
  ];
  const selectedGender = () => genderValue;
  const city = textInput({ autocomplete: "address-level2" });
  // Location asked once, optional, explained first. Decline = normal app.
  const locNodes = [];
  if (!locationChoice()) {
    const shareBtn = button(t("shareLocation"), async () => {
      try { await requestGpsOnce(); status.ok(t("locationShared")); }
      catch { declineLocation(); status.info(t("locationDeclined")); }
      locNodes.forEach((n) => n.remove());
    });
    const noBtn = button(t("noLocation"), () => {
      declineLocation(); status.info(t("locationDeclined"));
      locNodes.forEach((n) => n.remove());
    });
    locNodes.push(el("p", { class: "hint", text: t("locationWhy") }), shareBtn, noBtn);
  }
  const password = textInput({ type: "password", autocomplete: "new-password" });
  const btn = button(t("createAccount"), () => run(btn, status, async () => {
    if (!name.value.trim() || !email.value.trim() || !whatsapp.value.trim() || !password.value) {
      status.err(`${t("fullName")}. ${t("email")}. ${t("whatsapp")}. ${t("password")}.`); return;
    }
    if (!email.value.trim().toLowerCase().endsWith("@gmail.com")) {
      status.err(GMAIL_ONLY_MESSAGE); email.focus(); return;
    }
    const gender = selectedGender();
    if (!gender) {
      status.err(GENDER_REQUIRED_MESSAGE);
      // Land on the gender heading: next swipes are the hint,
      // Male, Female, Other. Delayed so the error announcement
      // is heard before the heading speaks over it.
      setTimeout(() => genderHeading.focus(), 700);
      return;
    }
    if (password.value.length < 8) { status.err(t("passwordTooShort")); password.focus(); return; }
    const data = await api.register({
      name: name.value.trim(), email: email.value.trim(),
      whatsapp: whatsapp.value.trim(), gender, password: password.value,
      city: city.value.trim(), ...(storedGps() || {}),
      device: deviceInfo(), language: getLanguage(),
    });
    store.pendingEmail = email.value.trim();
    if (data && data.token) store.userToken = data.token;
    // Next step is always the code screen (unless backend already approved).
    // Even if the email could not be sent, the code screen has
    // "Send a new code", so the user is never stranded.
    if (data && data.message) announce(errorMessage(data.message));
    if (userStatus(pickUser(data)) === "approved" && data.token) ctx.openHome(pickUser(data));
    else ctx.nav.reset((c) => verifyScreen(c, data && data.emailSent === false ? errorMessage(data.message) : ""));
  }), { primary: true });
  return el("section", {}, [
    heading(t("register")),
    field(t("fullName"), name),
    field(t("email"), email, GMAIL_ONLY_MESSAGE),
    field(t("whatsapp"), whatsapp, whatsappHint),
    ...genderNodes,
    field(t("yourCity"), city),
    ...locNodes,
    field(t("password"), password),
    el("p", { class: "hint", text: t("passwordHint") }),
    status.node, btn,
    button(t("haveAccount"), () => ctx.nav.reset((c) => loginScreen(c))),
  ]);
}

export function verifyScreen(ctx, initialMessage = "") {
  const status = statusLine();
  const code = textInput({
    inputmode: "numeric", autocomplete: "one-time-code",
    ariaLabel: t("code"),
  });
  code.setAttribute("maxlength", "10");
  const verifyBtn = button(t("verify"), () => run(verifyBtn, status, async () => {
    const value = code.value.trim();
    if (!value) { status.err(t("code")); code.focus(); return; }
    const data = await api.verify(store.pendingEmail, value);
    routeAfterAuth(ctx, data); // normally -> waiting screen, auto-polling
  }), { primary: true });
  const resendBtn = button(t("resendCode"), () => run(resendBtn, status, async () => {
    const data = await api.resend(store.pendingEmail);
    status.ok((data && data.message) || t("resendCode"));
  }));
  if (initialMessage) status.err(initialMessage);
  // Code only + Verify + Send a new code. Nothing else on this screen.
  return el("section", {}, [
    heading(t("verifyTitle")),
    el("p", { text: t("verifyHint") }),
    field(t("code"), code),
    status.node, verifyBtn, resendBtn,
  ]);
}

export function waitingScreen(ctx) {
  const status = statusLine();
  let stopped = false;
  async function check(manual) {
    if (manual) status.info(t("checkingApproval"));
    try {
      const data = await api.me();
      if (stopped) return;
      const user = pickUser(data);
      const s = userStatus(user);
      if (s === "approved") { announce(t("approvedNow")); ctx.openHome(user); }
      else if (s === "blocked") status.err(t("blocked"));
      else if (manual) status.info(t("waitingTitle"));
    } catch (e) {
      if (stopped) return;
      if (e.status === 401) { store.clearUser(); ctx.openLogin(); }
      else if (manual) status.err(errorMessage(e));
      // Silent on background polls: a dropped connection must not nag.
    }
  }
  const timer = setInterval(() => check(false), 5000); // auto-refresh on approval
  const node = el("section", {}, [
    heading(t("waitingTitle")),
    el("p", { text: t("waitingHint") }),
    status.node,
    button(t("checkingApproval"), () => check(true), { primary: true }),
    button(t("logout"), () => { store.clearUser(); ctx.openLogin(); }),
  ]);
  node._cleanup = () => { stopped = true; clearInterval(timer); };
  check(false);
  return node;
}

export function forgotScreen(ctx) {
  const status = statusLine();
  const email = textInput({ type: "email", autocomplete: "email", inputmode: "email" });
  const btn = button(t("sendResetCode"), () => run(btn, status, async () => {
    if (!email.value.trim()) { status.err(t("email")); return; }
    store.pendingEmail = email.value.trim();
    await api.forgot(email.value.trim());
    ctx.nav.show((c) => resetScreen(c));
  }), { primary: true });
  return el("section", {}, [
    heading(t("forgotPassword")),
    el("p", { text: t("forgotHint") }),
    field(t("email"), email),
    status.node, btn,
    button(t("back"), () => ctx.nav.back()),
  ]);
}

export function resetScreen(ctx) {
  const status = statusLine();
  const code = textInput({ inputmode: "numeric", autocomplete: "one-time-code" });
  const password = textInput({ type: "password", autocomplete: "new-password" });
  const btn = button(t("setNewPassword"), () => run(btn, status, async () => {
    if (!code.value.trim() || !password.value) { status.err(`${t("code")}. ${t("newPassword")}.`); return; }
    if (password.value.length < 8) { status.err(t("passwordTooShort")); password.focus(); return; }
    const data = await api.reset(store.pendingEmail, code.value.trim(), password.value);
    if (data && data.token) routeAfterAuth(ctx, data);
    else { announce(t("setNewPassword")); ctx.openLogin(); }
  }), { primary: true });
  const resendBtn = button(t("resendCode"), () => run(resendBtn, status, async () => {
    await api.forgot(store.pendingEmail);
    status.ok(t("resendCode"));
  }));
  return el("section", {}, [
    heading(t("resetTitle")),
    el("p", { text: t("resetHint") }),
    field(t("code"), code),
    field(t("newPassword"), password),
    el("p", { class: "hint", text: t("passwordHint") }),
    status.node, btn, resendBtn,
    button(t("back"), () => ctx.nav.back()),
  ]);
}
