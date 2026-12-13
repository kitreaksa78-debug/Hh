#!/usr/bin/env python3
"""Bake ESA Copernicus Sentinel-2 (L2A, 10 m) land cover into a ground texture for the game.

Runs at BUILD time (needs internet), writes two small assets that ship inside the APK, so the game
itself still works 100% offline:

    app/src/main/assets/tex/sentinel_landcover.png   RGB, 1024x1024 over the OSM map bounds
        R = vegetation   (NDVI, 0..1)
        G = built-up     (NDBI, 0..1, 0 on vegetation and water)
        B = brightness   (luma of the composite, 0..1)
    app/src/main/assets/tex/sentinel_landcover.json  bounds in game metres + scene list

The images are a cloud-free per-pixel MEDIAN of the best recent scenes (ESA scene classification
layer masks cloud, shadow, cirrus). Data comes from the open Sentinel-2 L2A COGs on AWS through the
Earth Search STAC API (no account needed).

Honest limits: 10 m pixels describe land cover (green, built-up, bare), not building outlines.
Buildings, roads and props stay exactly as in OSM; this only makes the ground between and around
them match the real city.

Usage:
    python3 tools/fetch_sentinel2.py             # real run (network)
    python3 tools/fetch_sentinel2.py --selftest  # offline math/orientation check with synthetic data
"""
import argparse
import json
import math
import re
import sys
import tempfile
import time
import urllib.request
import warnings
from datetime import date, timedelta
from pathlib import Path

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets"
OUT_PNG = ASSETS / "tex/sentinel_landcover.png"
OUT_JSON = ASSETS / "tex/sentinel_landcover.json"
PREVIEW_DIR = ROOT / "build_sentinel"

STAC_URL = "https://earth-search.aws.element84.com/v1/search"
COLLECTION = "sentinel-2-l2a"
TEX_W = TEX_H = 1024
PIX = 10.0                     # Sentinel-2 native metres per pixel for the bands used
MARGIN_M = 250.0               # read a little beyond the map so bilinear edges are valid
VALID_SCL = (2, 4, 5, 6, 7)    # dark, vegetation, bare, water, unclassified (clouds/shadow/cirrus excluded)
DRY_MONTHS = (11, 12, 1, 2, 3, 4)


# ----------------------------------------------------------------------------- projection ----
def read_projection():
    """Use exactly the same constants as tools/build_osm_map.py so the texture lines up with map.ppmap."""
    src = (ROOT / "tools/build_osm_map.py").read_text(encoding="utf-8")
    lat0 = float(re.search(r"^LAT0\s*=\s*([-\d.]+)", src, re.M).group(1))
    lon0 = float(re.search(r"^LON0\s*=\s*([-\d.]+)", src, re.M).group(1))
    m_lat = float(re.search(r"^M_PER_DEG_LAT\s*=\s*([\d.]+)", src, re.M).group(1))
    if "M_PER_DEG_LON = 111320.0 * math.cos(math.radians(LAT0))" not in src:
        raise RuntimeError("build_osm_map.py changed its longitude scale; update read_projection()")
    m_lon = 111320.0 * math.cos(math.radians(lat0))
    b = re.search(r"^BBOX_S, BBOX_W, BBOX_N, BBOX_E\s*=\s*([-\d.]+),\s*([-\d.]+),\s*([-\d.]+),\s*([-\d.]+)", src, re.M)
    s, w, n, e = (float(b.group(i)) for i in range(1, 5))
    return dict(lat0=lat0, lon0=lon0, m_lat=m_lat, m_lon=m_lon, S=s, W=w, N=n, E=e)


def game_bounds(p):
    """World metres of the OSM bbox: x = (lon-LON0)*m_lon, z = (LAT0-lat)*m_lat (z grows to the south)."""
    min_x = (p["W"] - p["lon0"]) * p["m_lon"]
    max_x = (p["E"] - p["lon0"]) * p["m_lon"]
    min_z = (p["lat0"] - p["N"]) * p["m_lat"]
    max_z = (p["lat0"] - p["S"]) * p["m_lat"]
    return min_x, max_x, min_z, max_z


