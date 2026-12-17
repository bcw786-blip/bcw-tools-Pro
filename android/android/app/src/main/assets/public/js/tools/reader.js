// reader.js - text-to-speech reader. Paste or open text, choose voice,
// speed and pitch, listen with pause/resume/stop. Long text is spoken in
// sentence chunks so pause/stop stay responsive.
import { el, button, field, textInput, announce } from "../ui.js";
import { toolScreen, statusLine } from "./common.js";

export function readerTool(ctx) {
  const status = statusLine();
  const text = el("textarea", { class: "large", "aria-label": "Text to read aloud" });
  const voiceSelect = el("select", { "aria-label": "Voice" });
  const rate = textInput({ type: "number", min: 50, max: 200, step: 5, value: "100" });
  const pitch = textInput({ type: "number", min: 50, max: 150, step: 5, value: "100" });
  let voices = [];

  function loadVoices() {
    voices = window.speechSynthesis ? speechSynthesis.getVoices() : [];
    voiceSelect.replaceChildren(
      el("option", { value: "", text: "Default voice" }),
      ...voices.map((v, i) => el("option", { value: String(i), text: `${v.name}, ${v.lang}` })),
    );
  }
  if ("speechSynthesis" in window) {
    loadVoices();
    speechSynthesis.onvoiceschanged = loadVoices;
  } else {
    status.err("Text to speech is not supported in this browser.");
  }

  const fileInput = el("input", { type: "file", accept: ".txt,text/plain", "aria-label": "Open a text file to read" });
  fileInput.addEventListener("change", async () => {
    const file = fileInput.files[0];
    if (!file) return;
    text.value = await file.text();
    announce(`Opened ${file.name}, ${text.value.length} characters.`);
  });

  const speakBtn = button("Read aloud", () => {
    if (!("speechSynthesis" in window)) { status.err("Text to speech is not supported in this browser."); return; }
    const value = text.value.trim();
    if (!value) { status.err("Write or open some text first."); announce("Write or open some text first.", true); return; }
    speechSynthesis.cancel();
    const chunks = value.match(/[^.!?۔\n]+[.!?۔]*/g) || [value];
    chunks.forEach((chunk, i) => {
      const utter = new SpeechSynthesisUtterance(chunk.trim());
      const chosen = voices[Number(voiceSelect.value)];
      if (chosen) { utter.voice = chosen; utter.lang = chosen.lang; }
      utter.rate = (Number(rate.value) || 100) / 100;
      utter.pitch = (Number(pitch.value) || 100) / 100;
      if (i === chunks.length - 1) utter.onend = () => announce("Finished reading.");
      speechSynthesis.speak(utter);
    });
    status.ok(`Reading aloud, ${chunks.length} parts.`);
    announce("Reading aloud.");
  }, { primary: true });

  const node = toolScreen(ctx, "Reader", [
    field("Text to read aloud", text),
    field("Open a text file", fileInput),
    field("Voice", voiceSelect),
    field("Speed, percent", rate),
    field("Pitch, percent", pitch),
    status.node, speakBtn,
    button("Pause reading", () => { speechSynthesis.pause(); announce("Paused."); }),
    button("Resume reading", () => { speechSynthesis.resume(); announce("Resumed."); }),
    button("Stop reading", () => { speechSynthesis.cancel(); announce("Stopped."); }),
  ]);
  node._cleanup = () => { if ("speechSynthesis" in window) speechSynthesis.cancel(); };
  return node;
}
