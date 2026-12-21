#!/usr/bin/env python3
"""Build the Phnom Penh building facade atlas (procedural, CC0).

Atlas 4096x1024: 8 columns x 2 rows of 512x512 tiles.
  top row    : building materials (tile index 8..15)
  bottom row : facade bays        (tile index 0..7)
RGBA: RGB = colour, A = glass / window mask (night glow + glass shading).
Output format: "PPTX0001" + uint16 w + uint16 h + 2 pad bytes + raw RGBA (top-down).
"""
import os
import sys
import numpy as np
from PIL import Image, ImageFilter

S = 512
RNG = np.random.default_rng(20261220)


def lin(a, b, n=S):
    return np.linspace(a, b, n, dtype=np.float32)


def noise(scale, seed, octaves=4):
    """Tileable-ish value noise in 0..1, 512x512."""
    rng = np.random.default_rng(seed)
    acc = np.zeros((S, S), np.float32)
    amp = 1.0
    tot = 0.0
    for o in range(octaves):
        n = max(2, int(scale * (2 ** o)))
        g = rng.random((n, n)).astype(np.float32)
        im = Image.fromarray((g * 255).astype(np.uint8)).resize((S, S), Image.BICUBIC)
        acc += np.asarray(im, np.float32) / 255.0 * amp
        tot += amp
        amp *= 0.5
    return acc / tot


def blur(arr, r):
    im = Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8) if arr.max() > 1.5 else (np.clip(arr, 0, 1) * 255).astype(np.uint8))
    return np.asarray(im.filter(ImageFilter.GaussianBlur(r)), np.float32) / 255.0


