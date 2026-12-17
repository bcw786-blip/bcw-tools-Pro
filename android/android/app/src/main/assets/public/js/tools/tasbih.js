// tasbih.js - counter with target, vibration at target, saved count.
// The big button's label always speaks the current count and target.
import { el, button, field, textInput, announce } from "../ui.js";
import { toolScreen } from "./common.js";

export function tasbihTool(ctx) {
  let count = Number(localStorage.getItem("bcw_tasbih_count")) || 0;
  let target = Number(localStorage.getItem("bcw_tasbih_target")) || 33;
  const display = el("p", { class: "big-display", role: "status" });
  const targetSelect = el("select", { "aria-label": "Target count" }, [
    el("option", { value: "33", text: "33" }),
    el("option", { value: "99", text: "99" }),
    el("option", { value: "100", text: "100" }),
    el("option", { value: "500", text: "500" }),
    el("option", { value: "1000", text: "1000" }),
  ]);
  targetSelect.value = String([33, 99, 100, 500, 1000].includes(target) ? target : 33);
  const custom = textInput({ type: "number", min: 1, inputmode: "numeric" });

  const countBtn = button("", () => {
    count += 1;
    localStorage.setItem("bcw_tasbih_count", String(count));
    show();
    if (count === target) {
      announce(`Target reached. ${count} of ${target}.`);
      if (navigator.vibrate) navigator.vibrate([200, 100, 200]);
    } else if (count % 10 === 0) {
      announce(`${count} of ${target}`);
      if (navigator.vibrate) navigator.vibrate(40);
    }
  }, { primary: true });

  function show() {
    display.textContent = `${count} / ${target}`;
    display.setAttribute("aria-label", `Count ${count} of ${target}`);
    countBtn.textContent = `Count, ${count} of ${target}`;
    countBtn.setAttribute("aria-label", `Count. Current ${count} of ${target}. Tap to add one.`);
  }
  targetSelect.addEventListener("change", () => {
    target = Number(targetSelect.value);
    localStorage.setItem("bcw_tasbih_target", String(target));
    show(); announce(`Target ${target}. Count ${count}.`);
  });
  show();
  return toolScreen(ctx, "Tasbih Counter", [
    display, countBtn,
    field("Target count", targetSelect),
    field("Custom target", custom),
    button("Set custom target", () => {
      const v = parseInt(custom.value, 10);
      if (!v || v < 1) { announce("Enter a target of 1 or more.", true); return; }
      target = v; localStorage.setItem("bcw_tasbih_target", String(target));
      show(); announce(`Target ${target}. Count ${count}.`);
    }),
    button("Reset count to zero", () => {
      count = 0; localStorage.setItem("bcw_tasbih_count", "0");
      show(); announce("Count reset to zero.");
    }, { danger: true }),
  ]);
}
