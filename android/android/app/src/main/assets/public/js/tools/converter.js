// converter.js - unit conversion (length, weight, temperature, volume)
// plus currency conversion with a rate the user enters.
// Honest stub: no live currency rates are fetched (no API key / paid feed
// is assumed); the rate field is clearly labelled so nobody is misled.
import { el, button, field, textInput, announce } from "../ui.js";
import { toolScreen, statusLine } from "./common.js";

const UNITS = {
  length: { label: "Length", base: "metre", units: {
    metre: 1, kilometre: 1000, centimetre: 0.01, millimetre: 0.001,
    mile: 1609.344, yard: 0.9144, foot: 0.3048, inch: 0.0254 } },
  weight: { label: "Weight", base: "kilogram", units: {
    kilogram: 1, gram: 0.001, milligram: 0.000001,
    pound: 0.45359237, ounce: 0.028349523125, tonne: 1000 } },
  volume: { label: "Volume", base: "litre", units: {
    litre: 1, millilitre: 0.001, gallon: 3.785411784, cup: 0.2365882365 } },
  temperature: { label: "Temperature", units: { celsius: 1, fahrenheit: 1, kelvin: 1 } },
};
function convertTemp(value, from, to) {
  const c = from === "celsius" ? value : from === "fahrenheit" ? (value - 32) * 5 / 9 : value - 273.15;
  return to === "celsius" ? c : to === "fahrenheit" ? c * 9 / 5 + 32 : c + 273.15;
}

export function converterTool(ctx) {
  const status = statusLine();
  const category = el("select", { "aria-label": "Conversion type" },
    Object.entries(UNITS).map(([k, v]) => el("option", { value: k, text: v.label })));
  const from = el("select", { "aria-label": "From unit" });
  const to = el("select", { "aria-label": "To unit" });
  const amount = textInput({ type: "number", step: "any", inputmode: "decimal" });
  const result = el("p", { class: "detail-field", role: "status", text: "Result will appear here." });

  function fillUnits() {
    const units = Object.keys(UNITS[category.value].units);
    for (const sel of [from, to]) {
      sel.replaceChildren(...units.map((u) => el("option", { value: u, text: u })));
    }
    to.selectedIndex = Math.min(1, units.length - 1);
  }
  category.addEventListener("change", fillUnits);
  fillUnits();

  const convertBtn = button("Convert", () => {
    const value = Number(amount.value);
    if (amount.value === "" || Number.isNaN(value)) {
      status.err("Enter an amount."); announce("Enter an amount.", true); return;
    }
    let out;
    if (category.value === "temperature") out = convertTemp(value, from.value, to.value);
    else {
      const units = UNITS[category.value].units;
      out = value * units[from.value] / units[to.value];
    }
    const rounded = Math.round(out * 1e8) / 1e8;
    result.textContent = `${value} ${from.value} = ${rounded} ${to.value}`;
    announce(result.textContent);
  }, { primary: true });

  // Currency with a user-entered rate (no pretend live rates).
  const curAmount = textInput({ type: "number", step: "any", inputmode: "decimal" });
  const curFrom = textInput({ autocomplete: "off", placeholder: "USD" });
  const curTo = textInput({ autocomplete: "off", placeholder: "PKR" });
  const curRate = textInput({ type: "number", step: "any", inputmode: "decimal" });
  const curResult = el("p", { class: "detail-field", role: "status", text: "Currency result will appear here." });

  return toolScreen(ctx, "Unit and Currency Converter", [
    el("h3", { text: "Units" }),
    field("Conversion type", category),
    field("Amount", amount),
    field("From unit", from),
    field("To unit", to),
    status.node, convertBtn, result,
    el("h3", { text: "Currency" }),
    el("p", { class: "hint", text: "Enter today's rate yourself; this tool does not fetch live rates." }),
    field("Currency amount", curAmount),
    field("From currency code", curFrom),
    field("To currency code", curTo),
    field("Rate: 1 unit of from-currency equals how many to-currency", curRate),
    button("Convert currency", () => {
      const value = Number(curAmount.value), rate = Number(curRate.value);
      if (!value || !rate) { announce("Enter amount and rate.", true); return; }
      const out = Math.round(value * rate * 100) / 100;
      curResult.textContent = `${value} ${curFrom.value.toUpperCase() || "from"} = `
        + `${out} ${curTo.value.toUpperCase() || "to"} at rate ${rate}`;
      announce(curResult.textContent);
    }, { primary: true }),
    curResult,
  ]);
}
