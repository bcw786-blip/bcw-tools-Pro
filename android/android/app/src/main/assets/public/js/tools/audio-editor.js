// audio-editor.js - separate audio editor. Real in-browser editing with
// WebAudio: load, hear duration, trim by start/end seconds, change volume,
// play the selection, export the trimmed part as a WAV file.
// Honest stub: multi-track mixing and effects chains are NOT in this web
// version; they need the native app / a server renderer.
import { el, button, field, textInput, announce, downloadBlob } from "../ui.js";
import { toolScreen, statusLine } from "./common.js";

// Encode an AudioBuffer slice as 16-bit PCM WAV (interleaved).
export function encodeWav(buffer, startSec, endSec, gainValue) {
  const rate = buffer.sampleRate;
  const start = Math.max(0, Math.floor(startSec * rate));
  const end = Math.min(buffer.length, Math.floor(endSec * rate));
  const frames = Math.max(0, end - start);
  const channels = Math.min(2, buffer.numberOfChannels);
  const bytes = 44 + frames * channels * 2;
  const out = new DataView(new ArrayBuffer(bytes));
  const writeStr = (off, s) => { for (let i = 0; i < s.length; i++) out.setUint8(off + i, s.charCodeAt(i)); };
  writeStr(0, "RIFF"); out.setUint32(4, bytes - 8, true); writeStr(8, "WAVEfmt ");
  out.setUint32(16, 16, true); out.setUint16(20, 1, true);
  out.setUint16(22, channels, true); out.setUint32(24, rate, true);
  out.setUint32(28, rate * channels * 2, true); out.setUint16(32, channels * 2, true);
  out.setUint16(34, 16, true); writeStr(36, "data");
  out.setUint32(40, frames * channels * 2, true);
  const channelData = [];
  for (let c = 0; c < channels; c++) channelData.push(buffer.getChannelData(c));
  let off = 44;
  for (let i = 0; i < frames; i++) {
    for (let c = 0; c < channels; c++) {
      const sample = Math.max(-1, Math.min(1, channelData[c][start + i] * gainValue));
      out.setInt16(off, sample < 0 ? sample * 0x8000 : sample * 0x7fff, true);
      off += 2;
    }
  }
  return new Blob([out.buffer], { type: "audio/wav" });
}

export function audioEditorTool(ctx) {
  const status = statusLine();
  const info = el("p", { class: "detail-field", role: "status", text: "No audio file loaded." });
  const start = textInput({ type: "number", min: 0, step: "0.1", value: "0" });
  const end = textInput({ type: "number", min: 0, step: "0.1", value: "0" });
  const volume = textInput({ type: "number", min: 0, max: 200, step: 5, value: "100" });
  const speed = textInput({ type: "number", min: 50, max: 200, step: 5, value: "100" });
  const canvas = el("canvas", { "aria-hidden": "true", width: 800, height: 160 });
  let audioCtx = null, buffer = null, source = null, fileName = "audio";

  function stopPlayback() { if (source) { try { source.stop(); } catch { /* already stopped */ } source = null; } }
  function drawWaveform() {
    const g = canvas.getContext("2d");
    g.clearRect(0, 0, canvas.width, canvas.height);
    if (!buffer) return;
    const data = buffer.getChannelData(0);
    const step = Math.max(1, Math.floor(data.length / canvas.width));
    g.fillStyle = "#0b3d66";
    for (let x = 0; x < canvas.width; x++) {
      let peak = 0;
      for (let i = 0; i < step; i++) peak = Math.max(peak, Math.abs(data[x * step + i] || 0));
      const h = Math.max(2, peak * canvas.height);
      g.fillRect(x, (canvas.height - h) / 2, 1, h);
    }
  }

  const picker = el("input", { type: "file", accept: "audio/*", "aria-label": "Pick an audio file" });
  picker.addEventListener("change", async () => {
    const file = picker.files[0];
    if (!file) return;
    fileName = file.name.replace(/\.[^.]+$/, "");
    status.info(`Loading ${file.name}`);
    try {
      audioCtx = audioCtx || new (window.AudioContext || window.webkitAudioContext)();
      buffer = await audioCtx.decodeAudioData(await file.arrayBuffer());
      start.value = "0"; end.value = buffer.duration.toFixed(1);
      info.textContent = `${file.name}, duration ${buffer.duration.toFixed(1)} seconds, `
        + `${buffer.numberOfChannels} channels`;
      drawWaveform();
      announce(info.textContent);
      status.ok("Audio loaded. Set trim start and end, then play or export.");
    } catch {
      status.err("This audio file could not be read by the browser. Try MP3, WAV, M4A or OGG.");
      announce(status.node.textContent, true);
    }
  });

  function selection() {
    const s = Math.max(0, Number(start.value) || 0);
    const e = Math.min(buffer ? buffer.duration : 0, Number(end.value) || 0);
    if (!buffer || e <= s) throw new Error("Set a trim end greater than the trim start.");
    return [s, e];
  }
  const playBtn = button("Play selected part", async () => {
    try {
      const [s, e] = selection();
      stopPlayback();
      await audioCtx.resume();
      source = audioCtx.createBufferSource();
      source.buffer = buffer;
      source.playbackRate.value = (Number(speed.value) || 100) / 100;
      const gain = audioCtx.createGain();
      gain.gain.value = (Number(volume.value) || 100) / 100;
      source.connect(gain).connect(audioCtx.destination);
      source.start(0, s, e - s);
      announce(`Playing from ${s} to ${e} seconds.`);
    } catch (err) { status.err(err.message); announce(err.message, true); }
  }, { primary: true });
  const exportBtn = button("Export trimmed audio as WAV", () => {
    try {
      const [s, e] = selection();
      const blob = encodeWav(buffer, s, e, (Number(volume.value) || 100) / 100);
      downloadBlob(blob, `${fileName}-trimmed.wav`);
      status.ok("Trimmed WAV download started.");
      announce(status.node.textContent);
    } catch (err) { status.err(err.message); announce(err.message, true); }
  });

  const node = toolScreen(ctx, "Audio Editor", [
    el("p", { class: "hint", text: "Trim, volume and speed work in this web version and export as WAV. "
      + "Multi-track mixing and effects are not in this version yet." }),
    field("Pick an audio file", picker),
    info, canvas,
    field("Trim start, seconds", start),
    field("Trim end, seconds", end),
    field("Volume, percent", volume),
    field("Playback speed, percent", speed),
    status.node, playBtn,
    button("Stop playback", () => { stopPlayback(); announce("Stopped."); }),
    exportBtn,
  ]);
  node._cleanup = stopPlayback;
  return node;
}
