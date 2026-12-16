// copy-web.mjs - assemble the BCW Admin web bundle into www/ for Capacitor.
// Copies ../admin (the private app) plus only the shared, non-private
// assets it imports from ../frontend (styles, config, ui/i18n/http/device
// helpers), then rewrites "../frontend/" references to match the www/
// layout. The public app's screens and tools are NOT copied in.
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const adminSrc = path.join(here, "..", "admin");
const frontendSrc = path.join(here, "..", "frontend");
const www = path.join(here, "www");

fs.rmSync(www, { recursive: true, force: true });
fs.cpSync(adminSrc, www, {
  recursive: true,
  filter: (src) => path.basename(src) !== "README.md",
});
const sharedAssets = [
  "styles.css", "config.js",
  "js/ui.js", "js/i18n.js", "js/http.js", "js/device.js",
];
for (const rel of sharedAssets) {
  const dest = path.join(www, "frontend", rel);
  fs.mkdirSync(path.dirname(dest), { recursive: true });
  fs.copyFileSync(path.join(frontendSrc, rel), dest);
}
// Rewrite "(../)+frontend/" references so they resolve inside www/.
function walk(dir) {
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) walk(full);
    else if (/\.(html|js|css)$/.test(entry.name)) {
      const rel = path.relative(path.dirname(full), path.join(www, "frontend"))
        .split(path.sep).join("/");
      const before = fs.readFileSync(full, "utf8");
      const after = before.replace(/(\.\.\/)+frontend\//g, rel + "/");
      if (after !== before) fs.writeFileSync(full, after);
    }
  }
}
walk(www);
console.log("Assembled BCW Admin bundle in www/ (admin app + shared assets only).");
