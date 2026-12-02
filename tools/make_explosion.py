"""
Generates the fireball animation played when OK is pressed: a sequence of transparent
frames in app/src/main/assets/explosion/ (f00.webp, f01.webp, ...).

Procedural: a turbulent ball (fractal noise) that blows up fast, cools from white-hot
to orange/red, then turns into dark smoke that rises and fades.

Usage: python make_explosion.py <output_dir> [contact_sheet.png]
Needs numpy and Pillow.
"""
import os
import sys

import numpy as np
from PIL import Image

SIZE = 400          # frame size in px (scaled up on the TV; fire is soft, so this is plenty)
FPS = 30
DURATION = 1.9      # seconds
SEED = 7

rng = np.random.default_rng(SEED)


def fractal_noise(n, octaves=5, base=4):
    """Smooth multi-octave value noise in [0,1], n x n."""
    total = np.zeros((n, n), np.float32)
    amp, norm = 1.0, 0.0
    for o in range(octaves):
        cells = base * 2 ** o
        grid = rng.random((cells, cells)).astype(np.float32)
        # Tile 3x3, resize, keep the middle: makes the noise seamless when it wraps.
        big = np.tile(grid, (3, 3))
        img = Image.fromarray((big * 255).astype(np.uint8)).resize((3 * n, 3 * n), Image.BICUBIC)
        total += amp * (np.asarray(img, np.float32)[n:2 * n, n:2 * n] / 255.0)
        norm += amp
        amp *= 0.55
    total /= norm
    return (total - total.min()) / (total.max() - total.min())


NOISE_N = 1024
N1 = fractal_noise(NOISE_N, octaves=6, base=3)
N2 = fractal_noise(NOISE_N, octaves=5, base=5)


def sample(noise, u, v):
    """Bilinear sample with wrap-around; u, v in noise pixels."""
    n = noise.shape[0]
    x0 = np.floor(u).astype(int); y0 = np.floor(v).astype(int)
    fx = u - x0; fy = v - y0
    x0 %= n; y0 %= n; x1 = (x0 + 1) % n; y1 = (y0 + 1) % n
    a = noise[y0, x0] * (1 - fx) + noise[y0, x1] * fx
    b = noise[y1, x0] * (1 - fx) + noise[y1, x1] * fx
    return a * (1 - fy) + b * fy


# Colour ramp by "temperature" 0..1
STOPS = np.array([0.00, 0.12, 0.30, 0.50, 0.70, 0.86, 1.00], np.float32)
COLORS = np.array([
    [38, 34, 32],      # smoke
    [95, 30, 14],      # embers
    [200, 55, 10],     # red-orange
    [250, 120, 20],    # orange
    [255, 185, 60],    # amber
    [255, 232, 150],   # yellow
    [255, 255, 235],   # white-hot
], np.float32)


def ramp(t):
    out = np.empty(t.shape + (3,), np.float32)
    for c in range(3):
        out[..., c] = np.interp(t, STOPS, COLORS[:, c])
    return out


def smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0, 1)
    return t * t * (3 - 2 * t)


def frame(t):
    ys, xs = np.mgrid[0:SIZE, 0:SIZE].astype(np.float32)
    cx = SIZE / 2
    # Smoke rises once the blast is over.
    cy = SIZE * 0.55 - SIZE * 0.13 * max(0.0, t - 0.35) ** 1.4
    dx, dy = xs - cx, ys - cy
    dy *= 1.0 + 0.12 * min(1.0, t / 0.6)  # slightly taller than wide as it rises

    r_max = SIZE * 0.36
    radius = r_max * (1 - np.exp(-t / 0.16)) + SIZE * 0.035 * t + 2
    r = np.sqrt(dx * dx + dy * dy) / radius

    # Texture expands with the ball, plus slower inner churn.
    scale = 0.9 * (r_max / radius) ** 0.85
    n1 = sample(N1, dx * scale + 300, dy * scale + 300)
    n2 = sample(N2, dx * scale * 1.7 + 500 + t * 40, dy * scale * 1.7 + 200 - t * 70)
    n = 0.62 * n1 + 0.38 * n2

    density = 1.0 - r + (n - 0.5) * 1.15
    shape = smoothstep(0.0, 0.22, density)

    heat = np.exp(-t / 0.33)
    # Billows: high-contrast version of the noise so the fire has bright and dark patches.
    billow = smoothstep(0.25, 0.8, n)
    temp = np.clip(density * 1.4, 0, 1) * (0.08 + 0.92 * heat) + 0.5 * heat * smoothstep(0.35, 1.0, density)
    temp = np.clip(temp * (0.45 + 1.0 * billow), 0, 1)

    rgb = ramp(temp)
    # Smoke (cool parts) is a bit see-through; fire is solid.
    alpha = shape * (0.62 + 0.38 * smoothstep(0.08, 0.35, temp))
    fade = 1.0 if t < 0.9 else max(0.0, 1 - (t - 0.9) / (DURATION - 0.9)) ** 1.3
    alpha *= fade

    a8 = np.clip(alpha * 255, 0, 255).astype(np.uint8)
    rgba = np.dstack([np.clip(rgb, 0, 255).astype(np.uint8), a8])
    return Image.fromarray(rgba)


def main():
    out = sys.argv[1]
    sheet = sys.argv[2] if len(sys.argv) > 2 else None
    os.makedirs(out, exist_ok=True)
    for f in os.listdir(out):
        if f.endswith(".webp"):
            os.remove(os.path.join(out, f))
    count = int(DURATION * FPS)
    frames = []
    for i in range(count):
        img = frame(i / FPS)
        img.save(os.path.join(out, f"f{i:02d}.webp"), "WEBP", quality=82, method=6)
        frames.append(img)
    print(f"{count} frames -> {out}")

    if sheet:
        cols, thumb = 8, 160
        picks = frames[:: max(1, len(frames) // 16)][:16]
        rows = (len(picks) + cols - 1) // cols
        bg = Image.new("RGBA", (cols * thumb, rows * thumb), (70, 90, 110, 255))
        for k, im in enumerate(picks):
            bg.alpha_composite(im.resize((thumb, thumb)), ((k % cols) * thumb, (k // cols) * thumb))
        bg.save(sheet)


if __name__ == "__main__":
    main()
