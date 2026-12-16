// password-generator.js - strong passwords with crypto.getRandomValues.
// Generated here only: never sent to the server, never stored.
import { el, button, field, textInput, announce, copyText } from "../ui.js";
import { toolScreen, statusLine } from "./common.js";

const SETS = {
  lower: "abcdefghijkmnopqrstuvwxyz",
  upper: "ABCDEFGHJKLMNPQRSTUVWXYZ",
  digits: "23456789",
  symbols: "!@#$%^&*()-_=+[]{}<>?",
};
function randomInt(max) {
  const buf = new Uint32Array(1);
  const limit = Math.floor(0xffffffff / max) * max;
  do { crypto.getRandomValues(buf); } while (buf[0] >= limit);
  return buf[0] % max;
}

export function passwordGeneratorTool(ctx) {
  const status = statusLine();
  const length = textInput({ type: "number", min: 8, max: 64, value: "16", inputmode: "numeric" });
  const toggles = {};
  const toggleBox = el("div");
  for (const [key, label] of [
    ["lower", "Lowercase letters"], ["upper", "Uppercase letters"],
    ["digits", "Numbers"], ["symbols", "Symbols"],
  ]) {
    const box = el("input", { type: "checkbox", id: `pw-${key}` });
    box.checked = true;
    toggles[key] = box;
    const lab = el("label", { for: `pw-${key}` });
    lab.append(box, document.createTextNode(` ${label}, on`));
    box.addEventListener("change", () => {
      lab.lastChild.textContent = ` ${label}, ${box.checked ? "on" : "off"}`;
      announce(lab.textContent.trim());
    });
    toggleBox.append(lab);
  }
  const output = textInput({ autocomplete: "off", ariaLabel: "Generated password" });
  output.readOnly = true;
  const strength = el("p", { class: "detail-field", role: "status", text: "No password generated yet." });

  return toolScreen(ctx, "Password Generator", [
    el("p", { class: "hint", text: "Passwords are made on this device only. They are not sent anywhere or saved." }),
    field("Password length", length),
    toggleBox, status.node,
    button("Generate password", () => {
      const chosen = Object.keys(SETS).filter((k) => toggles[k].checked);
      if (!chosen.length) { status.err("Turn on at least one kind of character."); announce(status.node.textContent, true); return; }
      const len = Math.min(64, Math.max(8, Number(length.value) || 16));
      const pool = chosen.map((k) => SETS[k]).join("");
      // Guarantee one of each chosen kind, then fill, then shuffle.
      const chars = chosen.map((k) => SETS[k][randomInt(SETS[k].length)]);
      while (chars.length < len) chars.push(pool[randomInt(pool.length)]);
      for (let i = chars.length - 1; i > 0; i--) {
        const j = randomInt(i + 1); [chars[i], chars[j]] = [chars[j], chars[i]];
      }
      output.value = chars.join("");
      const bits = Math.round(len * Math.log2(pool.length));
      strength.textContent = `Password ready, ${len} characters, about ${bits} bits of strength. `
        + (bits >= 80 ? "Very strong." : bits >= 60 ? "Strong." : "Use a longer password for important accounts.");
      announce(strength.textContent);
    }, { primary: true }),
    field("Generated password", output),
    strength,
    button("Copy password", () => {
      if (!output.value) { announce("Generate a password first.", true); return; }
      copyText(output.value, "Password copied.");
    }),
    button("Show or hide password", () => {
      output.type = output.type === "password" ? "text" : "password";
      announce(output.type === "password" ? "Password hidden." : "Password shown.");
    }),
  ]);
}
