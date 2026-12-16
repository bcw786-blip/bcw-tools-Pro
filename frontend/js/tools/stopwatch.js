// stopwatch.js - start/pause/lap/reset. Time is announced on lap, pause
// and reset only - never every tick, so TalkBack is not flooded.
import { el, button, announce } from "../ui.js";
import { toolScreen } from "./common.js";

export function stopwatchTool(ctx) {
  const display = el("p", { class: "big-display", role: "status", text: "0:00.0" });
  const lapsBox = el("div", {}, el("p", { text: "No laps yet." }));
  let startedAt = 0, elapsedBefore = 0, timer = null, laps = [];

  const elapsed = () => elapsedBefore + (timer ? Date.now() - startedAt : 0);
  function format(ms) {
    const totalSec = ms / 1000;
    const m = Math.floor(totalSec / 60);
    const s = totalSec - m * 60;
    return `${m}:${s.toFixed(1).padStart(4, "0")}`;
  }
  function spoken(ms) {
    const sec = Math.round(ms / 1000);
    return `${Math.floor(sec / 60)} minutes ${sec % 60} seconds`;
  }
  function show() {
    display.textContent = format(elapsed());
    display.setAttribute("aria-label", `Stopwatch, ${spoken(elapsed())}`);
  }
  const startBtn = button("Start stopwatch", () => {
    if (timer) { announce("Stopwatch already running."); return; }
    startedAt = Date.now();
    timer = setInterval(show, 100);
    startBtn.textContent = "Stopwatch running";
    announce("Stopwatch started.");
  }, { primary: true });

  const node = toolScreen(ctx, "Stopwatch", [
    display, startBtn,
    button("Pause stopwatch", () => {
      if (!timer) { announce("Stopwatch is not running."); return; }
      elapsedBefore = elapsed();
      clearInterval(timer); timer = null;
      startBtn.textContent = "Resume stopwatch";
      show(); announce(`Paused at ${spoken(elapsedBefore)}.`);
    }),
    button("Lap", () => {
      const lapMs = elapsed();
      laps.push(lapMs);
      lapsBox.replaceChildren(
        el("p", { class: "hint", text: `Laps, ${laps.length}` }),
        ...laps.map((ms, i) => el("p", {
          class: "detail-field", text: `Lap ${i + 1}: ${format(ms)}`,
        })),
      );
      announce(`Lap ${laps.length}, ${spoken(lapMs)}.`);
    }),
    button("Reset stopwatch", () => {
      clearInterval(timer); timer = null;
      elapsedBefore = 0; laps = [];
      lapsBox.replaceChildren(el("p", { text: "No laps yet." }));
      startBtn.textContent = "Start stopwatch";
      show(); announce("Stopwatch reset to zero.");
    }, { danger: true }),
    el("h3", { text: "Laps" }), lapsBox,
  ]);
  show();
  node._cleanup = () => clearInterval(timer);
  return node;
}
