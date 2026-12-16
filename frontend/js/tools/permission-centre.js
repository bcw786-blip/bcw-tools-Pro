// permission-centre.js - see and request the permissions this web app can
// use. Each permission is one stop: "Microphone, not asked yet" etc.
// Honest limit: a web page cannot grant itself phone storage/contacts;
// those need the Play Store app. This screen says so instead of faking it.
import { el, button, announce } from "../ui.js";
import { toolScreen, statusLine } from "./common.js";

const PERMISSIONS = [
  { key: "microphone", name: "Microphone", why: "Voice recorder and audio tools",
    request: async () => { const s = await navigator.mediaDevices.getUserMedia({ audio: true }); s.getTracks().forEach((tr) => tr.stop()); } },
  { key: "camera", name: "Camera", why: "Video recording and frame capture",
    request: async () => { const s = await navigator.mediaDevices.getUserMedia({ video: true }); s.getTracks().forEach((tr) => tr.stop()); } },
  { key: "geolocation", name: "Location", why: "Location-aware tools",
    request: () => new Promise((resolve, reject) =>
      navigator.geolocation.getCurrentPosition(() => resolve(), reject)) },
  { key: "notifications", name: "Notifications", why: "Approval and announcement alerts",
    request: async () => {
      if (!("Notification" in window)) throw new Error("Notifications are not supported in this browser.");
      const r = await Notification.requestPermission();
      if (r !== "granted") throw new Error("Notification permission was not granted.");
    } },
  { key: "clipboard-write", name: "Clipboard", why: "Copy buttons in admin and tools",
    request: async () => { await navigator.clipboard.writeText("BCW Tools Pro"); } },
];

function stateWord(state) {
  return { granted: "allowed", denied: "blocked", prompt: "not asked yet" }[state] || state;
}

export function permissionCentreTool(ctx) {
  const status = statusLine();
  const listBox = el("div", {}, el("p", { text: "Checking permissions" }));

  async function refresh() {
    const children = [];
    for (const perm of PERMISSIONS) {
      let state = "prompt";
      try {
        if (navigator.permissions && navigator.permissions.query) {
          state = (await navigator.permissions.query({ name: perm.key })).state;
        }
      } catch { state = "prompt"; }
      children.push(el("p", {
        class: "detail-field",
        text: `${perm.name}, ${stateWord(state)}. ${perm.why}.`,
      }));
      if (state !== "granted") {
        children.push(button(`Allow ${perm.name}`, async () => {
          try {
            await perm.request();
            status.ok(`${perm.name} allowed.`);
            announce(`${perm.name} allowed.`);
          } catch (e) {
            status.err(`${perm.name} was not allowed. ${e.message || ""}`.trim());
            announce(status.node.textContent, true);
          }
          refresh();
        }));
      }
    }
    listBox.replaceChildren(...children);
  }

  const node = toolScreen(ctx, "Permission Centre", [
    el("p", { class: "hint", text: "Allow only what you need. "
      + "Phone storage and contacts cannot be granted to a web page; "
      + "files are picked through the system picker, and full phone access comes with the Play Store app." }),
    status.node, listBox,
    button("Check permissions again", () => { refresh(); announce("Checking permissions."); }),
  ]);
  refresh();
  return node;
}
