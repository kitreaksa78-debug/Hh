#!/usr/bin/env python3
"""
Enriches app/src/main/assets/map.ppmap with real-world Phnom Penh building
heights and floor levels from OpenStreetMap Overpass API during GitHub Actions.
If offline or Overpass is rate-limited, exits cleanly leaving map.ppmap intact.
"""

import argparse
import json
import math
import os
import re
import struct
import sys
import urllib.parse
import urllib.request

import socket
OVERPASS_URLS = [
    "https://overpass-api.de/api/interpreter",
    "https://lz4.overpass-api.de/api/interpreter",
    "https://overpass.kumi.systems/api/interpreter",
]
# Prefer IPv4 on GitHub Actions runners where IPv6 routes may be unreachable
_orig_getaddrinfo = socket.getaddrinfo
def _ipv4_getaddrinfo(*args, **kwargs):
    res = _orig_getaddrinfo(*args, **kwargs)
    v4 = [r for r in res if r[0] == socket.AF_INET]
    return v4 if v4 else res
socket.getaddrinfo = _ipv4_getaddrinfo
USER_AGENT = "PhnomPenhDrive-Builder/1.0 (+https://github.com/kitreaksa78-debug/Hh)"


def parse_height(val: str):
    if not val:
        return None
    m = re.search(r"([0-9]+(?:\.[0-9]+)?)", str(val))
    if not m:
        return None
    h = float(m.group(1))
    if 2.0 <= h <= 400.0:
        return h
    return None


def classify_kind(tags: dict) -> int:
    b = str(tags.get("building", "")).lower()
    am = str(tags.get("amenity", "")).lower()
    hist = str(tags.get("historic", "")).lower()
    rel = str(tags.get("religion", "")).lower()
    tour = str(tags.get("tourism", "")).lower()
    if rel == "buddhist" or b in ("temple", "pagoda", "shrine", "church", "mosque", "cathedral") or am == "place_of_worship":
        return 6  # TEMPLE
    if b in ("government", "civic", "public", "palace") or am in ("townhall", "courthouse", "embassy", "police", "post_office") or hist in ("palace", "monument", "memorial"):
        return 8  # GOVERNMENT
    if b in ("school", "university", "college", "kindergarten") or am in ("school", "university", "college", "hospital"):
        return 5  # SCHOOL
    if b == "hotel" or tour == "hotel":
        return 4  # HOTEL
    if b in ("apartments", "dormitory", "condominium"):
        return 3  # APARTMENT
    if am == "marketplace" or b == "market":
        return 7  # MARKET
    if b in ("retail", "shop", "commercial", "supermarket", "kiosk") or tags.get("shop"):
        return 2  # SHOP
    if b in ("industrial", "warehouse", "factory", "manufacture", "hangar"):
        return 9  # INDUSTRIAL
    if b in ("house", "residential", "detached", "semidetached_house", "terrace", "bungalow"):
        return 1  # RESIDENTIAL
    return 0


def parse_levels(val: str):
    if not val:
        return None
    m = re.search(r"([0-9]+)", str(val))
    if not m:
        return None
    lv = int(m.group(1))
    if 1 <= lv <= 100:
        return lv
    return None


def fetch_osm_heights(min_lat: float, min_lon: float, max_lat: float, max_lon: float):
    bbox = f"{min_lat:.4f},{min_lon:.4f},{max_lat:.4f},{max_lon:.4f}"
    query = (
        f"[out:json][timeout:25];"
        f"("
        f'way["building"]["height"]({bbox});'
        f'way["building"]["building:levels"]({bbox});'
        f'way["building:part"]["height"]({bbox});'
        f'way["building:part"]["building:levels"]({bbox});'
        f");"
        f"out center tags;"
    )
    data = urllib.parse.urlencode({"data": query}).encode("utf-8")
    last_exc = None
    for ov_url in OVERPASS_URLS:
        try:
            req = urllib.request.Request(ov_url, data=data, headers={"User-Agent": USER_AGENT})
            with urllib.request.urlopen(req, timeout=25) as resp:
                return json.loads(resp.read().decode("utf-8")).get("elements", [])
        except Exception as exc:
            last_exc = exc
    raise last_exc


