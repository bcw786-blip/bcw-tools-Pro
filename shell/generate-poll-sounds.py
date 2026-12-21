#!/usr/bin/env python3
"""Generate BCW's three poll sounds (owner order 2026-12-21).

Version 6: owner verdict 2026-12-21 - create (door +
bell) and vote are both APPROVED and final. The end
padlock was not understood, so only the end sound is
remade. No samples, no other app's sound, no bare
sine tone waves:

- bcw_poll_create: the polling place opens and the poll
  is announced - door handle, door swinging open, then
  two warm brass handbell rings: voting is open.
- bcw_poll_vote: APPROVED, do not regenerate. A paper
  ballot dropped in a box: paper swish, wooden slot click,
  soft landing thud.
- bcw_poll_end: the polling shutter comes down - metal
  slats clattering down in their tracks, the bottom bar
  slamming shut, then the bolt thrown home. Voting is
  closed, finished, no way in.

Usage: python3 shell/generate-poll-sounds.py
Writes a plain .ogg under shell/res/raw/ as build-time input
only, plus a WAV copy in ~/workspace/your_files/poll-sounds/
so the owner can listen and approve. Plain poll audio must
never ship (owner security order 2026-12-21): after this,
run node shell/pack-poll-sounds.mjs to seal all three final
sounds into shell/sounds/bcw_poll_pack.bin, update the
SHA-256 in ProtectedSounds.java, then delete the plain
.ogg files. build-apk.py refuses to build while they exist.
"""
import struct
import subprocess
import tempfile
import wave
from pathlib import Path

import numpy as np
from scipy import signal

SR = 48000
PEAK = 10 ** (-1 / 20)  # -1 dBFS
RNG = np.random.default_rng(20261221)


def lowpass(x, cutoff, order=2):
    sos = signal.butter(order, cutoff, btype="low", fs=SR,
                        output="sos")
    return signal.sosfilt(sos, x)


def highpass(x, cutoff, order=2):
    sos = signal.butter(order, cutoff, btype="high", fs=SR,
                        output="sos")
    return signal.sosfilt(sos, x)


def bandpass(x, lo, hi, order=2):
    sos = signal.butter(order, [lo, hi], btype="band", fs=SR,
                        output="sos")
    return signal.sosfilt(sos, x)


def place(buf, sound, start_s, gain=1.0):
    first = int(start_s * SR)
    end = min(len(buf), first + len(sound))
    if end > first:
        buf[first:end] += gain * sound[:end - first]


def finish(buf):
    """Peak-normalize, tiny fades, 16-bit mono frames."""
    buf = buf - np.mean(buf)
    peak = np.max(np.abs(buf)) or 1.0
    buf = buf * (PEAK / peak)
    fade_in = int(0.003 * SR)
    fade_out = int(0.06 * SR)
    buf[:fade_in] *= np.linspace(0, 1, fade_in)
    buf[-fade_out:] *= np.linspace(1, 0, fade_out)
    return struct.pack("<%dh" % len(buf),
                       *np.clip(buf * 32767, -32768, 32767)
                       .astype(np.int16))


# ---------- shared noise-based building blocks ----------
# Everything below is filtered noise, never a bare sine tone:
# wood, paper, hinge and lock sounds are all noise-shaped.

def noise_burst(duration, lo, hi, decay, gain=1.0,
                attack=0.002, order=2):
    """One shaped noise burst through a band, peak-normalised
    so gains mean what they say."""
    n = int(duration * SR)
    x = bandpass(RNG.standard_normal(n), lo, hi, order)
    t = np.arange(n) / SR
    env = np.exp(-t / decay)
    a = max(1, int(attack * SR))
    env[:a] *= np.linspace(0, 1, a)
    x = x * env
    peak = np.max(np.abs(x)) or 1.0
    return gain * x / peak


