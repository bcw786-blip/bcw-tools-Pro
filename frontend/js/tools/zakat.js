// zakat.js - zakat (2.5% above nisab) and everyday percent calculations.
import { el, button, field, textInput, announce } from "../ui.js";
import { toolScreen, statusLine } from "./common.js";

const money = (n) => Math.round(n * 100) / 100;

export function zakatTool(ctx) {
  const status = statusLine();
  const wealth = textInput({ type: "number", step: "any", inputmode: "decimal", min: 0 });
  const nisab = textInput({ type: "number", step: "any", inputmode: "decimal", min: 0 });
  const zakatResult = el("p", { class: "detail-field", role: "status", text: "Zakat result will appear here." });

  const percent = textInput({ type: "number", step: "any", inputmode: "decimal" });
  const ofAmount = textInput({ type: "number", step: "any", inputmode: "decimal" });
  const percentResult = el("p", { class: "detail-field", role: "status", text: "Percent result will appear here." });

  return toolScreen(ctx, "Zakat and Percent Calculator", [
    el("h3", { text: "Zakat" }),
    el("p", { class: "hint", text: "Zakat is 2.5 percent of zakatable wealth when it reaches the nisab. "
      + "Enter the nisab value in your currency; this tool does not fetch gold or silver prices." }),
    field("Zakatable wealth", wealth),
    field("Nisab threshold", nisab),
    status.node,
    button("Calculate zakat", () => {
      const w = Number(wealth.value), n = Number(nisab.value);
      if (wealth.value === "" || Number.isNaN(w)) { announce("Enter zakatable wealth.", true); return; }
      if (nisab.value !== "" && w < n) {
        zakatResult.textContent = `Wealth ${w} is below nisab ${n}. Zakat due: 0.`;
      } else {
        zakatResult.textContent = `Zakat due: ${money(w * 0.025)} (2.5 percent of ${w}).`;
      }
      announce(zakatResult.textContent);
    }, { primary: true }),
    zakatResult,
    el("h3", { text: "Percent" }),
    field("Percent", percent),
    field("Of amount", ofAmount),
    button("Calculate percent", () => {
      const p = Number(percent.value), a = Number(ofAmount.value);
      if (percent.value === "" || ofAmount.value === "") {
        announce("Enter percent and amount.", true); return;
      }
      const part = money(a * p / 100);
      percentResult.textContent = `${p} percent of ${a} = ${part}. `
        + `After increase: ${money(a + part)}. After decrease or discount: ${money(a - part)}.`;
      announce(percentResult.textContent);
    }, { primary: true }),
    percentResult,
  ]);
}
