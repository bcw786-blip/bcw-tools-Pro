// notepad.js - very large text. Saves on this device (localStorage) and,
// when signed in, to the account via /api/notes. Either copy can be reopened.
import { el, button, field, textInput, announce, downloadBlob, formatDate } from "../ui.js";
import { api } from "../api.js";
import { toolScreen, statusLine } from "./common.js";

const LOCAL_KEY = "bcw_notes_local";
const loadLocal = () => { try { return JSON.parse(localStorage.getItem(LOCAL_KEY)) || []; } catch { return []; } };
const saveLocal = (notes) => localStorage.setItem(LOCAL_KEY, JSON.stringify(notes));

export function notepadTool(ctx) {
  const status = statusLine();
  const title = textInput({ autocomplete: "off" });
  const body = el("textarea", { class: "large", "aria-label": "Note text" });
  const counts = el("p", { class: "detail-field", role: "status", text: "0 characters, 0 words" });
  let currentId = null;      // backend note id, when editing an account note
  let currentLocalId = null; // local note id, when editing a device note
  const listBox = el("div");

  function updateCounts() {
    const text = body.value;
    const words = text.trim() ? text.trim().split(/\s+/).length : 0;
    counts.textContent = `${text.length} characters, ${words} words`;
  }
  body.addEventListener("input", updateCounts);

  function openNote(note, source) {
    title.value = note.title || "";
    body.value = note.body || note.text || "";
    currentId = source === "account" ? note.id : null;
    currentLocalId = source === "device" ? note.id : null;
    updateCounts();
    announce(`Opened note, ${title.value || "Untitled"}`);
    body.focus();
  }

  async function refreshList() {
    const children = [el("h3", { text: "Saved notes" })];
    const local = loadLocal();
    if (local.length) {
      children.push(el("p", { class: "hint", text: `On this device, ${local.length}` }));
      for (const n of local) {
        children.push(button(
          `${n.title || "Untitled"}, on this device, ${formatDate(n.updatedAt)}`,
          () => openNote(n, "device")));
      }
    }
    try {
      const data = await api.listNotes();
      const notes = (data && (data.notes || data.items)) || [];
      if (notes.length) {
        children.push(el("p", { class: "hint", text: `In your account, ${notes.length}` }));
        for (const n of notes) {
          children.push(button(
            `${n.title || "Untitled"}, in your account, ${formatDate(n.updatedAt || n.createdAt)}`,
            () => openNote(n, "account")));
        }
      }
    } catch { /* offline / backend down: device notes above still work */ }
    if (children.length === 1) children.push(el("p", { text: "No saved notes yet." }));
    listBox.replaceChildren(...children);
  }

  const saveDeviceBtn = button("Save on this device", () => {
    const notes = loadLocal();
    const now = new Date().toISOString();
    if (currentLocalId) {
      const n = notes.find((x) => x.id === currentLocalId);
      if (n) { n.title = title.value; n.body = body.value; n.updatedAt = now; }
    } else {
      currentLocalId = `local-${Date.now()}`;
      notes.unshift({ id: currentLocalId, title: title.value, body: body.value, updatedAt: now });
    }
    try { saveLocal(notes); status.ok("Saved on this device."); announce("Saved on this device."); }
    catch { status.err("Device storage is full. Save to your account or download the note."); }
    refreshList();
  });
  const saveAccountBtn = button("Save to my account", async () => {
    saveAccountBtn.disabled = true;
    try {
      const payload = { title: title.value || "Untitled", body: body.value };
      const data = currentId ? await api.updateNote(currentId, payload)
        : await api.createNote(payload);
      const note = (data && (data.note || data)) || {};
      if (note.id) currentId = note.id;
      status.ok("Saved to your account."); announce("Saved to your account.");
      refreshList();
    } catch (e) { status.err(e.message); announce(e.message, true); }
    finally { saveAccountBtn.disabled = false; }
  }, { primary: true });

  const fileInput = el("input", { type: "file", accept: ".txt,text/plain", "aria-label": "Open a text file" });
  fileInput.addEventListener("change", async () => {
    const file = fileInput.files[0];
    if (!file) return;
    body.value = await file.text();
    title.value = file.name.replace(/\.txt$/i, "");
    currentId = null; currentLocalId = null;
    updateCounts(); announce(`Opened file, ${file.name}`);
  });

  const node = toolScreen(ctx, "Notepad", [
    field("Note title", title),
    field("Note text", body, "Large text area. Write or paste as much as you need."),
    counts, status.node,
    saveAccountBtn, saveDeviceBtn,
    button("New note", () => {
      title.value = ""; body.value = ""; currentId = null; currentLocalId = null;
      updateCounts(); announce("New note."); title.focus();
    }),
    button("Download note as text file", () => {
      downloadBlob(new Blob([body.value], { type: "text/plain;charset=utf-8" }),
        `${(title.value || "note").replace(/[^\w\- ]/g, "") || "note"}.txt`);
      announce("Download started.");
    }),
    button("Delete this note", async () => {
      try {
        if (currentId) await api.deleteNote(currentId);
        if (currentLocalId) saveLocal(loadLocal().filter((n) => n.id !== currentLocalId));
        title.value = ""; body.value = ""; currentId = null; currentLocalId = null;
        updateCounts(); status.ok("Note deleted."); announce("Note deleted.");
        refreshList();
      } catch (e) { status.err(e.message); announce(e.message, true); }
    }, { danger: true }),
    field("Open a text file from this device", fileInput),
    listBox,
  ]);
  refreshList();
  return node;
}
