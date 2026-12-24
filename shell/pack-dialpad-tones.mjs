// Pack BCW's final dialpad tones into one encrypted asset.
// Owner approved 2026-12-24, fixed always with no Off setting.
// Plain tones live outside the repo in
// ~/workspace/your_files/BCW-dialpad-tones/ (individual files,
// not the all-tones file) and must not ship plain in the APK.
// Same AES-256-GCM pack format/key as pack-poll-sounds.mjs;
// ProtectedSounds decrypts in memory only and verifies SHA-256.
// Run: node shell/pack-dialpad-tones.mjs
import { createCipheriv, createHash, randomBytes }
  from "node:crypto";
import { readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const MASK = 0x5a;
const PARTS = ["bcw-poll", "-sounds-", "protected", "-pack-v1"]
  .map((s) => Buffer.from([...s].map((c) => c.charCodeAt(0) ^ MASK)));
const KEYS = ["1", "2", "3", "4", "5", "6", "7", "8", "9",
  "star", "0", "hash"];
const key = createHash("sha256")
  .update(Buffer.concat(PARTS.map((p) =>
    Buffer.from([...p].map((b) => b ^ MASK)))))
  .digest();
const here = dirname(fileURLToPath(import.meta.url));
const tonesDir = join(process.env.HOME, "workspace", "your_files",
  "BCW-dialpad-tones");
const chunks = [Buffer.from("BCWP1"), Buffer.from([KEYS.length])];
for (const k of KEYS) {
  const name = "bcw_dialpad_" + k;
  const plain = readFileSync(join(tonesDir,
    "BCW-dialpad-" + k + ".wav"));
  if (plain.subarray(0, 4).toString() !== "RIFF") {
    throw new Error(name + ": not a WAV file");
  }
  const iv = randomBytes(12);
  const cipher = createCipheriv("aes-256-gcm", key, iv);
  cipher.setAAD(Buffer.from(name));
  const sealed = Buffer.concat([
    cipher.update(plain), cipher.final(), cipher.getAuthTag()]);
  const encoded = Buffer.from(name);
  const len = Buffer.alloc(4);
  len.writeUInt32BE(sealed.length);
  chunks.push(Buffer.from([encoded.length]), encoded, iv, len,
    sealed);
  console.log(name, plain.length, "bytes sha256",
    createHash("sha256").update(plain).digest("hex"));
}
const out = join(here, "sounds", "bcw_dialpad_pack.bin");
const blob = Buffer.concat(chunks);
writeFileSync(out, blob);
writeFileSync(out + ".b64", blob.toString("base64"));
console.log("wrote", out, blob.length, "bytes");
