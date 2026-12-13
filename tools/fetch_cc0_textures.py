#!/usr/bin/env python3
"""
Fetch free CC0 1K PBR textures from AmbientCG (asphalt, grass, concrete/stone,
plus plaster, brick, and terracotta roof tiles for pbr_building_atlas.png)
to upgrade app/src/main/assets/tex/ for photorealistic ground, road, and building rendering.
Falls back cleanly to existing bundled PNGs if any download fails.
"""
import io
import json
import socket
import sys
import zipfile
from pathlib import Path
from urllib.request import Request, urlopen

_orig_getaddrinfo = socket.getaddrinfo


def _ipv4_getaddrinfo(host, port, family=0, type=0, proto=0, flags=0):
    return _orig_getaddrinfo(host, port, socket.AF_INET, type, proto, flags)


socket.getaddrinfo = _ipv4_getaddrinfo

ROOT = Path(__file__).resolve().parents[1]
TEX_DIR = ROOT / "app/src/main/assets/tex"
UA = "Hh-Android-TextureBuilder/1.0 (+GitHub Actions)"


def download_bytes(url, timeout=45):
    req = Request(url, headers={"User-Agent": UA, "Accept": "*/*"})
    with urlopen(req, timeout=timeout) as r:
        return r.read()


def fetch_ambientcg_zip(asset_id):
    api_url = f"https://ambientcg.com/api/v2/full_json?id={asset_id}&include=downloadData"
    meta = json.loads(download_bytes(api_url, timeout=30).decode("utf-8"))
    found = meta.get("foundAssets") or []
    if not found:
        return None
    dl_folders = found[0].get("downloadFolders", {}).get("default", {}).get("downloadFiletypeCategories", {})
    zip_cats = dl_folders.get("zip", {}).get("downloads", [])
    chosen_url = None
    for d in zip_cats:
        attr = str(d.get("attribute") or "")
        if "1K-PNG" in attr:
            chosen_url = d.get("downloadLink")
            break
    if not chosen_url:
        for d in zip_cats:
            if "1K-JPG" in str(d.get("attribute") or ""):
                chosen_url = d.get("downloadLink")
                break
    if not chosen_url:
        return None
    print(f"Downloading AmbientCG CC0 PBR pack {asset_id}: {chosen_url}")
    return download_bytes(chosen_url, timeout=60)


def extract_pil_image(zip_bytes, keywords, max_dim=512):
    from PIL import Image
    with zipfile.ZipFile(io.BytesIO(zip_bytes)) as zf:
        target = None
        for name in zf.namelist():
            nl = name.lower()
            if nl.endswith((".png", ".jpg", ".jpeg")) and any(k in nl for k in keywords):
                target = name
                break
        if not target:
            return None
        raw = zf.read(target)
    im = Image.open(io.BytesIO(raw)).convert("RGB")
    if im.width != max_dim or im.height != max_dim:
        im = im.resize((max_dim, max_dim), Image.Resampling.LANCZOS)
    return im


def extract_map(zip_bytes, keywords, out_path, max_dim=512):
    try:
        im = extract_pil_image(zip_bytes, keywords, max_dim=max_dim)
        if im is None:
            return False
        im.save(out_path, format="PNG", optimize=True)
        print(f"Updated {out_path.name} ({im.width}x{im.height}, {out_path.stat().st_size:,} bytes)")
        return True
    except ImportError:
        with zipfile.ZipFile(io.BytesIO(zip_bytes)) as zf:
            for name in zf.namelist():
                nl = name.lower()
                if nl.endswith(".png") and any(k in nl for k in keywords):
                    raw = zf.read(name)
                    out_path.write_bytes(raw)
                    print(f"Updated {out_path.name} ({len(raw):,} bytes)")
                    return True
        return False


def fetch_first_available_image(asset_ids, keywords, size=512):
    for aid in asset_ids:
        try:
            zb = fetch_ambientcg_zip(aid)
            if not zb:
                continue
            im = extract_pil_image(zb, keywords, max_dim=size)
            if im is not None:
                return im
        except Exception as exc:
            print(f"AmbientCG {aid} fallback skipped: {exc}", file=sys.stderr)
    return None


def main():
    TEX_DIR.mkdir(parents=True, exist_ok=True)
    jobs = [
        ("Asphalt012", [
            (["color"], TEX_DIR / "asphalt_albedo.png"),
            (["normalgl", "normaldx", "normal"], TEX_DIR / "asphalt_normal.png"),
        ]),
        ("Grass004", [
            (["color"], TEX_DIR / "grass_albedo.png"),
        ]),
        ("Concrete034", [
            (["color"], TEX_DIR / "monument_stone_albedo.png"),
        ]),
    ]
    for asset_id, mappings in jobs:
        try:
            zbytes = fetch_ambientcg_zip(asset_id)
            if not zbytes:
                print(f"Skipped {asset_id}: no 1K download found", file=sys.stderr)
                continue
            for kws, out_p in mappings:
                try:
                    extract_map(zbytes, kws, out_p, max_dim=512)
                except Exception as exc:
                    print(f"Extract {asset_id} -> {out_p.name} skipped: {exc}", file=sys.stderr)
        except Exception as exc:
            print(f"AmbientCG {asset_id} skipped: {exc}", file=sys.stderr)

    # Build 2x2 1024x1024 PBR Building Material Atlas (Plaster, Brick, Concrete, Roof Tiles)
    try:
        from PIL import Image
        quad = 512
        atlas_path = TEX_DIR / "pbr_building_atlas.png"
        if atlas_path.exists():
            atlas = Image.open(atlas_path).convert("RGB").resize((quad * 2, quad * 2), Image.Resampling.LANCZOS)
        else:
            atlas = Image.new("RGB", (quad * 2, quad * 2), (210, 205, 198))

        plaster_im = fetch_first_available_image(["Plaster001", "Plaster003", "Plaster002"], ["color"], size=quad)
        brick_im = fetch_first_available_image(["Bricks075", "Bricks059", "Bricks036"], ["color"], size=quad)
        concrete_path = TEX_DIR / "monument_stone_albedo.png"
        concrete_im = Image.open(concrete_path).convert("RGB").resize((quad, quad), Image.Resampling.LANCZOS) if concrete_path.exists() else None
        roof_im = fetch_first_available_image(["RoofingTiles010", "RoofingTiles003", "RoofingTiles002"], ["color"], size=quad)

        if plaster_im is not None:
            atlas.paste(plaster_im, (0, 0))
        if brick_im is not None:
            atlas.paste(brick_im, (quad, 0))
        if concrete_im is not None:
            atlas.paste(concrete_im, (0, quad))
        if roof_im is not None:
            atlas.paste(roof_im, (quad, quad))

        atlas.save(atlas_path, format="PNG", optimize=True)
        print(f"Built {atlas_path.name} ({atlas.width}x{atlas.height}, {atlas_path.stat().st_size:,} bytes)")
    except Exception as exc:
        print(f"Building PBR atlas skipped: {exc}", file=sys.stderr)

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
