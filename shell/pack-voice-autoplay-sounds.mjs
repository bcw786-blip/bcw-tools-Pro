// Pack BCW's final voice autoplay sounds into one encrypted asset.
//
// Owner approved this exact pair on 2026-12-26:
//   BCW-voice-next-sound-final-candidate.wav  -> bcw_voice_next
//   BCW-voice-autoplay-end-final.wav -> bcw_voice_autoplay_end
// They are permanent BCW sounds and must never change in any
// later update. Same protected-pack format and encryption as
// pack-poll-sounds.mjs / pack-dialpad-tones.mjs: AES-256-GCM
// per sound, the sound name as AAD, random IV per entry.
// ProtectedSounds.java decrypts in memory only, verifies the
// SHA-256 of the plaintext, and never writes a plain file.
// The existing poll/dialpad packs are not touched, so their
// 15 entries stay byte-identical.
//
// Run with the folder holding the two approved WAV files:
//   node shell/pack-voice-autoplay-sounds.mjs <folder>
// Plain WAV files must never ship in the APK or the repo;
// only shell/sounds/bcw_voice_autoplay_pack.bin (+ .b64 for Git) ships.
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
const FILES = [
  ["bcw_voice_next", "BCW-voice-next-sound-final-candidate.wav",
    "e50af396212973695e67cd70725d8e4073844d044f8ede6fd2dc74e6d62fbe7d"],
  ["bcw_voice_autoplay_end", "BCW-voice-autoplay-end-final.wav",
    "01925e3e61563b2481ce0942517e8806eeba2aace21db5c522b8fa66eac641f7"],
];

const key = createHash("sha256")
  .update(Buffer.concat(PARTS.map((p) =>
    Buffer.from([...p].map((b) => b ^ MASK)))))
  .digest();

const here = dirname(fileURLToPath(import.meta.url));
const inputDir = process.argv[2];
if (!inputDir) {
  throw new Error("usage: node shell/pack-voice-autoplay-sounds.mjs <folder with approved WAV files>");
}
const chunks = [Buffer.from("BCWP1"), Buffer.from([FILES.length])];
for (const [name, file, expected] of FILES) {
  const plain = readFileSync(join(inputDir, file));
  if (plain.subarray(0, 4).toString() !== "RIFF"
      || plain.subarray(8, 12).toString() !== "WAVE") {
    throw new Error(name + ": not a WAV file");
  }
  const digest = createHash("sha256").update(plain).digest("hex");
  if (digest !== expected) {
    throw new Error(name + ": not the owner-approved final sound (sha256 "
      + digest + ")");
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
  console.log(name, plain.length, "bytes sha256", digest);
}
const out = join(here, "sounds", "bcw_voice_autoplay_pack.bin");
mkdirSync(dirname(out), { recursive: true });
const blob = Buffer.concat(chunks);
writeFileSync(out, blob);
writeFileSync(out + ".b64", blob.toString("base64") + "\n");
console.log("wrote", out, blob.length, "bytes");
