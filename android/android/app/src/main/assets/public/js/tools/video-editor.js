// video-editor.js - separate video editor. Real in-browser parts: load and
// preview, trim start/end, play the selected part on loop, keep a clip list,
// capture a frame as a picture, and (where the browser supports it) record
// the trimmed part to a WebM file via canvas.captureStream + MediaRecorder.
// Honest stub: where MediaRecorder/captureStream is unavailable, trimmed
// video export says so plainly instead of pretending; full rendering
// (joining clips, effects, captions) needs the native app / server.
import { el, button, field, textInput, announce, downloadBlob } from "../ui.js";
import { toolScreen, statusLine } from "./common.js";

export function videoEditorTool(ctx) {
  const status = statusLine();
  const info = el("p", { class: "detail-field", role: "status", text: "No video file loaded." });
  const video = el("video", { controls: true, playsinline: true, "aria-label": "Video preview" });
  const canvas = el("canvas", { "aria-hidden": "true" });
  const start = textInput({ type: "number", min: 0, step: "0.1", value: "0" });
  const end = textInput({ type: "number", min: 0, step: "0.1", value: "0" });
  const clipsBox = el("div", {}, el("p", { text: "No clips yet." }));
  const clips = [];
  let objectUrl = "", fileName = "video", loopHandler = null;

  const picker = el("input", { type: "file", accept: "video/*", "aria-label": "Pick a video file" });
  picker.addEventListener("change", () => {
    const file = picker.files[0];
    if (!file) return;
    fileName = file.name.replace(/\.[^.]+$/, "");
    if (objectUrl) URL.revokeObjectURL(objectUrl);
    objectUrl = URL.createObjectURL(file);
    video.src = objectUrl;
    video.addEventListener("loadedmetadata", () => {
      start.value = "0"; end.value = video.duration.toFixed(1);
      info.textContent = `${file.name}, duration ${video.duration.toFixed(1)} seconds, `
        + `${video.videoWidth} by ${video.videoHeight}`;
      announce(info.textContent);
    }, { once: true });
  });

  function selection() {
    const s = Math.max(0, Number(start.value) || 0);
    const e = Math.min(video.duration || 0, Number(end.value) || 0);
    if (!video.src || e <= s) throw new Error("Load a video and set a trim end greater than the trim start.");
    return [s, e];
  }
  function renderClips() {
    if (!clips.length) { clipsBox.replaceChildren(el("p", { text: "No clips yet." })); return; }
    const children = [el("p", { class: "hint", text: `Clips, ${clips.length}` })];
    clips.forEach((clip, i) => {
      children.push(button(
        `Clip ${i + 1}, from ${clip.start} to ${clip.end} seconds. Play`,
        () => { video.currentTime = clip.start; video.play(); }));
      children.push(button(`Delete clip ${i + 1}`, () => {
        clips.splice(i, 1); renderClips(); announce(`Clip ${i + 1} deleted.`);
      }, { danger: true }));
    });
    clipsBox.replaceChildren(...children);
  }

  const playPartBtn = button("Play selected part on loop", () => {
    try {
      const [s, e] = selection();
      if (loopHandler) video.removeEventListener("timeupdate", loopHandler);
      loopHandler = () => { if (video.currentTime >= e) video.currentTime = s; };
      video.addEventListener("timeupdate", loopHandler);
      video.currentTime = s; video.play();
      announce(`Playing from ${s} to ${e} seconds on loop.`);
    } catch (err) { status.err(err.message); announce(err.message, true); }
  }, { primary: true });

  const exportBtn = button("Export trimmed video", async () => {
    let s, e;
    try { [s, e] = selection(); } catch (err) { status.err(err.message); announce(err.message, true); return; }
    if (!canvas.captureStream || typeof MediaRecorder === "undefined") {
      status.err("This browser cannot export trimmed video. Trim, clips and frame capture still work; "
        + "full export needs Chrome or the native app.");
      announce(status.node.textContent, true);
      return;
    }
    exportBtn.disabled = true;
    status.info(`Recording trimmed part, ${e - s} seconds. Please wait.`);
    announce(status.node.textContent);
    try {
      canvas.width = video.videoWidth || 640;
      canvas.height = video.videoHeight || 360;
      const g = canvas.getContext("2d");
      const stream = canvas.captureStream(30);
      // Include the video's own audio when the browser exposes it.
      if (video.captureStream) {
        for (const track of video.captureStream().getAudioTracks()) stream.addTrack(track);
      }
      const recorder = new MediaRecorder(stream, { mimeType: "video/webm" });
      const chunks = [];
      recorder.ondataavailable = (ev) => { if (ev.data.size) chunks.push(ev.data); };
      const done = new Promise((resolve) => { recorder.onstop = resolve; });
      video.currentTime = s;
      await video.play();
      recorder.start();
      const draw = () => {
        if (video.currentTime >= e || video.paused) { recorder.stop(); video.pause(); return; }
        g.drawImage(video, 0, 0, canvas.width, canvas.height);
        requestAnimationFrame(draw);
      };
      draw();
      await done;
      downloadBlob(new Blob(chunks, { type: "video/webm" }), `${fileName}-trimmed.webm`);
      status.ok("Trimmed video download started.");
      announce(status.node.textContent);
    } catch (err) {
      status.err(`Export failed: ${err.message}`);
      announce(status.node.textContent, true);
    } finally { exportBtn.disabled = false; }
  });

  const node = toolScreen(ctx, "Video Editor", [
    el("p", { class: "hint", text: "Preview, trim, clip list and frame capture work here. "
      + "Trimmed export works where the browser supports recording; joining clips and effects are not in this version yet." }),
    field("Pick a video file", picker),
    info, video,
    field("Trim start, seconds", start),
    field("Trim end, seconds", end),
    status.node, playPartBtn,
    button("Stop loop and pause", () => {
      if (loopHandler) video.removeEventListener("timeupdate", loopHandler);
      video.pause(); announce("Paused.");
    }),
    button("Add selected part as a clip", () => {
      try {
        const [s, e] = selection();
        clips.push({ start: s, end: e }); renderClips();
        announce(`Clip ${clips.length} added, ${s} to ${e} seconds.`);
      } catch (err) { status.err(err.message); announce(err.message, true); }
    }),
    el("h3", { text: "Clips" }), clipsBox,
    button("Capture current frame as picture", () => {
      if (!video.src) { status.err("Load a video first."); announce("Load a video first.", true); return; }
      canvas.width = video.videoWidth || 640;
      canvas.height = video.videoHeight || 360;
      canvas.getContext("2d").drawImage(video, 0, 0, canvas.width, canvas.height);
      canvas.toBlob((blob) => {
        if (blob) { downloadBlob(blob, `${fileName}-frame.png`); announce("Frame picture download started."); }
      }, "image/png");
    }),
    exportBtn,
  ]);
  node._cleanup = () => { video.pause(); if (objectUrl) URL.revokeObjectURL(objectUrl); };
  return node;
}
