// Pack BCW's final poll sounds into one encrypted asset.
//
// Owner security order 2026-12-21: the three final poll sounds
// (create door+bell, vote, end shutter) must not ship as plain
// audio files in the APK. This writes
// shell/sounds/bcw_poll_pack.bin: AES-256-GCM per sound, the
// sound name as AAD, random IV per entry. ProtectedSounds.java
// decrypts in memory only, verifies the SHA-256 of the
// plaintext, and never writes a plain file. Honest limit: the
// app must be able to play the sounds, so a determined expert
// with the APK can still recover them; this stops casual
// extraction and makes tampering detectable.
//
// Run after generate-poll-sounds.py:
//   node shell/pack-poll-sounds.mjs
// The plain .ogg files in res/raw are build-time input only
// and must not ship (build-apk.py refuses them).
import { createCipheriv, createHash, randomBytes }
  from "node:crypto";
import { readFileSync, writeFileSync, mkdirSync }
  from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

// Key material split + XOR-masked; ProtectedSounds.java holds
// the same parts. SHA-256 of the joined parts is the AES key.
const MASK = 0x5a;
const PARTS = ["bcw-poll", "-sounds-", "protected", "-pack-v1"]
  .map((s) => Buffer.from([...s].map((c) => c.charCodeAt(0) ^ MASK)));
const NAMES = ["bcw_poll_create", "bcw_poll_vote", "bcw_poll_end"];

const key = createHash("sha256")
  .update(Buffer.concat(PARTS.map((p) =>
    Buffer.from([...p].map((b) => b ^ MASK)))))
  .digest();

const here = dirname(fileURLToPath(import.meta.url));
const chunks = [Buffer.from("BCWP1"), Buffer.from([NAMES.length])];
for (const name of NAMES) {
  const plain = readFileSync(join(here, "res", "raw", name + ".ogg"));
  if (plain.subarray(0, 4).toString() !== "OggS") {
    throw new Error(name + ": not an Ogg file");
  }
  const iv = randomBytes(12);
  const cipher = createCipheriv("aes-256-gcm", key, iv);
  cipher.setAAD(Buffer.from(name));
  const sealed = Buffer.concat([
    cipher.update(plain), cipher.final(), cipher.getAuthTag()]);
  const encoded = Buffer.from(name);
  const len = Buffer.alloc(4);
  len.writeUInt32BE(sealed.length);
  chunks.push(Buffer.from([encoded.length]), encoded, iv, len, sealed);
  console.log(name, plain.length, "bytes sha256",
    createHash("sha256").update(plain).digest("hex"));
}
const out = join(here, "sounds", "bcw_poll_pack.bin");
mkdirSync(dirname(out), { recursive: true });
const blob = Buffer.concat(chunks);
writeFileSync(out, blob);
console.log("wrote", out, blob.length, "bytes");
