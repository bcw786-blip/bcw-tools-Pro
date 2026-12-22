// Document-any-file (owner order 2026-12-22): any type sent as
// document is accepted and presented as a document; without
// the document choice the old whitelist still applies.
import { validateAttachment } from "./attachments.js";
const bytes = new Uint8Array([1, 2, 3, 4]);
for (const name of ["clip.mp4", "song.mp3", "app.apk",
    "archive.rar", "data.xyz", "noext"]) {
  const v = validateAttachment(name, bytes, true);
  if (v.kind !== "document") throw new Error(name + " kind");
}
if (validateAttachment("data.xyz", bytes, true).mime
    !== "application/octet-stream") throw new Error("mime");
let refused = false;
try { validateAttachment("data.xyz", bytes, false); }
catch { refused = true; }
if (!refused) throw new Error("whitelist must still refuse");
refused = false;
try { validateAttachment("a.mp4", new Uint8Array(0), true); }
catch { refused = true; }
if (!refused) throw new Error("empty must refuse");
console.log("attachments.test.mjs: all checks passed");
