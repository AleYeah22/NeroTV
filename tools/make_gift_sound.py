#!/usr/bin/env python3
"""Generates the Christmas present sound: a box rattle, a cork-like "pop" when the lid flies off
(0.65 s in, matching GiftView.POP), then sleigh bells and a bright chime arpeggio.

Standard library only. Writes a WAV, then converts it with macOS `afconvert`:
    python3 tools/make_gift_sound.py
Output: app/src/main/res/raw/gift_sound.m4a
"""
import math
import os
import random
import struct
import subprocess
import tempfile
import wave

RATE = 44100
LENGTH = 2.6
POP_AT = 0.65

random.seed(7)
n = int(RATE * LENGTH)
buf = [0.0] * n


def add(start, samples):
    i0 = int(start * RATE)
    for k, v in enumerate(samples):
        i = i0 + k
        if 0 <= i < n:
            buf[i] += v


def rattle(start, dur):
    """Muffled cardboard taps while the box wiggles."""
    t = start
    while t < start + dur:
        m = int(0.03 * RATE)
        prev = 0.0
        out = []
        for k in range(m):
            prev = prev * 0.85 + random.uniform(-1, 1) * 0.15  # low-passed noise
            out.append(prev * 0.5 * math.exp(-k / (0.006 * RATE)))
        add(t, out)
        t += 0.045 + random.uniform(0, 0.02)


def pop(start):
    """Short downward pitch sweep plus a noise click."""
    m = int(0.12 * RATE)
    out = []
    phase = 0.0
    for k in range(m):
        tt = k / RATE
        f = 900 * math.exp(-tt * 30) + 180
        phase += 2 * math.pi * f / RATE
        env = math.exp(-tt * 38)
        click = random.uniform(-1, 1) * math.exp(-tt * 400)
        out.append(0.8 * env * math.sin(phase) + 0.5 * click)
    add(start, out)


def bell(start, freq, dur=0.9, amp=0.22):
    """Inharmonic partials with a fast attack: a small metal bell."""
    m = int(dur * RATE)
    partials = [(1.0, 1.0), (2.76, 0.5), (5.40, 0.25), (8.93, 0.12)]
    out = []
    for k in range(m):
        tt = k / RATE
        attack = min(1.0, tt / 0.003)
        v = 0.0
        for ratio, a in partials:
            v += a * math.sin(2 * math.pi * freq * ratio * tt) * math.exp(-tt * (3 + ratio * 1.6))
        out.append(amp * attack * v)
    add(start, out)


def sleigh(start, dur):
    """Jingle bells: clusters of tiny high bells shaken in rhythm."""
    t = start
    beat = 0
    while t < start + dur:
        fade = 1 - (t - start) / dur
        for _ in range(4):
            bell(t + random.uniform(0, 0.025), random.uniform(3800, 5600),
                 dur=0.25, amp=0.05 * fade)
        t += 0.11 if beat % 2 == 0 else 0.07
        beat += 1


rattle(0.32, POP_AT - 0.34)
pop(POP_AT)
sleigh(POP_AT + 0.02, 1.4)
# C major arpeggio, up to the high C: "ta-da!"
for i, f in enumerate([1046.5, 1318.5, 1568.0, 2093.0]):
    bell(POP_AT + 0.08 + i * 0.09, f, dur=1.6 - i * 0.1, amp=0.2)

peak = max(abs(v) for v in buf) or 1.0
gain = 0.9 / peak
frames = b"".join(struct.pack("<h", int(max(-1, min(1, v * gain)) * 32767)) for v in buf)

root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
out = os.path.join(root, "app", "src", "main", "res", "raw", "gift_sound.m4a")
with tempfile.TemporaryDirectory() as tmp:
    wav = os.path.join(tmp, "gift.wav")
    with wave.open(wav, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(frames)
    subprocess.run(["afconvert", "-f", "m4af", "-d", "aac", "-b", "128000", wav, out], check=True)
print("wrote", out)