class Tile:
    def __init__(self, base=(0.8, 0.8, 0.8)):
        self.rgb = np.zeros((S, S, 3), np.float32)
        self.rgb[:, :] = base
        self.a = np.zeros((S, S), np.float32)

    def stucco(self, base, seed, grain=0.045, blotch=0.05, streak=0.05):
        b = np.array(base, np.float32)
        n1 = noise(3, seed, 4) - 0.5
        n2 = noise(26, seed + 1, 3) - 0.5
        # vertical rain streaks: stretched vertical noise
        rng = np.random.default_rng(seed + 7)
        col = rng.random((64, S)).astype(np.float32)
        col = np.asarray(Image.fromarray((col * 255).astype(np.uint8)).resize((S, S), Image.BICUBIC), np.float32) / 255.0 - 0.5
        col = blur(col, 1.2)
        shade = 1.0 + n1 * blotch * 2 + n2 * grain * 2 + col * streak * 2
        shade = np.clip(shade, 0.72, 1.08)
        self.rgb[:, :] = b[None, None, :] * shade[:, :, None]
        self.a[:, :] = 0

    def grime(self, x0, y0, x1, y1, amount=0.18, seed=3, down=True):
        """Soft dark weathering streaks. amounts relative darkening 0..1."""
        rng = np.random.default_rng(seed)
        h = max(1, y1 - y0)
        g = rng.random((max(1, (x1 - x0) // 6), 8)).astype(np.float32)
        g = np.asarray(Image.fromarray((g * 255).astype(np.uint8)).resize((max(1, x1 - x0), h), Image.BICUBIC), np.float32) / 255.0
        if down:
            fade = lin(0.0, 1.0, h)[:, None]
        else:
            fade = lin(1.0, 0.0, h)[:, None]
        m = np.clip(g * (1.0 - fade) * amount, 0, 1)
        self.rgb[y0:y1, x0:x1, :] *= (1.0 - m)[:, :, None]

    def shadow(self, x0, y0, x1, y1, strength=0.35, blur_r=4.0):
        m = np.zeros((S, S), np.float32)
        x0 = max(0, int(x0)); y0 = max(0, int(y0)); x1 = min(S, int(x1)); y1 = min(S, int(y1))
        if x1 <= x0 or y1 <= y0:
            return
        m[y0:y1, x0:x1] = 1.0
        m = blur(m, blur_r)
        self.rgb *= (1.0 - m * strength)[:, :, None]

    def rect(self, x0, y0, x1, y1, col):
        x0 = int(round(x0)); y0 = int(round(y0)); x1 = int(round(x1)); y1 = int(round(y1))
        self.rgb[y0:y1, x0:x1, :] = np.array(col, np.float32)

    def rect_grad(self, x0, y0, x1, y1, c0, c1, horizontal=False):
        x0 = int(round(x0)); y0 = int(round(y0)); x1 = int(round(x1)); y1 = int(round(y1))
        c0 = np.array(c0, np.float32); c1 = np.array(c1, np.float32)
        h = y1 - y0; w = x1 - x0
        if horizontal:
            t = lin(0, 1, w)[None, :, None]
            self.rgb[y0:y1, x0:x1, :] = c0[None, None, :] * (1 - t) + c1[None, None, :] * t
        else:
            t = lin(0, 1, h)[:, None, None]
            self.rgb[y0:y1, x0:x1, :] = c0[None, None, :] * (1 - t) + c1[None, None, :] * t

    def rect_noise(self, x0, y0, x1, y1, base, seed, amt=0.05, alpha=None):
        x0 = int(round(x0)); y0 = int(round(y0)); x1 = int(round(x1)); y1 = int(round(y1))
        b = np.array(base, np.float32)
        n = noise(max(2, (x1 - x0) // 24), seed, 3) - 0.5
        self.rgb[y0:y1, x0:x1, :] = b[None, None, :] * (1.0 + n[y0:y1, x0:x1, None] * 2 * amt)
        if alpha is not None:
            self.a[y0:y1, x0:x1] = alpha

    def bevel_rect(self, x0, y0, x1, y1, col, hi=1.12, lo=0.80, t=2):
        """Flat rectangle with 1-2px highlight top/left and shadow bottom/right."""
        x0 = int(round(x0)); y0 = int(round(y0)); x1 = int(round(x1)); y1 = int(round(y1))
        c = np.array(col, np.float32)
        self.rgb[y0:y1, x0:x1, :] = c
        self.rgb[y0:y0 + t, x0:x1, :] = np.clip(c * hi, 0, 1)
        self.rgb[y0:y1, x0:x0 + t, :] = np.clip(c * (hi * 0.98), 0, 1)
        self.rgb[y1 - t:y1, x0:x1, :] = np.clip(c * lo, 0, 1)
        self.rgb[y0:y1, x1 - t:x1, :] = np.clip(c * (lo * 1.03), 0, 1)

    def glass(self, x0, y0, x1, y1, top, bottom, seed=1, alpha=235, streaks=True, tone=None):
        """Sky-reflecting glass pane."""
        x0 = int(round(x0)); y0 = int(round(y0)); x1 = int(round(x1)); y1 = int(round(y1))
        w = x1 - x0; h = y1 - y0
        if w <= 0 or h <= 0:
            return
        c0 = np.array(top, np.float32); c1 = np.array(bottom, np.float32)
        t = lin(0, 1, h)[:, None, None]
        pane = c0[None, None, :] * (1 - t) + c1[None, None, :] * t
        pane = np.broadcast_to(pane, (h, w, 3)).copy()
        if streaks:
            yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
            d = (xx / max(1, w) * 0.75 + yy / max(1, h) * 0.60)
            # smooth soft daylight reflections: two diagonal bands, gentle cloud
            band = np.exp(-((d - 0.42) ** 2) / 0.030) * 0.13 + np.exp(-((d - 0.86) ** 2) / 0.050) * 0.09
            pane += band[:, :, None] * np.array([0.92, 0.97, 1.0], np.float32)
            rng = np.random.default_rng(seed)
            g = rng.random((2, 2)).astype(np.float32)
            g = np.asarray(Image.fromarray((g * 255).astype(np.uint8)).resize((w, h), Image.BICUBIC), np.float32) / 255.0
            pane *= (0.95 + 0.08 * g)[:, :, None]
            # soft dark sky/ceiling vignette at the top and frame shadow
            vt = lin(0.82, 1.0, h)[:, None, None]
            pane *= vt
            edge = np.minimum(np.minimum(xx, w - 1 - xx) / max(1.0, min(w, h) * 0.10), 1.0)
            edge = 0.86 + 0.14 * np.clip(edge, 0, 1)
            pane *= edge[:, :, None]
        self.rgb[y0:y1, x0:x1, :] = np.clip(pane, 0, 1)
        self.a[y0:y1, x0:x1] = alpha

    def curtain(self, x0, y0, x1, y1, base=(0.88, 0.84, 0.74), folds=9):
        x0 = int(round(x0)); y0 = int(round(y0)); x1 = int(round(x1)); y1 = int(round(y1))
        w = x1 - x0; h = y1 - y0
        if w <= 0 or h <= 0:
            return
        xx = np.arange(w, dtype=np.float32)[None, :] / max(1.0, w - 1)
        fold = 0.86 + 0.16 * np.sin(xx * folds * 6.2831853)
        b = np.array(base, np.float32)
        pane = b[None, None, :] * fold[:, :, None] * lin(0.96, 0.80, max(2, h))[:h, None, None]
        self.rgb[y0:y1, x0:x1, :] = np.clip(pane, 0, 1)
        self.a[y0:y1, x0:x1] *= 0.45

    def louver(self, x0, y0, x1, y1, col, slat=13, gap=4, alpha=0, angle_hi=1.22, angle_lo=0.66):
        """Wooden louvred shutter panel."""
        x0 = int(round(x0)); y0 = int(round(y0)); x1 = int(round(x1)); y1 = int(round(y1))
        c = np.array(col, np.float32)
        self.rgb[y0:y1, x0:x1, :] = c * 0.55
        if alpha is not None and alpha >= 0:
            self.a[y0:y1, x0:x1] = alpha
        # side stiles
        st = max(3, (x1 - x0) // 14)
        self.bevel_rect(x0, y0, x0 + st, y1, c, hi=angle_hi, lo=angle_lo, t=1)
        self.bevel_rect(x1 - st, y0, x1, y1, c, hi=angle_hi, lo=angle_lo, t=1)
        # top & bottom rails
        rail = max(4, (y1 - y0) // 12)
        self.bevel_rect(x0, y0, x1, y0 + rail, c, hi=angle_hi, lo=angle_lo, t=1)
        self.bevel_rect(x0, y1 - rail, x1, y1, c, hi=angle_hi, lo=angle_lo, t=1)
        # slats between stiles
        y = y0 + rail + gap
        while y + slat <= y1 - rail - gap + 1:
            xx0 = x0 + st
            xx1 = x1 - st
            self.rgb[y:y + slat, xx0:xx1, :] = c * 0.90
            self.rgb[y:y + 2, xx0:xx1, :] = np.clip(c * angle_hi, 0, 1)
            self.rgb[y + slat - 2:y + slat, xx0:xx1, :] = c * angle_lo
            # right-side AO on each slat
            self.rgb[y:y + slat, xx1 - 3:xx1, :] *= 0.85
            self.rgb[y:y + slat, xx0:xx0 + 2, :] *= 1.04
            y += slat + gap

    def frame(self, x0, y0, x1, y1, col, t=12, hi=1.10, lo=0.78):
        c = np.array(col, np.float32)
        self.bevel_rect(x0, y0, x1, y0 + t, c, hi=hi, lo=lo, t=1)
        self.bevel_rect(x0, y1 - t, x1, y1, c, hi=hi, lo=lo, t=1)
        self.bevel_rect(x0, y0, x0 + t, y1, c, hi=hi, lo=lo, t=1)
        self.bevel_rect(x1 - t, y0, x1, y1, c, hi=hi, lo=lo, t=1)

    def img(self):
        rgb = np.clip(self.rgb, 0, 1)
        # global grain + gentle contrast (photographic feel)
        g = (RNG.random((S, S, 1)).astype(np.float32) - 0.5) * 0.022
        rgb = np.clip(rgb + g, 0, 1)
        rgba = np.zeros((S, S, 4), np.uint8)
        rgba[:, :, :3] = (rgb * 255.0 + 0.5).astype(np.uint8)
        rgba[:, :, 3] = (np.clip(self.a, 0, 1) * 255.0 + 0.5).astype(np.uint8)
        return rgba


# ---------------------------------------------------------------- materials (8..15)

def mat_concrete():
    t = Tile((0.76, 0.74, 0.70))
    t.stucco((0.78, 0.76, 0.72), 101, grain=0.035, blotch=0.055, streak=0.075)
    # subtle formwork board joints
    for y in range(0, S, 64):
        t.rgb[y:y + 2, :, :] *= 0.90
        t.rgb[y + 2:y + 4, :, :] *= 1.04
    t.grime(0, 0, S, S, amount=0.10, seed=9, down=False)
    return t.img()


def mat_trim():
    t = Tile((0.90, 0.88, 0.84))
    t.stucco((0.92, 0.90, 0.86), 111, grain=0.018, blotch=0.025, streak=0.03)
    t.rgb[0:3, :, :] *= 1.05
    t.rgb[-3:S, :, :] *= 0.90
    return t.img()


def mat_gold():
    t = Tile((0.86, 0.66, 0.22))
    x = np.linspace(0, 1, S, dtype=np.float32)[None, :]
    brush = (noise(20, 121) - 0.5)
    rng = np.random.default_rng(122)
    col = rng.random((S, 40)).astype(np.float32)
    col = np.asarray(Image.fromarray((col * 255).astype(np.uint8)).resize((S, S), Image.BICUBIC), np.float32) / 255.0 - 0.5
    shade = 1.0 + brush * 0.10 + col * 0.16 + 0.10 * np.sin(x * 6.2831853)
    base = np.array((0.88, 0.68, 0.22), np.float32)
    t.rgb = np.clip(base[None, None, :] * shade[:, :, None], 0, 1)
    # warm highlights / deep reflections
    t.rgb[:, :, 0] = np.clip(t.rgb[:, :, 0] * 1.04 + 0.02, 0, 1)
    t.rgb[:, :, 2] = np.clip(t.rgb[:, :, 2] * 0.92, 0, 1)
    return t.img()


def mat_stone():
    t = Tile((0.62, 0.60, 0.56))
    t.stucco((0.64, 0.62, 0.58), 131, grain=0.06, blotch=0.075, streak=0.06)
    for y in range(0, S, 128):
        off = 64 if (y // 128) % 2 else 0
        t.rgb[y:y + 5, :, :] *= 0.72
        t.rgb[y + 5:y + 8, :, :] *= 1.10
        for x in range(off, S, 128):
            t.rgb[y:y + 128, x:x + 5, :] *= 0.72
            t.rgb[y:y + 128, x + 5:x + 8, :] *= 1.08
    return t.img()


def mat_glass():
    t = Tile((0.3, 0.5, 0.75))
    t.glass(0, 0, S, S, (0.42, 0.66, 0.88), (0.12, 0.30, 0.54), seed=141, alpha=255)
    t.curtain(0, 60, S, 220, base=(0.72, 0.82, 0.92), folds=3)
    t.frame(0, 0, S, S, (0.78, 0.82, 0.86), t=12)
    t.bevel_rect(246, 0, 266, S, (0.78, 0.82, 0.86), hi=1.10, lo=0.8, t=2)
    t.a[0:12, :] = 0; t.a[-12:, :] = 0; t.a[:, 0:12] = 0; t.a[:, -12:] = 0
    t.a[:, 246:266] = 0
    return t.img()


def mat_metal():
    t = Tile((0.68, 0.71, 0.75))
    rng = np.random.default_rng(151)
    col = rng.random((80, S)).astype(np.float32)
    col = np.asarray(Image.fromarray((col * 255).astype(np.uint8)).resize((S, S), Image.BICUBIC), np.float32) / 255.0 - 0.5
    col = blur(col, 0.8)
    base = np.array((0.70, 0.73, 0.77), np.float32)
    t.rgb = np.clip(base[None, None, :] * (1.0 + col[:, :, None] * 0.20 + (noise(4, 152) - 0.5)[:, :, None] * 0.05), 0, 1)
    return t.img()


def mat_rooftile():
    """Red clay Khmer roof tiles seen from above (rows of curved tiles)."""
    t = Tile((0.72, 0.32, 0.20))
    rng = np.random.default_rng(161)
    row_h = 46
    tile_w = 42
    base = np.array((0.74, 0.33, 0.20), np.float32)
    for r, y0 in enumerate(range(-10, S + row_h, row_h)):
        off = (tile_w // 2) if r % 2 else 0
        for c in range(-1, S // tile_w + 2):
            x0 = c * tile_w + off
            tint = 1.0 + (rng.random() - 0.5) * 0.22
            hue = rng.random()
            col = base.copy()
            col[0] *= tint * (0.94 + 0.16 * hue)
            col[1] *= tint
            col[2] *= tint * (0.92 + 0.12 * (1 - hue))
            t.rect(x0, y0, x0 + tile_w, y0 + row_h, col)
            # curved highlight on each barrel tile
            for xx in range(max(0, x0 + 3), min(S, x0 + tile_w - 3)):
                u = (xx - x0) / tile_w
                hl = 0.78 + 0.50 * np.sin(u * 3.14159)
                t.rgb[max(0, y0):min(S, y0 + row_h), xx, :] = np.clip(col * hl, 0, 1)
            # dark joint under the overlapping lip and at tile sides
            if 0 <= y0 < S:
                t.rgb[y0:min(S, y0 + 5), max(0, x0):min(S, x0 + tile_w), :] *= 0.55
            if 0 <= y0 + row_h - 6 < S:
                yb = y0 + row_h - 6
                t.rgb[max(0, yb):min(S, yb + 6), max(0, x0):min(S, x0 + tile_w), :] *= lin(0.75, 1.0, 6)[:max(0, min(S, yb + 6) - max(0, yb)), None, None] if False else 0.82
            if 0 <= x0 < S:
                t.rgb[max(0, y0):min(S, y0 + row_h), x0:min(S, x0 + 2), :] *= 0.50
    # weathering moss / dust
    n = (noise(5, 162, 3) - 0.5)
    t.rgb *= (1.0 + n[:, :, None] * 0.16)
    t.rgb = np.clip(t.rgb, 0, 1)
    t.a[:] = 0
    return t.img()


def mat_zinc():
    t = Tile((0.62, 0.68, 0.72))
    xx = np.arange(S, dtype=np.float32)[None, :]
    rib = 0.86 + 0.16 * np.sin(xx / 24.0 * 6.2831853)
    base = np.array((0.60, 0.67, 0.72), np.float32)
    rng = np.random.default_rng(171)
    col = rng.random((6, S)).astype(np.float32)
    col = np.asarray(Image.fromarray((col * 255).astype(np.uint8)).resize((S, S), Image.BICUBIC), np.float32) / 255.0 - 0.5
    shade = rib * (1.0 + col * 0.14 + (noise(3, 172) - 0.5) * 0.08)
    t.rgb = np.clip(base[None, None, :] * shade[:, :, None], 0, 1)
    # faint seam lines & rust streaks
    for x in range(0, S, 96):
        t.rgb[:, x:x + 2, :] *= 0.84
    t.grime(0, 0, S, S, amount=0.16, seed=173, down=True)
    t.a[:] = 0
    return t.img()


# ---------------------------------------------------------------- facades (0..7)

def facade_shophouse():
    """F0: Phnom Penh shophouse upper-floor bay, cream stucco, louvred shutters, AC."""
    t = Tile()
    t.stucco((0.89, 0.83, 0.69), 201, grain=0.04, blotch=0.05, streak=0.06)
    t.rect(0, 0, S, 8, (0.72, 0.67, 0.56))
    t.rect(0, S - 10, S, S, (0.74, 0.69, 0.58))
    for i, cx in enumerate((132, 372)):
        x0 = cx - 84; x1 = cx + 84
        y0 = 78; y1 = 330
        # recess shadow + frame
        t.shadow(x0 - 6, y0 - 6, x1 + 6, y1 + 10, 0.35, 5)
        t.frame(x0, y0, x1, y1, (0.86, 0.85, 0.80), t=13)
        if i == 0:
            # left window: glass with open louvred shutters at the sides
            t.glass(x0 + 13, y0 + 13, x1 - 13, y1 - 13, (0.40, 0.52, 0.62), (0.12, 0.17, 0.22), seed=211, alpha=225)
            # interior: curtain top, hint of furniture
            t.rect_noise(x0 + 13, y0 + 13, x1 - 13, y0 + 60, (0.45, 0.42, 0.36), 212, 0.10)
            t.a[y0 + 13:y0 + 60, x0 + 13:x1 - 13] = 40
            # centre mullion
            t.bevel_rect(cx - 6, y0 + 13, cx + 6, y1 - 13, (0.84, 0.83, 0.78), t=1)
            # open shutter panel on the right side of opening
            t.louver(x1 - 58, y0 + 13, x1 - 13, y1 - 13, (0.42, 0.27, 0.16), slat=12, gap=4, alpha=0)
        else:
            # right window: closed brown louvred shutters, two panels
            t.louver(x0 + 10, y0 + 10, cx - 3, y1 - 10, (0.41, 0.26, 0.15), slat=12, gap=4, alpha=0)
            t.louver(cx + 3, y0 + 10, x1 - 10, y1 - 10, (0.39, 0.25, 0.14), slat=12, gap=4, alpha=0)
            t.bevel_rect(cx - 4, y0 + 8, cx + 4, y1 - 8, (0.34, 0.22, 0.13), t=1)
        # white sill + shadow
        t.shadow(x0 - 8, y1, x1 + 8, y1 + 22, 0.32, 5)
        t.bevel_rect(x0 - 9, y1 - 2, x1 + 9, y1 + 14, (0.90, 0.89, 0.85), hi=1.06, lo=0.82, t=2)
        t.grime(x0 - 4, y1 + 16, x1 + 4, min(S, y1 + 120), amount=0.30, seed=213 + i, down=True)
    # grey wall AC unit under right window
    ax0, ay0, ax1, ay1 = 322, 392, 424, 452
    t.shadow(ax0 - 4, ay0 + 10, ax1 + 12, ay1 + 16, 0.34, 5)
    t.bevel_rect(ax0, ay0, ax1, ay1, (0.82, 0.83, 0.83), hi=1.06, lo=0.80, t=3)
    # fan grille (right side circle-ish) + louvre vents
    for yy in range(ay0 + 8, ay1 - 6, 6):
        t.rgb[yy:yy + 2, ax0 + 8:ax0 + 46, :] *= 0.62
    cxg = ax0 + 68; cyg = (ay0 + ay1) // 2
    yy, xx = np.mgrid[0:S, 0:S]
    rr = np.sqrt((xx - cxg) ** 2 + (yy - cyg) ** 2)
    ring = (rr < 24) & (rr > 5)
    t.rgb[ring] *= 0.60
    t.rgb[(rr < 14) & (rr > 10)] *= 0.60
    t.grime(ax0 + 10, ay1, ax1 - 10, min(S, ay1 + 50), amount=0.28, seed=218, down=True)
    return t.img()


def facade_shopfront():
    """F1: open ground-floor shopfront (shutter box, shelves of goods, glass counter)."""
    t = Tile()
    t.stucco((0.88, 0.82, 0.69), 301, grain=0.035, blotch=0.04, streak=0.05)
    # fascia sign band
    t.rect_noise(0, 30, S, 100, (0.10, 0.30, 0.55), 302, 0.06)
    t.rect(0, 30, S, 35, (0.88, 0.72, 0.30))
    t.rect(0, 95, S, 100, (0.88, 0.72, 0.30))
    for x in (60, 200, 340, 452):
        t.rect(x - 3, 46, x + 3, 54, (0.92, 0.90, 0.82))  # simple painted blocks, no text
        t.rect(x - 30, 60, x + 30, 70, (0.90, 88 / 100.0, 0.55))
    # roller shutter box
    t.bevel_rect(0, 100, S, 130, (0.70, 0.72, 0.74), hi=1.08, lo=0.78, t=2)
    for y in range(106, 128, 6):
        t.rgb[y:y + 2, :, :] *= 0.80
    # dark interior opening
    ox0, ox1, oy0, oy1 = 34, S - 34, 130, 478
    t.rect_grad(ox0, oy0, ox1, oy1, (0.10, 0.09, 0.08), (0.24, 0.21, 0.17))
    t.a[oy0:oy1, ox0:ox1] = 0.28
    # shelves with goods
    rng = np.random.default_rng(303)
    palette = [(0.82, 0.22, 0.18), (0.92, 0.74, 0.16), (0.16, 0.42, 0.74), (0.20, 0.58, 0.34),
               (0.90, 0.52, 0.18), (0.88, 0.88, 0.84), (0.62, 0.22, 0.48), (0.18, 0.56, 0.60),
               (0.72, 0.52, 0.34), (0.94, 0.92, 0.70)]
    for si, sy in enumerate((170, 226, 282)):
        t.rect(ox0, sy + 40, ox1, sy + 46, (0.34, 0.26, 0.18))
        t.rect(ox0, sy + 46, ox1, sy + 48, (0.12, 0.10, 0.08))
        x = ox0 + 6
        while x < ox1 - 16:
            w = int(rng.integers(14, 32))
            h = int(rng.integers(22, 38))
            c = palette[int(rng.integers(0, len(palette)))]
            ca = np.array(c, np.float32)
            gray = float(ca.mean())
            ca = (ca * 0.72 + gray * 0.28) * 0.80
            c = tuple(np.clip(ca * (0.82 + 0.28 * rng.random()), 0, 1))
            t.bevel_rect(x, sy + 40 - h, min(x + w, ox1 - 4), sy + 40, c, hi=1.08, lo=0.76, t=1)
            x += w + int(rng.integers(2, 8))
    # hanging goods from the top of the opening
    for x in range(ox0 + 14, ox1 - 14, 26):
        h = int(rng.integers(18, 40))
        c = palette[int(rng.integers(0, len(palette)))]
        t.rect(x, oy0, x + 2, oy0 + h, (0.20, 0.20, 0.20))
        t.bevel_rect(x - 7, oy0 + h, x + 9, oy0 + h + 16, tuple(np.array(c) * 0.66), t=1)
    # glass display counter
    t.rect(ox0 + 24, 392, ox1 - 30, 438, (0.20, 0.16, 0.12))
    t.glass(ox0 + 24, 356, ox1 - 30, 392, (0.66, 0.80, 0.82), (0.48, 0.62, 0.64), seed=304, alpha=210, streaks=True)
    t.frame(ox0 + 24, 356, ox1 - 30, 392, (0.72, 0.74, 0.76), t=5)
    t.rect_noise(ox0 + 24, 392, ox1 - 30, 440, (0.48, 0.40, 0.32), 305, 0.10)
    t.rect(ox0 + 24, 356, ox1 - 30, 360, (0.86, 0.86, 0.84))
    # tiled shop floor
    t.rect_noise(ox0, 450, ox1, oy1, (0.70, 0.66, 0.58), 306, 0.08, alpha=150)
    for gx in range(ox0, ox1, 44):
        t.rgb[450:oy1, gx:gx + 2, :] *= 0.76
    # pillars + plinth
    for x0, x1 in ((0, ox0), (ox1, S)):
        c = np.array((0.83, 0.78, 0.65), np.float32)
        t.rgb[:, x0:x1, :] = c[None, None, :] * (0.94 + 0.10 * noise(5, 307 + x0)[:, x0:x1, None])
        t.grime(x0, 130, x1, 430, amount=0.30, seed=308 + x0, down=True)
    t.shadow(ox0 - 12, oy0, ox0, oy1, 0.30, 4)
    t.shadow(ox1, oy0, ox1 + 12, oy1, 0.30, 4)
    t.shadow(ox0, oy0, ox1, oy0 + 16, 0.35, 4)
    t.rect_noise(0, 478, S, S, (0.62, 0.60, 0.56), 309, 0.06)
    for gx in range(0, S, 64):
        t.rgb[478:S, gx:gx + 2, :] *= 0.78
    return t.img()


def facade_blue_glass():
    """F2: blue reflective glass curtain-wall bay, silver mullions."""
    t = Tile((0.3, 0.48, 0.68))
    # spandrel bands
    t.rect_noise(0, 0, S, 34, (0.20, 0.30, 0.42), 401, 0.05)
    t.rect_noise(0, 350, S, 470, (0.18, 0.27, 0.38), 402, 0.05)
    t.rect_noise(0, 470, S, S, (0.20, 0.30, 0.42), 403, 0.05)
    t.rect(0, 34, S, 42, (0.08, 0.12, 0.18))
    # vision glass, 2 panes
    t.glass(16, 42, 252, 350, (0.56, 0.78, 0.96), (0.20, 0.40, 0.66), seed=404, alpha=250)
    t.glass(260, 42, S - 16, 350, (0.48, 0.72, 0.93), (0.17, 0.36, 0.62), seed=405, alpha=250)
    # faint interior blinds / ceiling lights behind some panes
    t.a[42:350, 16:252] = 250
    # aluminium mullions
    alu = (0.78, 0.81, 0.84)
    t.bevel_rect(0, 0, 16, S, alu, hi=1.08, lo=0.80, t=2)
    t.bevel_rect(S - 16, 0, S, S, alu, hi=1.08, lo=0.80, t=2)
    t.bevel_rect(252, 34, 260, 350, alu, hi=1.08, lo=0.80, t=1)
    t.bevel_rect(0, 350, S, 362, alu, hi=1.08, lo=0.80, t=2)
    t.bevel_rect(0, 0, S, 10, alu, hi=1.08, lo=0.80, t=2)
    for (x0, y0, x1, y1) in ((0, 0, 16, S), (S - 16, 0, S, S), (252, 34, 260, 350),
                             (0, 350, S, 362), (0, 0, S, 10), (0, 470, S, 480)):
        t.a[y0:y1, x0:x1] = 0
    t.a[34:42, :] = 0; t.a[350:470, :] = 0; t.a[470:, :] = 0
    return t.img()


def facade_heritage():
    """F3: French-colonial heritage bay, ochre wall, green louvred shutters."""
    t = Tile()
    t.stucco((0.86, 0.63, 0.24), 501, grain=0.035, blotch=0.05, streak=0.06)
    # pilaster strips
    for x0, x1 in ((0, 20), (S - 20, S)):
        t.rect_noise(x0, 0, x1, S, (0.90, 0.84, 0.70), 502 + x0, 0.03)
        t.shadow(x1, 0, x1 + 8, S, 0.20, 4)
    t.shadow(0, 0, 20, S, 0.18, 4) if False else None
    # cornice top & base plinth
    t.bevel_rect(0, 0, S, 26, (0.92, 0.89, 0.80), hi=1.05, lo=0.82, t=2)
    t.shadow(0, 26, S, 44, 0.32, 5)
    t.bevel_rect(0, 486, S, S, (0.88, 0.85, 0.76), hi=1.04, lo=0.84, t=2)
    t.shadow(0, 470, S, 486, 0.20, 4)
    for cx in (136, 376):
        x0 = cx - 80; x1 = cx + 80; y0 = 74; y1 = 372
        t.shadow(x0 - 8, y0 - 8, x1 + 8, y1 + 12, 0.34, 5)
        t.frame(x0, y0, x1, y1, (0.92, 0.90, 0.84), t=18)
        # keystone
        t.bevel_rect(cx - 14, y0 - 16, cx + 14, y0 + 6, (0.93, 0.91, 0.85), t=2)
        # green louvered shutters closed
        t.louver(x0 + 18, y0 + 18, cx - 3, y1 - 18, (0.20, 0.40, 0.28), slat=13, gap=4, alpha=0)
        t.louver(cx + 3, y0 + 18, x1 - 18, y1 - 18, (0.19, 0.38, 0.27), slat=13, gap=4, alpha=0)
        t.bevel_rect(cx - 4, y0 + 16, cx + 4, y1 - 16, (0.16, 0.32, 0.23), t=1)
        # sill
        t.shadow(x0 - 10, y1, x1 + 10, y1 + 22, 0.30, 5)
        t.bevel_rect(x0 - 10, y1 - 2, x1 + 10, y1 + 16, (0.93, 0.91, 0.86), hi=1.06, lo=0.82, t=2)
        t.grime(x0, y1 + 18, x1, min(S, y1 + 100), amount=0.24, seed=510 + cx, down=True)
    # wall weather stains
    t.grime(0, 40, S, 250, amount=0.16, seed=511, down=True)
    return t.img()


def facade_modern():
    """F4: modern townhouse floor bay, clean white render, dark-framed sliding glazing."""
    t = Tile()
    t.stucco((0.88, 0.87, 0.84), 601, grain=0.02, blotch=0.028, streak=0.025)
    # horizontal render grooves
    for y in (162, 322, 472):
        t.rgb[y:y + 2, :, :] *= 0.86
        t.rgb[y + 2:y + 4, :, :] *= 1.025
    # big sliding window
    x0, y0, x1, y1 = 58, 86, 384, 338
    t.shadow(x0 - 6, y0 - 6, x1 + 8, y1 + 10, 0.30, 5)
    t.frame(x0, y0, x1, y1, (0.24, 0.25, 0.27), t=14, hi=1.22, lo=0.72)
    t.glass(x0 + 14, y0 + 14, x0 + 112, y1 - 14, (0.42, 0.58, 0.72), (0.14, 0.24, 0.34), seed=602, alpha=240)
    t.curtain(x0 + 14, y0 + 14, x0 + 112, y1 - 14, base=(0.80, 0.77, 0.70), folds=5)
    t.glass(x0 + 118, y0 + 14, x1 - 14, y1 - 14, (0.38, 0.55, 0.70), (0.12, 0.22, 0.32), seed=603, alpha=240)
    t.bevel_rect(x0 + 112, y0 + 12, x0 + 120, y1 - 12, (0.24, 0.25, 0.27), hi=1.2, lo=0.75, t=1)
    # narrow side window
    sx0, sx1 = 424, 492
    t.shadow(sx0 - 6, y0 - 6, sx1 + 6, y1 + 10, 0.28, 5)
    t.frame(sx0, y0, sx1, y1, (0.24, 0.25, 0.27), t=12, hi=1.22, lo=0.72)
    t.glass(sx0 + 12, y0 + 12, sx1 - 12, y1 - 12, (0.40, 0.56, 0.70), (0.14, 0.24, 0.34), seed=605, alpha=240)
    # stone sills
    t.bevel_rect(x0 - 8, y1 + 2, x1 + 8, y1 + 18, (0.72, 0.70, 0.66), hi=1.05, lo=0.82, t=2)
    t.bevel_rect(sx0 - 6, y1 + 2, sx1 + 6, y1 + 16, (0.72, 0.70, 0.66), hi=1.05, lo=0.82, t=2)
    t.grime(x0, y1 + 18, x1, min(S, y1 + 110), amount=0.20, seed=606, down=True)
    # dark base plinth
    t.rect_noise(0, 476, S, S, (0.44, 0.44, 0.45), 607, 0.04)
    t.rect(0, 476, S, 480, (0.62, 0.62, 0.62))
    return t.img()


def facade_brick():
    """F5: exposed red-brick bay with concrete lintels and dark framed windows."""
    t = Tile()
    # brick field
    bw, bh, mortar = 64, 27, 5
    rng = np.random.default_rng(701)
    base = np.array((0.66, 0.32, 0.21), np.float32)
    t.rgb[:, :] = np.array((0.66, 0.62, 0.55), np.float32)
    for r, y0 in enumerate(range(0, S, bh)):
        off = (bw // 2) if r % 2 else 0
        for c in range(-1, S // bw + 2):
            x0 = c * bw + off
            v = rng.random()
            col = base * (0.80 + 0.36 * v)
            col[0] *= 0.95 + 0.10 * rng.random()
            col[2] *= 0.88 + 0.20 * rng.random()
            t.rect(x0 + 1, y0 + 1, x0 + bw - 1, y0 + bh - 1, np.clip(col, 0, 1))
        t.rgb[y0:y0 + 1, :, :] *= 0.86
    n = (noise(4, 702, 3) - 0.5)
    t.rgb *= (1.0 + n[:, :, None] * 0.14)
    t.rgb = np.clip(t.rgb, 0, 1)
    t.rect_noise(0, 0, S, 16, (0.72, 0.69, 0.63), 703, 0.04)
    t.rect_noise(0, S - 18, S, S, (0.70, 0.67, 0.61), 704, 0.04)
    for cx in (134, 378):
        x0 = cx - 78; x1 = cx + 78; y0 = 110; y1 = 330
        t.shadow(x0 - 6, y0 - 6, x1 + 6, y1 + 8, 0.34, 5)
        # concrete lintel and sill
        t.bevel_rect(x0 - 14, y0 - 22, x1 + 14, y0, (0.78, 0.76, 0.71), hi=1.05, lo=0.82, t=2)
        t.bevel_rect(x0 - 10, y1, x1 + 10, y1 + 16, (0.76, 0.74, 0.69), hi=1.05, lo=0.82, t=2)
        t.frame(x0, y0, x1, y1, (0.20, 0.22, 0.25), t=12, hi=1.22, lo=0.74)
        t.glass(x0 + 12, y0 + 12, x1 - 12, y1 - 12, (0.38, 0.50, 0.60), (0.12, 0.17, 0.22), seed=705 + cx, alpha=230)
        t.bevel_rect(cx - 4, y0 + 12, cx + 4, y1 - 12, (0.20, 0.22, 0.25), t=1)
        t.grime(x0, y1 + 16, x1, min(S, y1 + 90), amount=0.22, seed=706 + cx, down=True)
    return t.img()


def facade_teal_glass():
    """F6: emerald-teal glass curtain-wall bay, pale mullions."""
    t = Tile((0.25, 0.5, 0.48))
    t.rect_noise(0, 0, S, 30, (0.14, 0.27, 0.28), 801, 0.05)
    t.rect_noise(0, 352, S, 478, (0.13, 0.25, 0.26), 802, 0.05)
    t.rect_noise(0, 478, S, S, (0.14, 0.27, 0.28), 803, 0.05)
    t.glass(14, 38, 252, 352, (0.40, 0.74, 0.72), (0.12, 0.36, 0.36), seed=804, alpha=250)
    t.glass(260, 38, S - 14, 352, (0.34, 0.68, 0.67), (0.10, 0.32, 0.33), seed=805, alpha=250)
    # light blinds in some panes
    t.curtain(14, 38, 252, 120, base=(0.74, 0.86, 0.85), folds=6)
    alu = (0.80, 0.82, 0.83)
    t.bevel_rect(0, 0, 14, S, alu, hi=1.08, lo=0.82, t=2)
    t.bevel_rect(S - 14, 0, S, S, alu, hi=1.08, lo=0.82, t=2)
    t.bevel_rect(252, 30, 260, 352, alu, hi=1.08, lo=0.82, t=1)
    t.bevel_rect(0, 352, S, 364, alu, hi=1.08, lo=0.82, t=2)
    t.bevel_rect(0, 0, S, 10, alu, hi=1.08, lo=0.82, t=2)
    t.a[0:10, :] = 0; t.a[0:30, :] = 0; t.a[352:480, :] = 0; t.a[478:, :] = 0
    t.a[:, 0:14] = 0; t.a[:, -14:] = 0; t.a[:, 252:260] = 0
    return t.img()


def facade_closed_shutter():
    """F7: closed roller-shutter shopfront bay with glass side door."""
    t = Tile()
    t.stucco((0.84, 0.82, 0.75), 901, grain=0.035, blotch=0.04, streak=0.05)
    # fascia
    t.rect_noise(0, 28, S, 98, (0.12, 0.36, 0.40), 902, 0.06)
    t.rect(0, 28, S, 33, (0.86, 0.84, 0.74))
    t.rect(0, 93, S, 98, (0.86, 0.84, 0.74))
    t.rect(78, 48, 434, 58, (0.88, 0.86, 0.76))
    t.bevel_rect(0, 98, S, 126, (0.68, 0.70, 0.72), hi=1.08, lo=0.80, t=2)
    # corrugated metal shutter
    sx0, sx1, sy0, sy1 = 28, 396, 126, 474
    t.shadow(sx0 - 6, sy0, sx1 + 6, sy1, 0.28, 5)
    t.rect_grad(sx0, sy0, sx1, sy1, (0.52, 0.62, 0.68), (0.40, 0.50, 0.56))
    yy = np.arange(sy0, sy1, dtype=np.float32)[:, None]
    rib = 0.90 + 0.10 * np.sin(yy / 11.0 * 6.2831853)
    t.rgb[sy0:sy1, sx0:sx1, :] = np.clip(t.rgb[sy0:sy1, sx0:sx1, :] * rib[:, :, None], 0, 1)
    for y in range(sy0, sy1, 11):
        t.rgb[y:y + 2, sx0:sx1, :] *= 0.70
        t.rgb[y + 2:y + 4, sx0:sx1, :] *= 1.10
    # rust and dirt at bottom
    t.grime(sx0, sy1 - 110, sx1, sy1, amount=0.30, seed=903, down=False)
    t.rect_noise(sx0, sy0, sx1, sy0 + 16, (0.35, 0.42, 0.46), 904, 0.05)
    # side glass door
    dx0, dx1, dy0, dy1 = 410, 488, 150, 474
    t.shadow(dx0 - 5, dy0 - 5, dx1 + 5, dy1, 0.30, 4)
    t.frame(dx0, dy0, dx1, dy1, (0.22, 0.24, 0.26), t=10, hi=1.2, lo=0.74)
    t.glass(dx0 + 10, dy0 + 10, dx1 - 10, dy0 + 190, (0.50, 0.64, 0.72), (0.22, 0.32, 0.38), seed=905, alpha=230)
    t.bevel_rect(dx0 + 10, dy0 + 190, dx1 - 10, dy1 - 10, (0.32, 0.40, 0.44), hi=1.1, lo=0.8, t=2)
    t.rect(dx1 - 26, dy0 + 150, dx1 - 20, dy0 + 174, (0.74, 0.74, 0.72))  # handle
    # plinth
    t.rect_noise(0, 474, S, S, (0.62, 0.60, 0.56), 906, 0.06)
    for gx in range(0, S, 64):
        t.rgb[474:S, gx:gx + 2, :] *= 0.78
    t.grime(0, 474, S, 500, amount=0.22, seed=907, down=True)
    return t.img()


# ---------------------------------------------------------------- Khmer house facades (8..15)

def _planks(t, base, seed, plank_h=30):
    """Horizontal timber plank wall (Khmer wooden house)."""
    b = np.array(base, np.float32)
    n = noise(6, seed, 3) - 0.5
    t.rgb[:, :] = np.clip(b[None, None, :] * (1.0 + n[:, :, None] * 0.28), 0, 1)
    for y in range(0, S, plank_h):
        t.rgb[y:y + 3, :, :] *= 0.62
        t.rgb[y + 3:y + 5, :, :] *= 1.07
    rng = np.random.default_rng(seed + 5)
    for x in range(0, S, 96):
        j = x + int(rng.integers(0, 16))
        t.rgb[:, j:j + 2, :] *= 0.72


def facade_wood_house():
    """F8: Khmer wooden stilt house bay, teak planks, carved frieze, louvred shutters."""
    t = Tile()
    _planks(t, (0.52, 0.34, 0.19), 1001, 30)
    t.rect(0, 0, S, 14, (0.35, 0.22, 0.12))
    t.rect(0, S - 16, S, S, (0.33, 0.21, 0.12))
    t.bevel_rect(0, 20, S, 62, (0.40, 0.25, 0.14), hi=1.10, lo=0.78, t=2)
    for x in range(22, S - 24, 42):
        t.bevel_rect(x, 33, x + 24, 50, (0.82, 0.66, 0.32), hi=1.12, lo=0.80, t=1)
    for x0, x1 in ((0, 18), (S - 18, S)):
        t.bevel_rect(x0, 14, x1, S - 16, (0.86, 0.84, 0.78), hi=1.05, lo=0.82, t=2)
    for i, cx in enumerate((132, 380)):
        x0, x1, y0, y1 = cx - 86, cx + 86, 110, 340
        t.shadow(x0 - 6, y0 - 6, x1 + 8, y1 + 12, 0.34, 5)
        t.frame(x0, y0, x1, y1, (0.80, 0.78, 0.72), t=14)
        if i == 0:
            t.glass(x0 + 14, y0 + 14, x1 - 14, y1 - 14, (0.42, 0.55, 0.62), (0.12, 0.18, 0.22), seed=1011, alpha=225)
            t.curtain(x0 + 14, y0 + 14, x1 - 14, y0 + 86, base=(0.86, 0.82, 0.72), folds=5)
            t.bevel_rect(cx - 5, y0 + 14, cx + 5, y1 - 14, (0.78, 0.76, 0.70), t=1)
        else:
            t.louver(x0 + 14, y0 + 14, cx - 3, y1 - 14, (0.62, 0.40, 0.20), slat=12, gap=4, alpha=0)
            t.louver(cx + 3, y0 + 14, x1 - 14, y1 - 14, (0.60, 0.38, 0.19), slat=12, gap=4, alpha=0)
            t.bevel_rect(cx - 4, y0 + 16, cx + 4, y1 - 16, (0.46, 0.28, 0.14), t=1)
        t.bevel_rect(x0 - 10, y1, x1 + 10, y1 + 16, (0.86, 0.84, 0.78), hi=1.06, lo=0.82, t=2)
        t.grime(x0, y1 + 16, x1, min(S, y1 + 90), amount=0.26, seed=1012 + i, down=True)
    t.grime(0, 66, S, 220, amount=0.18, seed=1015, down=True)
    return t.img()


def facade_khmer_villa():
    """F9: Khmer villa bay, warm cream render, white pilasters, blue louvred shutters."""
    t = Tile()
    t.stucco((0.93, 0.88, 0.75), 1101, grain=0.03, blotch=0.04, streak=0.04)
    for x0, x1 in ((0, 26), (S - 26, S)):
        t.rect_noise(x0, 0, x1, S, (0.94, 0.93, 0.88), 1102 + x0, 0.03)
    t.shadow(26, 0, 36, S, 0.20, 5)
    t.shadow(S - 36, 0, S - 26, S, 0.20, 5)
    t.bevel_rect(0, 0, S, 30, (0.95, 0.94, 0.89), hi=1.05, lo=0.84, t=2)
    t.shadow(0, 30, S, 50, 0.30, 5)
    t.bevel_rect(0, 470, S, S, (0.82, 0.80, 0.74), hi=1.04, lo=0.84, t=2)
    t.shadow(0, 452, S, 470, 0.22, 4)
    for cx in (140, 372):
        x0, x1, y0, y1 = cx - 82, cx + 82, 86, 356
        t.shadow(x0 - 8, y0 - 8, x1 + 8, y1 + 12, 0.32, 5)
        t.frame(x0, y0, x1, y1, (0.94, 0.93, 0.88), t=16)
        t.bevel_rect(cx - 16, y0 - 14, cx + 16, y0 + 8, (0.95, 0.94, 0.89), t=2)
        t.louver(x0 + 16, y0 + 16, cx - 3, y1 - 16, (0.22, 0.33, 0.52), slat=13, gap=4, alpha=0)
        t.louver(cx + 3, y0 + 16, x1 - 16, y1 - 16, (0.21, 0.31, 0.50), slat=13, gap=4, alpha=0)
        t.bevel_rect(cx - 4, y0 + 16, cx + 4, y1 - 16, (0.16, 0.24, 0.40), t=1)
        t.bevel_rect(x0 - 10, y1 - 2, x1 + 10, y1 + 18, (0.95, 0.94, 0.90), hi=1.06, lo=0.82, t=2)
        t.grime(x0, y1 + 20, x1, min(S, y1 + 100), amount=0.22, seed=1110 + cx, down=True)
    t.grime(0, 40, S, 240, amount=0.14, seed=1115, down=True)
    return t.img()


def facade_tube_house():
    """F10: Khmer tube house (ផ្ទះល្វែង), grey render, sliding glass balcony door."""
    t = Tile()
    t.stucco((0.84, 0.85, 0.84), 1201, grain=0.02, blotch=0.03, streak=0.03)
    t.rect_noise(0, 0, S, 20, (0.28, 0.30, 0.32), 1202, 0.04)
    t.rect_noise(0, 484, S, S, (0.40, 0.41, 0.42), 1203, 0.04)
    x0, y0, x1, y1 = 36, 56, 328, 420
    t.shadow(x0 - 6, y0 - 6, x1 + 8, y1 + 10, 0.30, 5)
    t.frame(x0, y0, x1, y1, (0.20, 0.22, 0.25), t=14, hi=1.22, lo=0.72)
    t.glass(x0 + 14, y0 + 14, x0 + 140, y1 - 14, (0.40, 0.56, 0.70), (0.12, 0.22, 0.32), seed=1204, alpha=240)
    t.curtain(x0 + 14, y0 + 14, x0 + 140, y1 - 14, base=(0.82, 0.80, 0.74), folds=5)
    t.glass(x0 + 148, y0 + 14, x1 - 14, y1 - 14, (0.36, 0.52, 0.68), (0.11, 0.20, 0.30), seed=1205, alpha=240)
    t.bevel_rect(x0 + 140, y0 + 12, x0 + 148, y1 - 12, (0.20, 0.22, 0.25), t=1)
    t.rect_noise(x0, 330, x1, 338, (0.20, 0.22, 0.25), 1206, 0.04)
    for bx in range(x0 + 8, x1 - 4, 18):
        t.rect(bx, 338, bx + 3, 420, (0.24, 0.26, 0.29))
    t.rect_noise(x0, 416, x1, 424, (0.22, 0.24, 0.27), 1207, 0.04)
    sx0, sx1 = 372, 478
    t.shadow(sx0 - 6, y0 - 6, sx1 + 6, y1 + 10, 0.28, 5)
    t.frame(sx0, y0, sx1, y1, (0.20, 0.22, 0.25), t=12, hi=1.22, lo=0.72)
    t.glass(sx0 + 12, y0 + 12, sx1 - 12, y1 - 12, (0.40, 0.56, 0.70), (0.14, 0.24, 0.34), seed=1208, alpha=240)
    t.bevel_rect(x0 - 8, y1 + 2, x1 + 8, y1 + 18, (0.70, 0.70, 0.68), hi=1.05, lo=0.82, t=2)
    t.bevel_rect(sx0 - 6, y1 + 2, sx1 + 6, y1 + 16, (0.70, 0.70, 0.68), hi=1.05, lo=0.82, t=2)
    t.shadow(sx0, y1 + 24, sx1, y1 + 80, 0.24, 5)
    t.bevel_rect(sx0 + 6, y1 + 30, sx1 - 6, y1 + 78, (0.84, 0.85, 0.85), hi=1.06, lo=0.80, t=2)
    for yy in range(y1 + 38, y1 + 70, 6):
        t.rgb[yy:yy + 2, sx0 + 12:sx1 - 12, :] *= 0.62
    return t.img()


def facade_terracotta_villa():
    """F11: Khmer terracotta-orange villa bay with cream cornice and dark wood frames."""
    t = Tile()
    t.stucco((0.88, 0.55, 0.34), 1301, grain=0.035, blotch=0.05, streak=0.05)
    t.bevel_rect(0, 0, S, 30, (0.95, 0.93, 0.87), hi=1.05, lo=0.84, t=2)
    t.shadow(0, 30, S, 46, 0.28, 5)
    t.bevel_rect(0, 246, S, 262, (0.94, 0.92, 0.86), hi=1.04, lo=0.86, t=2)
    t.bevel_rect(0, 478, S, S, (0.80, 0.76, 0.68), hi=1.04, lo=0.84, t=2)
    for cx in (132, 380):
        x0, x1, y0, y1 = cx - 80, cx + 80, 92, 338
        t.shadow(x0 - 8, y0 - 8, x1 + 8, y1 + 12, 0.32, 5)
        t.frame(x0, y0, x1, y1, (0.24, 0.16, 0.11), t=14, hi=1.20, lo=0.74)
        t.glass(x0 + 14, y0 + 14, x1 - 14, y1 - 14, (0.44, 0.56, 0.64), (0.13, 0.19, 0.24), seed=1310 + cx, alpha=230)
        t.curtain(x0 + 14, y0 + 14, x1 - 14, y0 + 88, base=(0.86, 0.80, 0.70), folds=5)
        t.bevel_rect(cx - 5, y0 + 14, cx + 5, y1 - 14, (0.24, 0.16, 0.11), t=1)
        t.bevel_rect(x0 - 10, y1 - 2, x1 + 10, y1 + 16, (0.95, 0.93, 0.88), hi=1.06, lo=0.82, t=2)
        t.grime(x0, y1 + 18, x1, min(S, y1 + 90), amount=0.24, seed=1315 + cx, down=True)
    t.bevel_rect(238, 62, 274, 108, (0.94, 0.92, 0.86), hi=1.06, lo=0.82, t=2)
    t.rect(246, 72, 266, 98, (0.18, 0.26, 0.40))
    return t.img()


def facade_ochre_shophouse():
    """F12: Ochre heritage shophouse bay with three tall green louvred windows."""
    t = Tile()
    t.stucco((0.88, 0.68, 0.28), 1401, grain=0.035, blotch=0.05, streak=0.06)
    for x0, x1 in ((0, 18), (S - 18, S)):
        t.rect_noise(x0, 0, x1, S, (0.94, 0.92, 0.86), 1402 + x0, 0.03)
    t.bevel_rect(0, 0, S, 26, (0.94, 0.92, 0.86), hi=1.05, lo=0.82, t=2)
    t.shadow(0, 26, S, 44, 0.30, 5)
    t.bevel_rect(0, 480, S, S, (0.86, 0.84, 0.76), hi=1.04, lo=0.84, t=2)
    t.shadow(0, 462, S, 480, 0.20, 4)
    for cx in (96, 256, 416):
        x0, x1, y0, y1 = cx - 62, cx + 62, 84, 372
        t.shadow(x0 - 7, y0 - 7, x1 + 7, y1 + 10, 0.32, 5)
        t.frame(x0, y0, x1, y1, (0.93, 0.91, 0.85), t=14)
        t.louver(x0 + 14, y0 + 14, cx - 3, y1 - 14, (0.20, 0.40, 0.28), slat=13, gap=4, alpha=0)
        t.louver(cx + 3, y0 + 14, x1 - 14, y1 - 14, (0.19, 0.38, 0.27), slat=13, gap=4, alpha=0)
        t.bevel_rect(cx - 4, y0 + 14, cx + 4, y1 - 14, (0.15, 0.30, 0.22), t=1)
        t.bevel_rect(x0 - 8, y1 - 2, x1 + 8, y1 + 14, (0.94, 0.92, 0.86), hi=1.06, lo=0.82, t=2)
        t.grime(x0, y1 + 16, x1, min(S, y1 + 80), amount=0.24, seed=1420 + cx, down=True)
    return t.img()


def facade_green_wood_house():
    """F13: Sage-green painted Khmer wooden house with white trim and glass windows."""
    t = Tile()
    _planks(t, (0.36, 0.54, 0.42), 1501, 32)
    t.rect(0, 0, S, 14, (0.20, 0.32, 0.25))
    t.rect(0, S - 16, S, S, (0.18, 0.28, 0.22))
    t.bevel_rect(0, 22, S, 60, (0.88, 0.88, 0.82), hi=1.05, lo=0.82, t=2)
    for x0, x1 in ((0, 20), (S - 20, S)):
        t.bevel_rect(x0, 14, x1, S - 16, (0.90, 0.90, 0.85), hi=1.05, lo=0.84, t=2)
    for cx in (140, 372):
        x0, x1, y0, y1 = cx - 82, cx + 82, 108, 330
        t.shadow(x0 - 7, y0 - 7, x1 + 7, y1 + 12, 0.32, 5)
        t.frame(x0, y0, x1, y1, (0.90, 0.90, 0.85), t=15)
        t.glass(x0 + 15, y0 + 15, x1 - 15, y1 - 15, (0.44, 0.56, 0.62), (0.12, 0.18, 0.22), seed=1510 + cx, alpha=225)
        t.bevel_rect(cx - 5, y0 + 15, cx + 5, y1 - 15, (0.88, 0.88, 0.82), t=1)
        t.bevel_rect(x0 - 10, y1, x1 + 10, y1 + 16, (0.92, 0.92, 0.86), hi=1.06, lo=0.82, t=2)
        t.grime(x0, y1 + 18, x1, min(S, y1 + 80), amount=0.22, seed=1515 + cx, down=True)
    return t.img()


def facade_concrete_townhouse():
    """F14: Phnom Penh grey concrete townhouse, raw cement render, dark aluminium glazing."""
    t = Tile()
    t.stucco((0.69, 0.70, 0.69), 1601, grain=0.045, blotch=0.06, streak=0.07)
    for y in (200, 400):
        t.rgb[y:y + 2, :, :] *= 0.82
        t.rgb[y + 2:y + 4, :, :] *= 1.03
    t.rect_noise(0, 0, S, 16, (0.55, 0.56, 0.56), 1602, 0.05)
    t.rect_noise(0, 474, S, S, (0.48, 0.49, 0.49), 1603, 0.05)
    x0, y0, x1, y1 = 62, 84, 378, 340
    t.shadow(x0 - 6, y0 - 6, x1 + 8, y1 + 10, 0.30, 5)
    t.frame(x0, y0, x1, y1, (0.20, 0.22, 0.24), t=14, hi=1.22, lo=0.72)
    t.glass(x0 + 14, y0 + 14, x0 + 150, y1 - 14, (0.42, 0.56, 0.68), (0.13, 0.22, 0.30), seed=1604, alpha=240)
    t.glass(x0 + 158, y0 + 14, x1 - 14, y1 - 14, (0.38, 0.52, 0.64), (0.12, 0.20, 0.28), seed=1605, alpha=240)
    t.bevel_rect(x0 + 150, y0 + 12, x0 + 158, y1 - 12, (0.20, 0.22, 0.24), t=1)
    sx0, sx1 = 420, 490
    t.shadow(sx0 - 6, y0 - 6, sx1 + 6, y1 + 10, 0.28, 5)
    t.frame(sx0, y0, sx1, y1, (0.20, 0.22, 0.24), t=12, hi=1.22, lo=0.72)
    t.glass(sx0 + 12, y0 + 12, sx1 - 12, y1 - 12, (0.38, 0.52, 0.64), (0.12, 0.20, 0.28), seed=1606, alpha=240)
    t.bevel_rect(x0 - 8, y1 + 2, x1 + 8, y1 + 18, (0.58, 0.58, 0.57), hi=1.05, lo=0.82, t=2)
    t.bevel_rect(sx0 - 6, y1 + 2, sx1 + 6, y1 + 16, (0.58, 0.58, 0.57), hi=1.05, lo=0.82, t=2)
    t.grime(x0, y1 + 18, x1, min(S, y1 + 110), amount=0.26, seed=1607, down=True)
    return t.img()


def facade_blue_shophouse():
    """F15: Light-blue Khmer shophouse bay with white trim, louvred shutters and fascia."""
    t = Tile()
    t.stucco((0.56, 0.72, 0.84), 1701, grain=0.035, blotch=0.045, streak=0.05)
    t.bevel_rect(0, 0, S, 34, (0.94, 0.94, 0.90), hi=1.05, lo=0.84, t=2)
    t.shadow(0, 34, S, 50, 0.28, 5)
    t.bevel_rect(0, 474, S, S, (0.82, 0.82, 0.78), hi=1.04, lo=0.84, t=2)
    for x0, x1 in ((0, 18), (S - 18, S)):
        t.rect_noise(x0, 0, x1, S, (0.93, 0.93, 0.89), 1702 + x0, 0.03)
    for cx in (136, 376):
        x0, x1, y0, y1 = cx - 84, cx + 84, 96, 340
        t.shadow(x0 - 7, y0 - 7, x1 + 7, y1 + 12, 0.32, 5)
        t.frame(x0, y0, x1, y1, (0.94, 0.94, 0.90), t=14)
        t.louver(x0 + 14, y0 + 14, cx - 3, y1 - 14, (0.44, 0.28, 0.15), slat=12, gap=4, alpha=0)
        t.louver(cx + 3, y0 + 14, x1 - 14, y1 - 14, (0.42, 0.26, 0.14), slat=12, gap=4, alpha=0)
        t.bevel_rect(cx - 4, y0 + 14, cx + 4, y1 - 14, (0.34, 0.21, 0.12), t=1)
        t.bevel_rect(x0 - 10, y1 - 2, x1 + 10, y1 + 16, (0.95, 0.95, 0.91), hi=1.06, lo=0.82, t=2)
        t.grime(x0, y1 + 18, x1, min(S, y1 + 90), amount=0.24, seed=1710 + cx, down=True)
    t.rect_noise(70, 384, 442, 450, (0.14, 0.34, 0.58), 1720, 0.05)
    t.rect(70, 384, 442, 390, (0.90, 0.74, 0.30))
    t.rect(70, 444, 442, 450, (0.90, 0.74, 0.30))
    t.rect(120, 404, 200, 418, (0.92, 0.90, 0.82))
    t.rect(230, 400, 300, 422, (0.92, 0.90, 0.82))
    t.rect(330, 404, 392, 418, (0.92, 0.90, 0.82))
    return t.img()


def build(out_path):
    mats = [mat_concrete(), mat_trim(), mat_gold(), mat_stone(), mat_glass(), mat_metal(), mat_rooftile(), mat_zinc()]
    facades = [facade_shophouse(), facade_shopfront(), facade_blue_glass(), facade_heritage(),
               facade_modern(), facade_brick(), facade_teal_glass(), facade_closed_shutter(),
               facade_wood_house(), facade_khmer_villa(), facade_tube_house(), facade_terracotta_villa(),
               facade_ochre_shophouse(), facade_green_wood_house(), facade_concrete_townhouse(), facade_blue_shophouse()]
    # 3 rows: row 0 (top) materials 16..23, row 1 facades 8..15, row 2 (bottom) facades 0..7
    W, H = 8 * S, 3 * S
    atlas = np.zeros((H, W, 4), np.uint8)
    for i, tile in enumerate(mats):
        atlas[0:S, i * S:(i + 1) * S, :] = tile
    for i, tile in enumerate(facades[8:16]):
        atlas[S:2 * S, i * S:(i + 1) * S, :] = tile
    for i, tile in enumerate(facades[0:8]):
        atlas[2 * S:3 * S, i * S:(i + 1) * S, :] = tile
    with open(out_path, "wb") as f:
        f.write(b"PPTX0001")
        f.write(int(W).to_bytes(2, "little"))
        f.write(int(H).to_bytes(2, "little"))
        f.write(b"\x00\x00")
        f.write(atlas.tobytes())
    print("wrote", out_path, W, H, os.path.getsize(out_path))
    return atlas


if __name__ == "__main__":
    out = sys.argv[1] if len(sys.argv) > 1 else "app/src/main/assets/tex/facade_atlas.pptex"
    at = build(out)
    # contact sheet preview
    prev = Image.fromarray(at[:, :, :3])
    prev.save("/tmp/facade_atlas_preview.png")
    # per-tile previews
    os.makedirs("/tmp/facade_tiles", exist_ok=True)
    for t in range(24):
        r, c = divmod(t, 8)
        Image.fromarray(at[r * S:(r + 1) * S, c * S:(c + 1) * S, :3]).save(f"/tmp/facade_tiles/t{t}.png")
