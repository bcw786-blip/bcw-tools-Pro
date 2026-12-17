// text-tools.js - counts and case/clean-up transforms. Result replaces the
// text and is announced with its new character/word count.
import { el, button, field, announce, copyText } from "../ui.js";
import { toolScreen } from "./common.js";

export function textToolsTool(ctx) {
  const text = el("textarea", { class: "large", "aria-label": "Text" });
  const counts = el("p", { class: "detail-field", role: "status", text: "0 characters, 0 words, 0 lines" });
  function updateCounts() {
    const v = text.value;
    const words = v.trim() ? v.trim().split(/\s+/).length : 0;
    const lines = v ? v.split("\n").length : 0;
    counts.textContent = `${v.length} characters, ${words} words, ${lines} lines`;
  }
  text.addEventListener("input", updateCounts);
  function transform(label, fn) {
    text.value = fn(text.value);
    updateCounts();
    announce(`${label} done. ${counts.textContent}.`);
  }
  return toolScreen(ctx, "Text Tools", [
    field("Text", text),
    counts,
    button("Count characters and words", () => { updateCounts(); announce(counts.textContent); }, { primary: true }),
    button("UPPERCASE", () => transform("Uppercase", (v) => v.toUpperCase())),
    button("lowercase", () => transform("Lowercase", (v) => v.toLowerCase())),
    button("Title Case Every Word", () =>
      transform("Title case", (v) => v.toLowerCase().replace(/(^|\s)\S/g, (m) => m.toUpperCase()))),
    button("Sentence case", () =>
      transform("Sentence case", (v) => v.toLowerCase().replace(/(^\s*\S|[.!?]\s+\S)/g, (m) => m.toUpperCase()))),
    button("Remove extra spaces", () =>
      transform("Remove extra spaces", (v) => v.replace(/[ \t]+/g, " ").replace(/ +\n/g, "\n"))),
    button("Remove empty lines", () =>
      transform("Remove empty lines", (v) => v.split("\n").filter((l) => l.trim()).join("\n"))),
    button("Reverse text", () => transform("Reverse", (v) => [...v].reverse().join(""))),
    button("Copy text", () => copyText(text.value, "Text copied.")),
    button("Clear text", () => { text.value = ""; updateCounts(); announce("Text cleared."); }, { danger: true }),
  ]);
}