def scrape(duration, lo, hi, gain=1.0, rough_hz=33.0,
           sweep_up=True):
    """A rough sliding scrape (hinge, shackle, hasp): the
    band sweeps while a wobbling amplitude makes it gritty,
    like metal or wood dragging under friction."""
    n = int(duration * SR)
    x = np.zeros(n)
    segments = 5
    for i in range(segments):
        start = int(i * n / segments)
        end = int((i + 1) * n / segments)
        frac = i / (segments - 1)
        if not sweep_up:
            frac = 1.0 - frac
        seg_lo = lo + (hi - lo) * 0.55 * frac
        seg_hi = lo + (hi - lo) * (0.45 + 0.55 * frac)
        seg = bandpass(RNG.standard_normal(end - start + 800),
                       seg_lo, seg_hi, 2)[400:400 + end - start]
        x[start:end] = seg
    t = np.arange(n) / SR
    rough = 0.45 + 0.55 * np.abs(
        np.sin(2 * np.pi * rough_hz * t
               + 2.2 * np.sin(2 * np.pi * 6.3 * t)))
    env = np.sin(np.pi * np.arange(n) / n) ** 0.65
    x = x * rough * env
    peak = np.max(np.abs(x)) or 1.0
    return gain * x / peak


def wood_knock(duration=0.30, gain=1.0, hollow=1.0):
    """Wooden knock from noise alone: a low thud plus two
    fast-decaying box resonances, no pitched tone."""
    x = noise_burst(duration, 90, 520, 0.055, 1.0)
    x += noise_burst(duration, 170, 300, 0.085 * hollow, 0.55)
    x += noise_burst(duration, 430, 680, 0.038, 0.30)
    place(x, noise_burst(0.03, 900, 2600, 0.006, 0.35), 0.0)
    peak = np.max(np.abs(x)) or 1.0
    return gain * x / peak


def metal_clink(duration=0.16, centre=2800.0, gain=1.0):
    """Small metal clink: narrow noise bands at inharmonic
    centres, decaying fast - a tick of metal, not a bell."""
    x = noise_burst(duration, centre * 0.86, centre * 1.16,
                    0.028, 1.0, order=3)
    x += noise_burst(duration, centre * 1.42, centre * 1.72,
                     0.018, 0.55, order=3)
    x += noise_burst(duration, centre * 2.25, centre * 2.65,
                     0.010, 0.30, order=3)
    peak = np.max(np.abs(x)) or 1.0
    return gain * x / peak


def paper_rustle(duration=0.32, gain=1.0):
    """A short shuffle of paper sheets: fluttering band
    noise with tiny crackles, several sheets at once."""
    n = int(duration * SR)
    x = bandpass(RNG.standard_normal(n), 850, 5200, 2)
    t = np.arange(n) / SR
    flutter = 0.5 + 0.5 * np.sin(
        2 * np.pi * 17 * t + 3.0 * np.sin(2 * np.pi * 4.7 * t))
    env = np.sin(np.pi * np.arange(n) / n) ** 1.1
    x = x * flutter * env
    for _ in range(18):
        pos = int(RNG.integers(0, max(1, n - 300)))
        ln = int(RNG.integers(50, 300))
        burst = highpass(RNG.standard_normal(ln), 3200, 1)
        burst *= np.exp(-np.arange(ln) / (ln / 3))
        x[pos:pos + ln] += 0.6 * burst * env[pos:pos + ln]
    peak = np.max(np.abs(x)) or 1.0
    return gain * x / peak


# ---------- 1. Poll create: door opens, bell announces ----------

def handbell(duration=0.85, gain=1.0):
    """Warm brass handbell: inharmonic partials with a noisy
    strike, fast shimmer decay. A real bell, not a tone."""
    n = int(duration * SR)
    t = np.arange(n) / SR
    x = np.zeros(n)
    for freq, amp, decay in [(1244, 0.62, 0.30), (1866, 0.34, 0.20),
                             (2489, 0.46, 0.24), (3318, 0.22, 0.13),
                             (4978, 0.12, 0.07), (622, 0.20, 0.34)]:
        x += amp * np.sin(2 * np.pi * freq * t
                          + 0.4 * np.sin(2 * np.pi * 31 * t)) \
            * np.exp(-t / decay)
    place(x, noise_burst(0.035, 2400, 7200, 0.006, 0.55), 0.0)
    peak = np.max(np.abs(x)) or 1.0
    return gain * x / peak


