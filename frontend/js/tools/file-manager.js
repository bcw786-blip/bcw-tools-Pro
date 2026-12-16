// file-manager.js - pick files from this device, list them with size/type,
// and manage files saved in the account (/api/files).
// Browser limit, stated honestly: a web page cannot browse the whole phone;
// the user picks files through the system picker. In the Play Store app the
// same screen can be backed by real phone storage permissions.
import { el, button, field, announce, formatBytes, formatDate } from "../ui.js";
import { api, apiBase } from "../api.js";
import { store } from "../store.js";
import { toolScreen, statusLine } from "./common.js";

export function fileManagerTool(ctx) {
  const status = statusLine();
  const pickedBox = el("div", {}, el("p", { text: "No files picked yet." }));
  const accountBox = el("div", {}, el("p", { text: "Loading account files" }));
  let picked = [];

  const picker = el("input", { type: "file", multiple: true, "aria-label": "Pick files from this device" });
  picker.addEventListener("change", () => {
    picked = [...picker.files];
    if (!picked.length) { pickedBox.replaceChildren(el("p", { text: "No files picked yet." })); return; }
    const children = [el("p", { class: "hint", text: `Picked files, ${picked.length}` })];
    for (const f of picked) {
      const url = URL.createObjectURL(f);
      children.push(el("a", {
        class: "btn", href: url, download: f.name,
        "aria-label": `${f.name}, ${formatBytes(f.size)}, ${f.type || "unknown type"}. Download`,
        text: `${f.name} — ${formatBytes(f.size)}`,
      }));
    }
    pickedBox.replaceChildren(...children);
    announce(`Picked ${picked.length} files.`);
  });

  async function refreshAccount() {
    try {
      const data = await api.listFiles();
      const files = (data && (data.files || data.items)) || [];
      if (!files.length) { accountBox.replaceChildren(el("p", { text: "No files in your account yet." })); return; }
      const children = [el("p", { class: "hint", text: `Files in your account, ${files.length}` })];
      for (const f of files) {
        children.push(el("p", {
          class: "detail-field",
          text: `${f.name || "File"}, ${formatBytes(f.size)}, ${formatDate(f.createdAt)}`,
        }));
        children.push(el("a", {
          class: "btn", href: api.fileDownloadUrl(f.id),
          "aria-label": `Download ${f.name || "file"}`,
          text: `Download ${f.name || "file"}`,
        }));
        children.push(button(`Delete ${f.name || "file"} from my account`, async () => {
          try { await api.deleteFile(f.id); announce("File deleted."); refreshAccount(); }
          catch (e) { status.err(e.message); announce(e.message, true); }
        }, { danger: true }));
      }
      accountBox.replaceChildren(...children);
    } catch (e) {
      accountBox.replaceChildren(el("p", { class: "error", text: e.message }));
    }
  }

  const uploadBtn = button("Upload picked files to my account", async () => {
    if (!picked.length) { status.err("Pick files first."); announce("Pick files first.", true); return; }
    uploadBtn.disabled = true;
    let done = 0;
    try {
      for (const f of picked) { await api.uploadFile(f); done += 1; announce(`Uploaded ${done} of ${picked.length}`); }
      status.ok(`Uploaded ${done} files.`); refreshAccount();
    } catch (e) { status.err(e.message); announce(e.message, true); }
    finally { uploadBtn.disabled = false; }
  }, { primary: true });

  const node = toolScreen(ctx, "File Manager", [
    el("p", { class: "hint", text: "Pick files from this device, or open files saved in your account. "
      + "This web version uses the system file picker; it cannot browse the whole phone by itself." }),
    field("Pick files from this device", picker),
    pickedBox, status.node, uploadBtn,
    el("h3", { text: "Files in my account" }),
    accountBox,
  ]);
  // Keep references so linters/bundlers do not tree-shake the auth note away.
  void apiBase; void store;
  refreshAccount();
  return node;
}