def enrich_map(ppmap_path: str, local_json: str = ""):
    with open(ppmap_path, "rb") as f:
        buf = bytearray(f.read())

    if len(buf) < 76 or buf[:8] != b"PPMAP001":
        raise ValueError("Invalid PPMAP001 file")

    # Header layout matching MapData.kt:
    # 8s magic, I version, I flags, I namesBytes, d lat0, d lon0, 4f bounds, 6I counts = 76 bytes
    version, flags, names_bytes = struct.unpack_from("<III", buf, 8)
    if version != 1:
        raise ValueError(f"Unsupported map version {version}")
    lat0, lon0 = struct.unpack_from("<dd", buf, 20)
    min_x, max_x, min_z, max_z = struct.unpack_from("<ffff", buf, 36)
    n_roads, n_road_pts, n_buildings, n_build_pts, n_waters, n_water_pts = struct.unpack_from("<6I", buf, 52)

    off = 76 + names_bytes
    off += n_roads * 16
    off += n_road_pts * 8
    bldg_table_off = off
    off += n_buildings * 20
    bldg_pts_off = off

    # Compute building centroids
    centroids = []
    grid = {}
    cell_sz = 30.0
    for i in range(n_buildings):
        boff = bldg_table_off + i * 20
        name_off, kind, tile, levels, height, first_pt, pt_count = struct.unpack_from("<IBBHfII", buf, boff)
        sx = sz = 0.0
        for p in range(pt_count):
            px, pz = struct.unpack_from("<ff", buf, bldg_pts_off + (first_pt + p) * 8)
            sx += px
            sz += pz
        cx = sx / max(1, pt_count)
        cz = sz / max(1, pt_count)
        centroids.append((cx, cz))
        gx, gz = int(math.floor(cx / cell_sz)), int(math.floor(cz / cell_sz))
        grid.setdefault((gx, gz), []).append(i)

    m_per_deg_lat = 110574.0
    m_per_deg_lon = 111320.0 * math.cos(lat0 * math.pi / 180.0)
    min_lat = lat0 - (max_z / m_per_deg_lat)
    max_lat = lat0 - (min_z / m_per_deg_lat)
    min_lon = lon0 + (min_x / m_per_deg_lon)
    max_lon = lon0 + (max_x / m_per_deg_lon)

    if local_json:
        with open(local_json, "r") as f:
            elements = json.load(f).get("elements", [])
    else:
        print(f"[osm] Querying Overpass API for Phnom Penh ({min_lat:.3f},{min_lon:.3f}..{max_lat:.3f},{max_lon:.3f})...")
        elements = fetch_osm_heights(min_lat, min_lon, max_lat, max_lon)
        print(f"[osm] Received {len(elements)} building height/level records")

    updated = 0
    for el in elements:
        c = el.get("center")
        tags = el.get("tags", {})
        if not c or not tags:
            continue
        h = parse_height(tags.get("height"))
        lv = parse_levels(tags.get("building:levels"))
        if h is None and lv is None:
            continue
        if h is None and lv is not None:
            h = max(3.5, min(320.0, lv * 3.3))
        if lv is None and h is not None:
            lv = max(1, min(90, int(round(h / 3.3))))

        ex = (c["lon"] - lon0) * m_per_deg_lon
        ez = (lat0 - c["lat"]) * m_per_deg_lat
        gx, gz = int(math.floor(ex / cell_sz)), int(math.floor(ez / cell_sz))

        best_idx = -1
        best_d2 = 25.0 * 25.0
        for dx in (-1, 0, 1):
            for dz in (-1, 0, 1):
                for bi in grid.get((gx + dx, gz + dz), ()):
                    bx, bz = centroids[bi]
                    d2 = (bx - ex) ** 2 + (bz - ez) ** 2
                    if d2 < best_d2:
                        best_d2 = d2
                        best_idx = bi

        if best_idx >= 0:
            boff = bldg_table_off + best_idx * 20
            name_off, kind, tile, cur_lv, cur_h, first_pt, pt_count = struct.unpack_from("<IBBHfII", buf, boff)
            # Keep the taller / more detailed value and enrich BuildingKind if OTHER
            new_kind = kind if kind != 0 else classify_kind(tags)
            new_lv = max(cur_lv, lv)
            new_h = max(cur_h, h)
            struct.pack_into("<BBHf", buf, boff + 4, new_kind, tile, new_lv, new_h)
            updated += 1

    if updated > 0:
        with open(ppmap_path, "wb") as f:
            f.write(buf)
        print(f"[osm] Enriched {updated} buildings in {ppmap_path} with real OSM heights/levels")
    else:
        print("[osm] No matching buildings updated; map.ppmap unchanged")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--map", required=True, help="Path to map.ppmap")
    ap.add_argument("--local-json", default="", help="Optional Overpass JSON for offline testing")
    args = ap.parse_args()
    try:
        enrich_map(args.map, args.local_json)
    except Exception as exc:
        print(f"[osm] Warning: {exc} (continuing with existing map.ppmap)", file=sys.stderr)


if __name__ == "__main__":
    main()
