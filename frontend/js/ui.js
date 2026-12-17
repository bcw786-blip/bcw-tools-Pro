// ui.js - tiny DOM helpers shared by every screen and tool.
// Accessibility rules baked in here:
//  - one control = one swipe stop, labelled "name, count/state" where relevant
//  - every screen change announces and moves focus to its heading
//  - going back returns focus to the control that opened the screen
let uid = 0;
export function nextId(prefix = "bcw") { uid += 1; return `${prefix}-${uid}`; }

export function el(tag, attrs = {}, children = []) {
  const node = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (v === null || v === undefined || v === false) continue;
    if (k === "class") node.className = v;
    else if (k === "text") node.textContent = v;
    else if (k.startsWith("on") && typeof v === "function") node.addEventListener(k.slice(2), v);
    else if (k === "dataset") Object.assign(node.dataset, v);
    else node.setAttribute(k, v === true ? "" : String(v));
  }
  for (const c of [].concat(children)) {
    if (c === null || c === undefined || c === false) continue;
    node.append(c.nodeType ? c : document.createTextNode(String(c)));
  }
  return node;
}

// A button whose accessible name is exactly `label` (one swipe stop).
// `visible` may differ when the visible text is shorter than the spoken label.
export function button(label, onClick, opts = {}) {
  const b = el("button", {
    type: "button",
    class: "btn" + (opts.primary ? " btn-primary" : "") + (opts.good ? " btn-good" : "")
      + (opts.danger ? " btn-danger" : "") + (opts.inline ? " btn-inline" : ""),
    id: opts.id || undefined,
    "aria-label": opts.visible && opts.visible !== label ? label : undefined,
    onclick: onClick,
  }, opts.visible || label);
  if (opts.disabled) b.disabled = true;
  return b;
}

export function heading(text, level = 2) {
  return el("h" + level, { tabindex: "-1", class: "screen-heading", text });
}

// Labelled field: label is tied to the input, hint is described-by.
export function field(labelText, input, hintText) {
  const wrap = el("div");
  if (!input.id) input.id = nextId("field");
  wrap.append(el("label", { for: input.id, text: labelText }));
  if (hintText) {
    const hintId = nextId("hint");
    wrap.append(el("p", { class: "hint", id: hintId, text: hintText }));
    input.setAttribute("aria-describedby", hintId);
  }
  wrap.append(input);
  return wrap;
}
export function textInput(opts = {}) {
  return el("input", {
    type: opts.type || "text", autocomplete: opts.autocomplete || undefined,
    inputmode: opts.inputmode || undefined, placeholder: opts.placeholder || undefined,
    value: opts.value || undefined, required: opts.required || undefined,
    min: opts.min, max: opts.max, step: opts.step, "aria-label": opts.ariaLabel || undefined,
  });
}

export function announce(message, assertive = false) {
  const box = document.getElementById(assertive ? "announcer-assertive" : "announcer");
  if (!box) return;
  box.textContent = "";
  // Clearing first, then setting, makes repeat messages announce again.
  setTimeout(() => { box.textContent = message; }, 40);
}

export async function copyText(text, doneMessage) {
  try {
    await navigator.clipboard.writeText(text);
  } catch {
    const ta = el("textarea", { class: "visually-hidden", "aria-hidden": "true" });
    ta.value = text; document.body.append(ta); ta.select();
    document.execCommand("copy"); ta.remove();
  }
  if (doneMessage) announce(doneMessage);
}

export function formatDate(value) {
  if (!value) return "";
  const d = new Date(value);
  if (Number.isNaN(d.getTime())) return String(value);
  // 12-hour clock with am/pm: "17 Dec 2026, 3:11 am Pakistan time".
  // A bare 24-hour "03:11" / "22:06" is easy to mishear as mixed digits.
  return d.toLocaleString("en-GB", { dateStyle: "medium", timeStyle: "short",
    timeZone: "Asia/Karachi", hourCycle: "h12" })
    .replace(/, 0(?=\d:)/, ", ") + " Pakistan time";
}
export function formatBytes(n) {
  const num = Number(n) || 0;
  if (num < 1024) return `${num} bytes`;
  if (num < 1024 * 1024) return `${(num / 1024).toFixed(1)} KB`;
  return `${(num / (1024 * 1024)).toFixed(1)} MB`;
}
export function downloadBlob(blob, filename) {
  const url = URL.createObjectURL(blob);
  const a = el("a", { href: url, download: filename, class: "visually-hidden" });
  document.body.append(a); a.click(); a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 4000);
}
