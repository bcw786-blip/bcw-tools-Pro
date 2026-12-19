#!/usr/bin/env python3
"""Generate BCW Document Reader OCR sounds (start / loop / finish).

Original and synthesized here - no samples and no third-party
recordings, so the sounds are BCW's own. They sit in the same
warm D-major family as the BCW Signature Rise notification
sound, but are softer and distinct: a short rising cue when
OCR starts for the page being waited on, a very quiet breathing
pad while that page is prepared, and a resolved rising cue the
moment the page is ready to read.

The loop is seamless by construction, not by crossfade luck:
it is exactly 6.000 s and every component (each tone, the
slow beat between the two shimmer tones, and both amplitude
swells) completes a whole number of cycles in those 6 s, so
the waveform and its slope at the end continue into the start
with no cut, click or level jump. It ships as WAV (PCM), not
OGG: Vorbis encoder delay/padding can put a small gap or click
at a loop point, while the app loops the WAV's PCM sample-
exactly with AudioTrack loop points.

Levels are deliberately subtle so the loop never masks the
screen reader: start peak about -15 dBFS, loop peak about
-25 dBFS, finish peak about -13 dBFS (media volume still
applies on the phone, and the reader has an OCR sounds
on/off choice, on by default).

Usage: python3 shell/generate-ocr-sounds.py
Writes shell/res/raw/bcw_ocr_start.wav, bcw_ocr_loop.wav and
bcw_ocr_finish.wav (mono 22050 Hz 16-bit WAV; these are soft
low tones, so 22050 Hz loses nothing and keeps the app small),
then verifies the loop boundary over many rendered loops and
prints duration / size / peak / RMS / boundary metrics.
Re-running reproduces the same sounds byte for byte.
"""
import math
import struct
import sys
import wave
from pathlib import Path

SAMPLE_RATE = 22050
LOOP_SECONDS = 6.0

START_NAME = "bcw_ocr_start"
LOOP_NAME = "bcw_ocr_loop"
FINISH_NAME = "bcw_ocr_finish"

# Peak targets (dBFS). The loop sits about 10 dB under the cues.
START_PEAK_DB = -15.0
LOOP_PEAK_DB = -25.0
FINISH_PEAK_DB = -13.0


def db_to_amp(db):
    return 10 ** (db / 20.0)


def bell_note(samples, freq, start, length, gain, decay):
    """One soft bell/marimba-like note added into samples."""
    first = int(start * SAMPLE_RATE)
    span = int(length * SAMPLE_RATE)
    harmonics = [(1, 1.0), (2, 0.30), (3, 0.13), (4.01, 0.05)]
    attack = 0.008
    for i in range(span):
        pos = first + i
        if pos >= len(samples):
            break
        t = i / SAMPLE_RATE
        tone = 0.0
        for mult, amp in harmonics:
            tone += amp * math.sin(
                2 * math.pi * freq * mult * t
                + 0.12 * (mult - 1)) * math.exp(
                    -decay * (0.75 + 0.28 * mult) * t)
        # Gentle mallet body, as in Signature Rise.
        tone += 0.16 * math.sin(
            2 * math.pi * freq * 0.5 * t) * math.exp(-9 * t)
        env = (0.5 - 0.5 * math.cos(math.pi * t / attack)
               if t < attack else 1.0)
        fade = min(span, int(0.09 * SAMPLE_RATE))
        if i >= span - fade:
            env *= 0.5 + 0.5 * math.cos(
                math.pi * (i - (span - fade)) / fade)
        samples[pos] += gain * env * tone


def finish_edges(samples, fade_in_s=0.003, fade_out_s=0.05):
    count = len(samples)
    fade_in = int(fade_in_s * SAMPLE_RATE)
    fade_out = int(fade_out_s * SAMPLE_RATE)
    for i in range(count):
        if i < fade_in:
            samples[i] *= i / fade_in
        if i >= count - fade_out:
            samples[i] *= (count - i) / fade_out
    return samples


def normalize(samples, peak_db):
    peak = max(abs(s) for s in samples) or 1.0
    scale = db_to_amp(peak_db) / peak
    return [s * scale for s in samples]


def render_start():
    """0.70 s: D5 then A5, a soft 'reading has begun' rise."""
    samples = [0.0] * int(0.70 * SAMPLE_RATE)
    bell_note(samples, 587.33, 0.00, 0.62, 0.50, 5.2)   # D5
    bell_note(samples, 880.00, 0.16, 0.54, 0.46, 5.0)   # A5
    return normalize(finish_edges(samples), START_PEAK_DB)


def render_finish():
    """1.15 s: A5 - D6 - F#6 resolving upward, page is ready."""
    samples = [0.0] * int(1.15 * SAMPLE_RATE)
    bell_note(samples, 880.00, 0.00, 0.80, 0.46, 4.4)   # A5
    bell_note(samples, 1174.66, 0.14, 0.85, 0.52, 4.0)  # D6
    bell_note(samples, 1479.98, 0.30, 0.85, 0.40, 3.6)  # F#6
    return normalize(finish_edges(samples), FINISH_PEAK_DB)


