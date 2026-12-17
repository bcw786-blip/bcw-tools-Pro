// whatsapp-link.js - make a wa.me link from a number + optional message.
import { el, button, field, textInput, announce, copyText } from "../ui.js";
import { toolScreen, statusLine } from "./common.js";

export function whatsappLinkTool(ctx) {
  const status = statusLine();
  const number = textInput({ type: "tel", inputmode: "tel", autocomplete: "tel" });
  const message = el("textarea", { "aria-label": "Message, optional" });
  const result = el("p", { class: "detail-field", role: "status", text: "Your link will appear here." });
  let link = "";

  function make() {
    const digits = number.value.replace(/\D/g, "");
    if (digits.length < 7 || digits.length > 15) {
      status.err("Enter the full number with country code, for example 923001234567.");
      announce(status.node.textContent, true);
      return "";
    }
    link = `https://wa.me/${digits}`
      + (message.value.trim() ? `?text=${encodeURIComponent(message.value.trim())}` : "");
    result.textContent = link;
    status.ok("Link ready.");
    announce("WhatsApp link ready.");
    return link;
  }
  return toolScreen(ctx, "WhatsApp Link Maker", [
    field("WhatsApp number with country code", number, "Digits only work best, for example 923001234567."),
    field("Message, optional", message),
    status.node,
    button("Make WhatsApp link", make, { primary: true }),
    result,
    button("Copy link", async () => { if (make()) await copyText(link, "Link copied."); }),
    button("Open link in WhatsApp", () => { if (make()) window.open(link, "_blank", "noopener"); }),
  ]);
}