def utm_epsg(lon):
    return 32600 + int((lon + 180.0) // 6.0) + 1      # northern hemisphere


class Utm:
    """lon/lat -> UTM metres (pyproj)."""

    def __init__(self, epsg):
        from pyproj import Transformer
        self.epsg = epsg
        self._t = Transformer.from_crs("EPSG:4326", f"EPSG:{epsg}", always_xy=True)

    def forward(self, lon, lat):
        return self._t.transform(lon, lat)


# --------------------------------------------------------------------------- math helpers ----
def bilinear(img, fx, fy):
    """Sample img (H,W,C) at pixel-centre coordinates fx (cols) / fy (rows)."""
    h, w = img.shape[:2]
    x0 = np.floor(fx).astype(np.int64)
    y0 = np.floor(fy).astype(np.int64)
    tx = (fx - x0)[..., None].astype(np.float32)
    ty = (fy - y0)[..., None].astype(np.float32)
    x0c, x1c = np.clip(x0, 0, w - 1), np.clip(x0 + 1, 0, w - 1)
    y0c, y1c = np.clip(y0, 0, h - 1), np.clip(y0 + 1, 0, h - 1)
    return (img[y0c, x0c] * (1 - tx) * (1 - ty) + img[y0c, x1c] * tx * (1 - ty) +
            img[y1c, x0c] * (1 - tx) * ty + img[y1c, x1c] * tx * ty)


def plan_utm_grid(tf, p, min_x, max_x, min_z, max_z):
    """North-up 10 m UTM grid covering the map bounds plus a margin. Returns (x0, y1, width, height)."""
    corners = []
    for x, z in ((min_x, min_z), (max_x, min_z), (min_x, max_z), (max_x, max_z)):
        lon = p["lon0"] + x / p["m_lon"]
        lat = p["lat0"] - z / p["m_lat"]
        corners.append(tf.forward(lon, lat))
    es = [c[0] for c in corners]
    ns = [c[1] for c in corners]
    x0 = math.floor((min(es) - MARGIN_M) / PIX) * PIX
    x1 = math.ceil((max(es) + MARGIN_M) / PIX) * PIX
    y0 = math.floor((min(ns) - MARGIN_M) / PIX) * PIX
    y1 = math.ceil((max(ns) + MARGIN_M) / PIX) * PIX
    return x0, y1, int(round((x1 - x0) / PIX)), int(round((y1 - y0) / PIX))


def compute_indices(red, green, blue, nir, swir):
    """Reflectance (0..1) -> (veg, built, lum) float arrays in 0..1."""
    eps = 1e-6
    ndvi = (nir - red) / (nir + red + eps)
    ndbi = (swir - nir) / (swir + nir + eps)
    mndwi = (green - swir) / (green + swir + eps)
    water = mndwi > 0.05
    veg = np.clip((ndvi - 0.20) / 0.50, 0.0, 1.0)
    built = np.clip((ndbi + 0.10) / 0.30, 0.0, 1.0) * (1.0 - veg)
    veg = np.where(water, 0.0, veg)
    built = np.where(water, 0.0, built)
    lum = np.clip((0.2126 * red + 0.7152 * green + 0.0722 * blue) / 0.30, 0.0, 1.0)
    return veg.astype(np.float32), built.astype(np.float32), lum.astype(np.float32)


def to_game_texture(tf, p, bounds, grid, layers):
    """Resample UTM layers (H,W,C float) into the game-space texture (rows = z north->south)."""
    min_x, max_x, min_z, max_z = bounds
    x0, y1, _, _ = grid
    xs = min_x + (np.arange(TEX_W) + 0.5) / TEX_W * (max_x - min_x)
    zs = min_z + (np.arange(TEX_H) + 0.5) / TEX_H * (max_z - min_z)
    gx, gz = np.meshgrid(xs, zs)
    lon = p["lon0"] + gx / p["m_lon"]
    lat = p["lat0"] - gz / p["m_lat"]
    e, n = tf.forward(lon, lat)
    fx = (np.asarray(e) - x0) / PIX - 0.5
    fy = (y1 - np.asarray(n)) / PIX - 0.5
    return bilinear(layers, fx, fy)


def write_outputs(tex, scenes, bounds, out_png, out_json, stats_note=""):
    min_x, max_x, min_z, max_z = bounds
    rgb = np.clip(np.rint(tex * 255.0), 0, 255).astype(np.uint8)
    out_png.parent.mkdir(parents=True, exist_ok=True)
    Image.fromarray(rgb, "RGB").save(out_png, optimize=True)
    meta = {
        "minX": round(min_x, 2), "maxX": round(max_x, 2), "minZ": round(min_z, 2), "maxZ": round(max_z, 2),
        "width": TEX_W, "height": TEX_H,
        "channels": "R=vegetation(NDVI) G=built-up(NDBI) B=brightness",
        "source": "Contains modified Copernicus Sentinel-2 L2A data (ESA), 10 m, per-pixel median composite",
        "generated": date.today().isoformat(),
        "scenes": scenes,
        "note": stats_note,
    }
    out_json.write_text(json.dumps(meta, indent=2), encoding="utf-8")


# -------------------------------------------------------------------------------- network ----
def stac_search(bbox, start, end, retries=5):
    body = json.dumps({
        "collections": [COLLECTION],
        "bbox": bbox,
        "datetime": f"{start}T00:00:00Z/{end}T23:59:59Z",
        "limit": 100,
    }).encode()
    last = None
    for i in range(retries):
        try:
            req = urllib.request.Request(STAC_URL, data=body, headers={"Content-Type": "application/json"})
            with urllib.request.urlopen(req, timeout=90) as r:
                return json.load(r).get("features", [])
        except Exception as ex:  # noqa: BLE001
            last = ex
            print(f"STAC search attempt {i + 1}/{retries} failed: {ex}")
            time.sleep(3 * (i + 1))
    raise RuntimeError(f"STAC search failed: {last}")


def pick_items(features, max_scenes, max_cloud):
    good = [f for f in features if f.get("properties", {}).get("eo:cloud_cover", 100.0) <= max_cloud]
    good.sort(key=lambda f: f["properties"].get("eo:cloud_cover", 100.0))

    def month(f):
        return int(f["properties"]["datetime"][5:7])

    dry = [f for f in good if month(f) in DRY_MONTHS]
    chosen = dry[:max_scenes]
    if len(chosen) < 3:                                  # not enough dry-season scenes: use any month
        chosen = (chosen + [f for f in good if f not in chosen])[:max_scenes]
    return chosen


def scale_offset(item, key):
    """Reflectance = DN * scale + offset. Prefer what the STAC asset declares, else processing-baseline rule."""
    try:
        rb = item["assets"][key]["raster:bands"][0]
        if "scale" in rb:
            return float(rb["scale"]), float(rb.get("offset", 0.0))
    except (KeyError, IndexError, TypeError):
        pass
    base = str(item.get("properties", {}).get("s2:processing_baseline", "04.00"))
    try:
        major = int(base.split(".")[0])
    except ValueError:
        major = 4
    return 0.0001, (-0.1 if major >= 4 else 0.0)


def read_on_grid(href, grid, epsg, nearest=False):
    import rasterio
    from rasterio.enums import Resampling
    from rasterio.transform import from_origin
    from rasterio.vrt import WarpedVRT
    x0, y1, w, h = grid
    tr = from_origin(x0, y1, PIX, PIX)
    rs = Resampling.nearest if nearest else Resampling.bilinear
    with rasterio.open(href) as src, WarpedVRT(src, crs=f"EPSG:{epsg}", transform=tr, width=w, height=h,
                                               resampling=rs, src_nodata=0, nodata=0) as vrt:
        return vrt.read(1)


def composite(items, grid, epsg):
    bands = {"red": [], "green": [], "blue": [], "nir": [], "swir16": []}
    used = []
    import rasterio
    env = rasterio.Env(GDAL_DISABLE_READDIR_ON_OPEN="EMPTY_DIR", CPL_VSIL_CURL_ALLOWED_EXTENSIONS=".tif",
                       GDAL_HTTP_MAX_RETRY="5", GDAL_HTTP_RETRY_DELAY="2", AWS_NO_SIGN_REQUEST="YES")
    with env:
        for it in items:
            try:
                scl = read_on_grid(it["assets"]["scl"]["href"], grid, epsg, nearest=True)
                valid = np.isin(scl, VALID_SCL)
                layer = {}
                for key in bands:
                    dn = read_on_grid(it["assets"][key]["href"], grid, epsg).astype(np.float32)
                    sc, off = scale_offset(it, key)
                    refl = np.clip(dn * sc + off, 0.0, 1.0)
                    refl[(dn == 0) | ~valid] = np.nan
                    layer[key] = refl
                for key in bands:
                    bands[key].append(layer[key])
                used.append({"id": it["id"], "datetime": it["properties"]["datetime"],
                             "cloud": it["properties"].get("eo:cloud_cover")})
                print(f"  + {it['id']}  cloud {it['properties'].get('eo:cloud_cover')}%")
            except Exception as ex:  # noqa: BLE001
                print(f"  - skipped {it.get('id')}: {ex}")
    if len(used) < 2:
        raise RuntimeError(f"only {len(used)} usable scene(s); need at least 2 for a cloud-free median")
    out = {}
    with warnings.catch_warnings():
        warnings.simplefilter("ignore", category=RuntimeWarning)
        for key, stack in bands.items():
            out[key] = np.nanmedian(np.stack(stack, axis=0), axis=0)
    return out, used


def fill_nan(arr):
    bad = np.isnan(arr)
    if bad.any():
        arr = arr.copy()
        arr[bad] = np.nanmedian(arr)
    return arr, float(bad.mean())


def print_stats(veg, built, lum):
    for name, a in (("vegetation", veg), ("built-up", built), ("brightness", lum)):
        q = np.percentile(a, [5, 25, 50, 75, 95])
        print(f"  {name:11s} p5/25/50/75/95 = " + " ".join(f"{v:.2f}" for v in q))


# ------------------------------------------------------------------------------------ run ----
def run(args):
    p = read_projection()
    bounds = game_bounds(p)
    epsg = utm_epsg(p["lon0"])
    tf = Utm(epsg)
    grid = plan_utm_grid(tf, p, *bounds)
    print(f"Map bounds (game m): x {bounds[0]:.0f}..{bounds[1]:.0f}, z {bounds[2]:.0f}..{bounds[3]:.0f}; "
          f"UTM EPSG:{epsg} grid {grid[2]}x{grid[3]} px @ {PIX:.0f} m")
    end = date.today()
    start = end - timedelta(days=args.days)
    feats = stac_search([p["W"], p["S"], p["E"], p["N"]], start.isoformat(), end.isoformat())
    print(f"STAC returned {len(feats)} scenes between {start} and {end}")
    items = pick_items(feats, args.max_scenes, args.cloud)
    if not items:
        raise RuntimeError("no scenes under the cloud limit; raise --cloud or --days")
    comp, used = composite(items, grid, epsg)
    chans = {}
    invalid = 0.0
    for key, arr in comp.items():
        chans[key], frac = fill_nan(arr)
        invalid = max(invalid, frac)
    if invalid > 0.05:
        print(f"WARNING: {invalid * 100:.1f}% of pixels had no clear observation (filled with the median)")
    veg, built, lum = compute_indices(chans["red"], chans["green"], chans["blue"], chans["nir"], chans["swir16"])
    print_stats(veg, built, lum)
    tex = to_game_texture(tf, p, bounds, grid, np.dstack([veg, built, lum]))
    write_outputs(tex, used, bounds, OUT_PNG, OUT_JSON, f"{invalid * 100:.1f}% filled pixels")
    PREVIEW_DIR.mkdir(exist_ok=True)
    rgb = np.dstack([chans["red"], chans["green"], chans["blue"]])
    tc = np.clip(to_game_texture(tf, p, bounds, grid, rgb) / 0.3558, 0, 1)
    Image.fromarray((tc * 255).astype(np.uint8), "RGB").save(PREVIEW_DIR / "sentinel_true_color_in_game_space.jpg", quality=90)
    print(f"Wrote {OUT_PNG.relative_to(ROOT)} and {OUT_JSON.relative_to(ROOT)}")


# -------------------------------------------------------------------------------- selftest ----
class _FakeUtm:
    """Local linear stand-in for UTM so orientation can be checked without pyproj or network."""
    epsg = 32648

    def forward(self, lon, lat):
        return 500000.0 + (np.asarray(lon) - 104.9282) * 108900.0, 1278000.0 + (np.asarray(lat) - 11.5564) * 110574.0


def selftest():
    p = read_projection()
    bounds = game_bounds(p)
    tf = _FakeUtm()
    grid = plan_utm_grid(tf, p, *bounds)
    x0, y1, w, h = grid
    # synthetic scene: vegetation grows toward the EAST, built-up grows toward the NORTH
    cols = np.arange(w, dtype=np.float32)[None, :].repeat(h, 0) / w
    rows = np.arange(h, dtype=np.float32)[:, None].repeat(w, 1) / h        # row 0 = north
    red = np.full((h, w), 0.10, np.float32)
    nir = 0.10 + 0.40 * cols                                               # NDVI up with easting
    green = np.full((h, w), 0.09, np.float32)
    blue = np.full((h, w), 0.06, np.float32)
    swir = nir * (1.0 + 0.45 * (1.0 - rows)) - 0.0                         # NDBI up toward north (row 0)
    veg, built, lum = compute_indices(red, green, blue, nir, swir)
    tex = to_game_texture(tf, p, bounds, grid, np.dstack([veg, built, lum]))
    left, right = tex[:, :100, 0].mean(), tex[:, -100:, 0].mean()
    top, bottom = tex[:100, :, 1].mean(), tex[-100:, :, 1].mean()
    assert right > left + 0.05, f"vegetation should grow west->east in the texture ({left:.3f} -> {right:.3f})"
    assert top > bottom + 0.05, f"built-up should be stronger at the top (north) ({top:.3f} vs {bottom:.3f})"
    with tempfile.TemporaryDirectory() as d:
        write_outputs(tex, [{"id": "synthetic"}], bounds, Path(d) / "a.png", Path(d) / "a.json")
        im = Image.open(Path(d) / "a.png")
        assert im.size == (TEX_W, TEX_H) and im.mode == "RGB"
        meta = json.loads((Path(d) / "a.json").read_text())
        assert meta["maxX"] > meta["minX"] and meta["maxZ"] > meta["minZ"]
    print(f"selftest OK: bounds x {bounds[0]:.0f}..{bounds[1]:.0f} z {bounds[2]:.0f}..{bounds[3]:.0f}, "
          f"veg {left:.2f}->{right:.2f} (W->E), built {top:.2f}/{bottom:.2f} (N/S)")
    return 0


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--selftest", action="store_true", help="offline orientation/math check (no network)")
    ap.add_argument("--days", type=int, default=450, help="look back this many days (default 450)")
    ap.add_argument("--max-scenes", type=int, default=8)
    ap.add_argument("--cloud", type=float, default=30.0, help="max scene cloud cover %% (default 30)")
    args = ap.parse_args()
    if args.selftest:
        return selftest()
    try:
        run(args)
        return 0
    except Exception as ex:  # noqa: BLE001
        print(f"Sentinel-2 bake failed: {ex}")
        print("The game still builds and runs; it just keeps the procedural ground.")
        return 1


if __name__ == "__main__":
    sys.exit(main())
