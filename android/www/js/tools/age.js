// age.js - age from date of birth: years/months/days, total days,
// next birthday and days until it.
import { el, button, field, textInput, announce } from "../ui.js";
import { toolScreen, statusLine } from "./common.js";

export function ageTool(ctx) {
  const status = statusLine();
  const dob = textInput({ type: "date", autocomplete: "bday" });
  const result = el("div");
  return toolScreen(ctx, "Age Calculator", [
    field("Date of birth", dob),
    status.node,
    button("Calculate age", () => {
      if (!dob.value) { status.err("Choose a date of birth."); announce("Choose a date of birth.", true); return; }
      const birth = new Date(`${dob.value}T00:00:00`);
      const now = new Date();
      if (birth > now) { status.err("Date of birth is in the future."); announce(status.node.textContent, true); return; }
      let years = now.getFullYear() - birth.getFullYear();
      let months = now.getMonth() - birth.getMonth();
      let days = now.getDate() - birth.getDate();
      if (days < 0) {
        months -= 1;
        days += new Date(now.getFullYear(), now.getMonth(), 0).getDate();
      }
      if (months < 0) { years -= 1; months += 12; }
      const totalDays = Math.floor((now - birth) / 86400000);
      let next = new Date(now.getFullYear(), birth.getMonth(), birth.getDate());
      if (next <= now) next = new Date(now.getFullYear() + 1, birth.getMonth(), birth.getDate());
      const untilNext = Math.ceil((next - now) / 86400000);
      const lines = [
        `Age: ${years} years, ${months} months, ${days} days`,
        `Total days lived: ${totalDays}`,
        `Next birthday: ${next.toLocaleDateString()}, in ${untilNext} days, turning ${next.getFullYear() - birth.getFullYear()}`,
      ];
      result.replaceChildren(...lines.map((line) =>
        el("p", { class: "detail-field", text: line })));
      announce(lines.join(". "));
    }, { primary: true }),
    result,
  ]);
}
