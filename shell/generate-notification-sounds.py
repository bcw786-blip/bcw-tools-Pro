#!/usr/bin/env python3
"""Generate BCW's one notification sound: Signature Rise.

Original and synthesized here - no samples and no third-party
recordings, so the result is BCW's own and free of any other
app's sound. The owner heard candidate sounds on 2026-12-19
and chose "Sound 1, Signature Rise" only for now: this one
sound plays for every kind of notification (public chat, admin
messages/alerts, app updates, announcements). The notification
channels stay distinct, so each kind keeps its own Android
Settings control and its own in-app choice (BCW Signature Rise
/ phone default / silent); more BCW choices may be added
later, but there are no other BCW sound variants now.

Signature Rise is a warm four-note upward motif
(D5 - F#5 - A5 - D6), bell/marimba-like: fundamental plus
restrained harmonics that decay faster the higher they are, a
gentle mallet body, and a few very quiet early reflections.
These are the exact notes and synthesis the owner approved;
the app file is the mono rendering of that motif (a phone
notification is mono in practice, and mono keeps it small).

Usage: python3 shell/generate-notification-sounds.py
Writes shell/res/raw/bcw_sound_signature_rise.ogg (mono OGG
Vorbis, via ffmpeg), removes any retired bcw_sound_*.ogg
variants, and prints the file's size. Re-running reproduces
the same sound; if the sound ever changes, bump the
channel-id version suffix in BcwNotifications too, because
Android channel sounds are fixed once a channel exists on a
phone.
"""
import math
import struct
import subprocess
import sys
import tempfile
import wave
from pathlib import Path

SAMPLE_RATE = 48000
DURATION = 1.45  # seconds, as approved
NAME = "bcw_sound_signature_rise"
PEAK = 10 ** (-1 / 20)  # -1 dBFS, as approved

# (frequency Hz, start s, length s, gain, brightness, decay)
# The approved Signature Rise motif, note for note.
NOTES = [
    (587.33, 0.00, 0.75, 0.48, 0.90, 4.6),    # D5
    (739.99, 0.13, 0.75, 0.50, 0.95, 4.5),    # F#5
    (880.00, 0.26, 0.82, 0.54, 1.00, 4.3),    # A5
    (1174.66, 0.40, 0.95, 0.58, 0.90, 3.8),   # D6
]
# Very quiet early reflections (delay ms, gain): the spacious
# tail of the approved sound, generated, no samples.
REFLECTIONS = [(37, 0.10), (73, 0.065), (121, 0.04), (181, 0.025)]


def render():
    count = int(DURATION * SAMPLE_RATE)
    samples = [0.0] * count
    for freq, start, length, gain, brightness, decay in NOTES:
        first = int(start * SAMPLE_RATE)
        span = int(length * SAMPLE_RATE)
        harmonics = [
            (1, 1.0),
            (2, 0.34 * brightness),
            (3, 0.16 * brightness),
            (4.01, 0.07 * brightness),
            (5.02, 0.035 * brightness),
        ]
        for i in range(span):
            pos = first + i
            if pos >= count:
                break
            t = i / SAMPLE_RATE
            tone = 0.0
            for mult, amp in harmonics:
                # Higher partials decay faster.
                tone += amp * math.sin(
                    2 * math.pi * freq * mult * t
                    + 0.12 * (mult - 1)) * math.exp(
                        -decay * (0.75 + 0.28 * mult) * t)
            # Gentle mallet body.
            tone += 0.18 * math.sin(
                2 * math.pi * freq * 0.5 * t) * math.exp(-9 * t)
            # 6 ms raised-cosine attack (no click), smooth
            # 80 ms final fade per note.
            attack = 0.006
            env = (0.5 - 0.5 * math.cos(math.pi * t / attack)
                   if t < attack else 1.0)
            fade = min(span, int(0.08 * SAMPLE_RATE))
            if i >= span - fade:
                env *= 0.5 + 0.5 * math.cos(
                    math.pi * (i - (span - fade)) / fade)
            samples[pos] += gain * env * tone
    # Spacious tail: quiet early reflections of the whole motif.
    wet = [0.0] * count
    for delay_ms, gain in REFLECTIONS:
        delay = int(delay_ms * SAMPLE_RATE / 1000)
        for i in range(delay, count):
            wet[i] += samples[i - delay] * gain
    samples = [s + w for s, w in zip(samples, wet)]
    # Peak-normalize to -1 dBFS, tiny fade in/out (no clicks).
    peak = max(abs(s) for s in samples) or 1.0
    scale = PEAK / peak
    fade_in = int(0.003 * SAMPLE_RATE)
    fade_out = int(0.05 * SAMPLE_RATE)
    frames = bytearray()
    for i, s in enumerate(samples):
        if i < fade_in:
            s *= i / fade_in
        if i >= count - fade_out:
            s *= (count - i) / fade_out
        value = int(max(-1.0, min(1.0, s * scale)) * 32767)
        frames += struct.pack("<h", value)
    return bytes(frames)


def main():
    out_dir = Path(__file__).resolve().parent / "res" / "raw"
    out_dir.mkdir(parents=True, exist_ok=True)
    # Retire the old per-kind variants: Signature Rise is the
    # only BCW sound now, and a stale file would still ship.
    for old in sorted(out_dir.glob("bcw_sound_*.ogg")):
        if old.name != NAME + ".ogg":
            old.unlink()
            print(f"removed retired {old.name}")
    with tempfile.TemporaryDirectory() as tmp:
        wav_path = Path(tmp) / (NAME + ".wav")
        with wave.open(str(wav_path), "wb") as wav:
            wav.setnchannels(1)
            wav.setsampwidth(2)
            wav.setframerate(SAMPLE_RATE)
            wav.writeframes(render())
        ogg_path = out_dir / (NAME + ".ogg")
        subprocess.run(
            ["ffmpeg", "-y", "-v", "error", "-i", str(wav_path),
             "-ac", "1", "-ar", str(SAMPLE_RATE),
             "-c:a", "libvorbis", "-q:a", "3",
             "-metadata", "title=BCW Signature Rise",
             "-metadata", "artist=Blind Communication World",
             str(ogg_path)],
            check=True)
    print(f"{ogg_path.name}: {ogg_path.stat().st_size} bytes, "
          f"{DURATION:.2f} s")
    return 0


if __name__ == "__main__":
    sys.exit(main())
