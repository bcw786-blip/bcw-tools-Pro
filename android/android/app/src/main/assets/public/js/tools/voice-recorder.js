// voice-recorder.js - record with the microphone (MediaRecorder), play back,
// download. Asks for microphone permission only when Record is tapped.
import { el, button, announce, downloadBlob } from "../ui.js";
import { toolScreen, statusLine } from "./common.js";

export function voiceRecorderTool(ctx) {
  const status = statusLine();
  const timer = el("p", { class: "big-display", role: "status", "aria-label": "Recording time, 0 seconds", text: "0:00" });
  const player = el("audio", { controls: true, "aria-label": "Recorded audio player" });
  let recorder = null, chunks = [], stream = null, startedAt = 0, tick = null, blob = null, url = "";

  function showTime() {
    const secs = Math.floor((Date.now() - startedAt) / 1000);
    timer.textContent = `${Math.floor(secs / 60)}:${String(secs % 60).padStart(2, "0")}`;
    timer.setAttribute("aria-label", `Recording time, ${secs} seconds`);
  }
  function stopStream() {
    if (stream) stream.getTracks().forEach((tr) => tr.stop());
    stream = null; clearInterval(tick);
  }
  const recordBtn = button("Start recording", async () => {
    if (typeof MediaRecorder === "undefined") {
      status.err("Recording is not supported in this browser.");
      announce(status.node.textContent, true); return;
    }
    try {
      stream = await navigator.mediaDevices.getUserMedia({ audio: true });
    } catch {
      status.err("Microphone permission was not allowed.");
      announce(status.node.textContent, true); return;
    }
    chunks = []; blob = null;
    recorder = new MediaRecorder(stream);
    recorder.ondataavailable = (e) => { if (e.data.size) chunks.push(e.data); };
    recorder.onstop = () => {
      blob = new Blob(chunks, { type: recorder.mimeType || "audio/webm" });
      if (url) URL.revokeObjectURL(url);
      url = URL.createObjectURL(blob);
      player.src = url;
      status.ok("Recording ready. Play it, or download it.");
      announce(status.node.textContent);
      stopStream();
    };
    recorder.start();
    startedAt = Date.now(); showTime();
    tick = setInterval(showTime, 500);
    status.info("Recording. Tap Stop recording when finished.");
    announce("Recording started.");
  }, { primary: true });

  const node = toolScreen(ctx, "Voice Recorder", [
    timer, status.node, recordBtn,
    button("Stop recording", () => {
      if (recorder && recorder.state === "recording") recorder.stop();
      else announce("Not recording.");
    }),
    el("h3", { text: "Your recording" }), player,
    button("Download recording", () => {
      if (!blob) { status.err("Record something first."); announce("Record something first.", true); return; }
      const ext = blob.type.includes("mp4") ? "m4a" : blob.type.includes("ogg") ? "ogg" : "webm";
      downloadBlob(blob, `bcw-recording.${ext}`);
      announce("Download started.");
    }),
  ]);
  node._cleanup = () => {
    if (recorder && recorder.state === "recording") recorder.stop();
    stopStream();
    if (url) URL.revokeObjectURL(url);
  };
  return node;
}