def poll_create():
    """Polling opens: door handle turns, the door swings
    open with a soft air whoosh, then a handbell rings
    twice to announce that voting has started."""
    buf = np.zeros(int(1.75 * SR))
    # Door handle pressed: metal clunk + latch release.
    place(buf, metal_clink(0.14, 1900, 0.65), 0.00)
    place(buf, noise_burst(0.05, 900, 3400, 0.010, 0.55), 0.02)
    place(buf, wood_knock(0.18, 0.45, hollow=0.6), 0.03)
    # Door swinging open: air whoosh + faint hinge.
    n = int(0.42 * SR)
    whoosh = bandpass(RNG.standard_normal(n), 300, 1500, 2)
    whoosh *= np.sin(np.pi * np.arange(n) / n) ** 1.3
    whoosh /= (np.max(np.abs(whoosh)) or 1.0)
    place(buf, whoosh, 0.10, 0.55)
    place(buf, scrape(0.34, 420, 1100, 0.22, rough_hz=23.0,
                      sweep_up=True), 0.12)
    # Door comes to rest against its stop.
    place(buf, wood_knock(0.26, 0.70, hollow=0.9), 0.52)
    # Announcement: two clear handbell rings.
    place(buf, handbell(0.85, 0.95), 0.68)
    place(buf, handbell(0.95, 1.0), 1.08)
    return lowpass(buf, 8200, 1)


# ---------- 2. Poll vote: paper ballot drop ----------

def paper_swish(duration=0.42):
    """Paper sliding: band-passed noise whose loudness flutters
    as the sheet bends, with little rustle crackles."""
    n = int(duration * SR)
    noise = RNG.standard_normal(n)
    # Sweep the band upward as the paper speeds up.
    half = n // 2
    a = bandpass(noise[:half], 700, 3400, 2)
    b = bandpass(noise[half:], 1200, 4700, 2)
    x = np.concatenate([a, b])
    t = np.arange(n) / SR
    flutter = (0.55 + 0.45 * np.sin(2 * np.pi * 13 * t
                                    + 2.5 * np.sin(2 * np.pi * 3.1 * t)))
    flutter *= 0.7 + 0.3 * RNG.random(n).cumsum() % 1
    env = np.sin(np.pi * np.arange(n) / n) ** 1.4
    x = x * flutter * env
    # Rustle crackles: tiny high noise bursts at random spots.
    for _ in range(26):
        pos = RNG.integers(0, n - 400)
        ln = RNG.integers(60, 380)
        burst = highpass(RNG.standard_normal(ln), 3000, 1)
        burst *= np.exp(-np.arange(ln) / (ln / 3))
        x[pos:pos + ln] += 0.5 * burst * env[pos:pos + ln]
    return x


def slot_click():
    """Ballot hitting the wooden slot: hard click + knock."""
    n = int(0.16 * SR)
    x = np.zeros(n)
    # Click transient.
    ln = int(0.008 * SR)
    click = highpass(RNG.standard_normal(ln), 1800, 1)
    click *= np.exp(-np.arange(ln) / (0.0016 * SR))
    x[:ln] += 1.1 * click
    # Wooden knock: a few damped box modes, mostly noise-shaped.
    knock = lowpass(RNG.standard_normal(n), 900, 2)
    knock *= np.exp(-np.arange(n) / (0.028 * SR))
    x += 1.5 * knock
    for freq, gain, decay in [(196, 0.55, 0.045), (317, 0.34, 0.03),
                              (523, 0.18, 0.018)]:
        t = np.arange(n) / SR
        x += gain * np.sin(2 * np.pi * freq * t) \
            * np.exp(-t / decay) \
            * (0.7 + 0.3 * np.sin(2 * np.pi * 47 * t))
    return x


def paper_land():
    """Soft thud as the ballot lands inside the box."""
    n = int(0.30 * SR)
    x = lowpass(RNG.standard_normal(n), 520, 2)
    x *= np.exp(-np.arange(n) / (0.075 * SR))
    x *= np.linspace(0, 1, int(0.01 * SR)).tolist() \
        + [1] * (n - int(0.01 * SR))
    rustle = bandpass(RNG.standard_normal(n), 900, 4200, 1)
    rustle *= np.exp(-np.arange(n) / (0.05 * SR)) * 0.35
    return x + rustle