def render_loop():
    """6.000 s breathing pad, periodic in every component.

    Frequencies are whole cycles per 6 s (multiples of 1/6 Hz):
    294 / 441 / 588 / 882 Hz are D4 / A4 / D5 / A5 within a
    fraction of a cent, and the shimmer pair 588 + 588 1/3 Hz
    beats once per 3 s. The swells are 1 and 2 cycles per loop.
    Nothing in the sum can jump at the wrap.
    """
    count = int(LOOP_SECONDS * SAMPLE_RATE)
    tones = [
        (294.0, 0.52),          # D4 body
        (441.0, 0.34),          # A4
        (588.0, 0.30),          # D5
        (588.0 + 1.0 / 3.0, 0.18),  # shimmer, 3 s beat
        (882.0, 0.12),          # A5 air
        (1176.0, 0.05),         # D6 air
    ]
    samples = []
    for i in range(count):
        t = i / SAMPLE_RATE
        phase = 2 * math.pi * t / LOOP_SECONDS
        # Slow breathing: one main swell plus a gentler second,
        # both whole cycles per loop, never fully silent so the
        # wait always sounds alive, never pulsing like an alarm.
        swell = (0.74
                 + 0.20 * math.cos(phase - math.pi / 2)
                 + 0.06 * math.cos(2 * phase + 0.7))
        tone = 0.0
        for freq, amp in tones:
            tone += amp * math.sin(2 * math.pi * freq * t)
        samples.append(swell * tone)
    return normalize(samples, LOOP_PEAK_DB)


def write_wav(path, samples):
    frames = bytearray()
    for s in samples:
        value = int(max(-1.0, min(1.0, s)) * 32767)
        frames += struct.pack("<h", value)
    with wave.open(str(path), "wb") as wav:
        wav.setnchannels(1)
        wav.setsampwidth(2)
        wav.setframerate(SAMPLE_RATE)
        wav.writeframes(bytes(frames))
    return bytes(frames)


def metrics(name, samples):
    count = len(samples)
    peak = max(abs(s) for s in samples)
    rms = math.sqrt(sum(s * s for s in samples) / count)
    print(f"{name}: {count / SAMPLE_RATE:.3f} s, {count} frames, "
          f"peak {20 * math.log10(peak):.1f} dBFS, "
          f"RMS {20 * math.log10(rms):.1f} dBFS")
    return peak, rms


def verify_loop(samples):
    """Render 20 loops end to end; the wrap must look like any
    other sample step, in value and in slope."""
    count = len(samples)
    internal = [abs(samples[i + 1] - samples[i])
                for i in range(count - 1)]
    max_step = max(internal)
    rms_step = math.sqrt(
        sum(d * d for d in internal) / len(internal))
    boundary = abs(samples[0] - samples[-1])
    # Slope change across the wrap vs the largest inside.
    slope_in = samples[-1] - samples[-2]
    slope_out = samples[1] - samples[0]
    slope_jump = abs(slope_out - slope_in)
    max_slope_jump = max(
        abs((samples[i + 2] - samples[i + 1])
            - (samples[i + 1] - samples[i]))
        for i in range(count - 2))
    loops = 20
    rendered = samples * loops
    wraps = [abs(rendered[k * count] - rendered[k * count - 1])
             for k in range(1, loops)]
    print(f"loop boundary: step {boundary:.6f} "
          f"(max internal step {max_step:.6f}, "
          f"RMS step {rms_step:.6f}, "
          f"boundary/max {boundary / max_step:.3f}); "
          f"slope jump {slope_jump:.6f} "
          f"(max internal {max_slope_jump:.6f}); "
          f"{loops} loops rendered "
          f"({len(rendered) / SAMPLE_RATE:.0f} s), "
          f"worst wrap step {max(wraps):.6f}")
    # A click would be a boundary step far above the waveform's
    # own steps. Require it to be an ordinary step.
    assert boundary <= max_step, "loop boundary step too large"
    assert slope_jump <= max_slope_jump, "loop slope jump too large"
    assert max(wraps) <= max_step, "rendered wrap step too large"
    print("loop boundary: seamless (ordinary sample step, "
          "no cut or click)")


def main():
    out_dir = Path(__file__).resolve().parent / "res" / "raw"
    out_dir.mkdir(parents=True, exist_ok=True)
    start = render_start()
    loop = render_loop()
    finish = render_finish()
    for name, samples in ((START_NAME, start),
                          (LOOP_NAME, loop),
                          (FINISH_NAME, finish)):
        path = out_dir / (name + ".wav")
        write_wav(path, samples)
        metrics(name + ".wav", samples)
        print(f"  {path.name}: {path.stat().st_size} bytes")
    verify_loop(loop)
    return 0


if __name__ == "__main__":
    sys.exit(main())
