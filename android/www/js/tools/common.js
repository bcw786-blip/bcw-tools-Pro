// common.js - shared shell for every tool: heading, Back (focus returns to
// the tool button on Home), then the tool's own labelled controls.
import { el, button, heading } from "../ui.js";
import { t } from "../i18n.js";

export function toolScreen(ctx, title, children) {
  return el("section", {}, [
    heading(title),
    button(t("back"), () => ctx.nav.back()),
    ...children,
  ]);
}
export function statusLine() {
  const p = el("p", { class: "hint", role: "status" });
  return {
    node: p,
    ok(msg) { p.className = "success"; p.textContent = msg; },
    err(msg) { p.className = "error"; p.textContent = msg; },
    info(msg) { p.className = "hint"; p.textContent = msg; },
  };
}