def poll_vote():
    buf = np.zeros(int(1.0 * SR))
    place(buf, paper_swish(), 0.00, 0.85)
    place(buf, slot_click(), 0.40, 0.95)
    place(buf, paper_land(), 0.50, 0.80)
    return lowpass(buf, 6800, 1)


# ---------- 3. Poll end: shutter comes down, bolt thrown ----------

def shutter_slat(centre, gain):
    """One metal shutter slat clattering in its track:
    a short metallic rattle, centre falling as the
    shutter descends."""
    x = metal_clink(0.10, centre, 1.0)
    place(x, noise_burst(0.07, centre * 0.55, centre * 0.95,
                         0.016, 0.55), 0.0)
    peak = np.max(np.abs(x)) or 1.0
    return gain * x / peak


def poll_end():
    """Voting closed: a metal roller shutter rattles
    down slat by slat, the heavy bottom bar slams onto
    the floor, then the bolt slides home with a clunk.
    Heard once, it reads as closed and finished."""
    buf = np.zeros(int(1.70 * SR))
    # Shutter descending: slats clatter faster and lower.
    times = [0.00, 0.09, 0.17, 0.24, 0.30, 0.36, 0.41,
             0.46, 0.50, 0.54]
    for i, t in enumerate(times):
        centre = 3400 - i * 190
        gain = 0.42 + i * 0.045
        place(buf, shutter_slat(centre, gain), t)
    # Rolling rumble under the descent.
    place(buf, scrape(0.58, 380, 1300, 0.34, rough_hz=41.0,
                      sweep_up=False), 0.02)
    # Bottom bar slams shut: the big full stop.
    place(buf, noise_burst(0.05, 1600, 6800, 0.008, 1.15), 0.62)
    place(buf, metal_clink(0.26, 1550, 0.95), 0.62)
    place(buf, wood_knock(0.38, 1.0, hollow=0.45), 0.63)
    place(buf, noise_burst(0.24, 180, 850, 0.06, 0.70), 0.63)
    # Bolt thrown home: slide, then home clunk.
    place(buf, scrape(0.20, 1100, 3400, 0.60, rough_hz=47.0,
                      sweep_up=False), 1.02)
    place(buf, noise_burst(0.04, 1800, 6500, 0.007, 1.0), 1.24)
    place(buf, metal_clink(0.20, 1900, 0.85), 1.24)
    place(buf, wood_knock(0.30, 0.85, hollow=0.5), 1.26)
    return lowpass(buf, 8000, 1)


# Create and vote are owner-approved and final
# (2026-12-21): neither is regenerated here, so their
# files stay byte-identical. Only the end sound is made.
SOUNDS = {
    "bcw_poll_end": ("3-poll-end.wav", poll_end),
}


def write_wav(path, frames):
    with wave.open(str(path), "wb") as wav:
        wav.setnchannels(1)
        wav.setsampwidth(2)
        wav.setframerate(SR)
        wav.writeframes(frames)


def main():
    here = Path(__file__).resolve().parent
    raw_dir = here / "res" / "raw"
    raw_dir.mkdir(parents=True, exist_ok=True)
    listen_dir = (Path.home() / "workspace" / "your_files"
                  / "poll-sounds")
    listen_dir.mkdir(parents=True, exist_ok=True)
    for name, (label, render) in SOUNDS.items():
        buf = render()
        frames = finish(buf)
        wav_path = listen_dir / label
        write_wav(wav_path, frames)
        ogg_path = raw_dir / (name + ".ogg")
        with tempfile.NamedTemporaryFile(
                suffix=".wav", delete=False) as tmp:
            tmp_path = Path(tmp.name)
        write_wav(tmp_path, frames)
        subprocess.run(
            ["ffmpeg", "-y", "-v", "error", "-i", str(tmp_path),
             "-ac", "1", "-c:a", "libvorbis", "-q:a", "5",
             str(ogg_path)], check=True)
        tmp_path.unlink(missing_ok=True)
        print(f"{name}: {len(buf) / SR:.2f}s "
              f"ogg {ogg_path.stat().st_size} bytes, "
              f"wav {wav_path}")


if __name__ == "__main__":
    main()
