#!/usr/bin/env python3
"""Build app/src/main/assets/tex/landmark_atlas.png (1024x1024, 4x4 grid of 256px tiles).

Tiles 1,2,3,5,6 come from real Phnom Penh photos on Wikimedia Commons (see
app/src/main/assets/CREDITS.txt); the rest are cropped from the CC0 PBR atlas
already shipped in assets/tex. The atlas is committed, so CI does not need to
run this script. To rebuild: put the source JPGs (throne.jpg, hor.jpg, museum.jpg,
central.jpg, silver.jpg, 1920px Wikimedia thumbs) in a folder and run

    python3 tools/build_landmark_atlas.py <source-dir> [--out path]
"""
import os
import sys
from PIL import Image, ImageEnhance, ImageFilter

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TEX = os.path.join(ROOT, "app", "src", "main", "assets", "tex")
TILE = 256
GRID = 4

# tile index -> source. crop = (x0, y0, x1, y1) as fractions of the source image.
PHOTO_TILES = {
    1: ("throne.jpg", (0.545, 0.555, 0.645, 0.697)),     # Royal Palace golden roof tiles
    2: ("hor.jpg", (0.530, 0.440, 0.630, 0.588)),        # Royal Palace carved gold gable
    3: ("museum.jpg", (0.135, 0.495, 0.222, 0.600)),     # National Museum red roof tiles
    5: ("museum.jpg", (0.440, 0.400, 0.515, 0.502)),     # National Museum carved sandstone gable
    6: ("central.jpg", (0.443, 0.190, 0.625, 0.385)),    # Central Market art-deco facade
}


def photo_tile(src_dir, name, rel):
    im = Image.open(os.path.join(src_dir, name)).convert("RGB")
    w, h = im.size
    box = (int(rel[0] * w), int(rel[1] * h), int(rel[2] * w), int(rel[3] * h))
    c = im.crop(box).resize((TILE, TILE), Image.LANCZOS)
    c = c.filter(ImageFilter.UnsharpMask(radius=1.2, percent=60, threshold=2))
    return c


def sheet_tile(sheet, col, row, scale=1.0):
    s = sheet.size[0] // 2
    c = sheet.crop((col * s, row * s, (col + 1) * s, (row + 1) * s)).convert("RGB")
    c = c.resize((TILE, TILE), Image.LANCZOS)
    if scale != 1.0:
        c = ImageEnhance.Brightness(c).enhance(scale)
    return c


def main():
    args = [a for a in sys.argv[1:]]
    out = os.path.join(TEX, "landmark_atlas.png")
    if "--out" in args:
        i = args.index("--out")
        out = args[i + 1]
        del args[i:i + 2]
    src_dir = args[0] if args else os.path.join(ROOT, "tools", "landmark_src")

    pbr = Image.open(os.path.join(TEX, "pbr_building_atlas.png"))
    glass = Image.open(os.path.join(TEX, "glass_facade_albedo.png")).convert("RGB")
    foliage = Image.open(os.path.join(TEX, "foliage_albedo.png")).convert("RGB")

    tiles = {}
    tiles[0] = sheet_tile(pbr, 0, 0, 1.08)        # neutral bright plaster (fallback tint base)
    tiles[4] = sheet_tile(pbr, 1, 1, 1.12)        # neutral sandstone/ashlar blocks
    tiles[8] = glass.resize((TILE, TILE), Image.LANCZOS)   # glass curtain wall
    tiles[9] = foliage.resize((TILE, TILE), Image.LANCZOS) # foliage
    for idx, (name, rel) in PHOTO_TILES.items():
        tiles[idx] = photo_tile(src_dir, name, rel)
    for idx in range(GRID * GRID):
        if idx not in tiles:
            tiles[idx] = tiles[0].copy()

    atlas = Image.new("RGB", (TILE * GRID, TILE * GRID))
    for idx, t in tiles.items():
        atlas.paste(t, ((idx % GRID) * TILE, (idx // GRID) * TILE))
    atlas.save(out, optimize=True)
    print("wrote", out, os.path.getsize(out), "bytes")


if __name__ == "__main__":
    main()
