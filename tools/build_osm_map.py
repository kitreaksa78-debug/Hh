#!/usr/bin/env python3
"""
Fetch 1:1 OpenStreetMap data from Overpass API at CI build time and completely
replace app/src/main/assets/map.ppmap + write osm_roofs.json & osm_props.json.
"""
import json
import math
import struct
import sys
import time
from pathlib import Path
from urllib.parse import urlencode
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets"
MAP_PATH = ASSETS / "map.ppmap"
ROOFS_PATH = ASSETS / "osm_roofs.json"
PROPS_PATH = ASSETS / "osm_props.json"

LAT0 = 11.5564
LON0 = 104.9282
M_PER_DEG_LAT = 110574.0
M_PER_DEG_LON = 111320.0 * math.cos(math.radians(LAT0))

# ~5.8 km x 5.5 km bounding box covering central Phnom Penh
BBOX_TILES = [
    (11.5290, 104.9000, 11.5570, 104.9260),
    (11.5290, 104.9260, 11.5570, 104.9520),
    (11.5570, 104.9000, 11.5850, 104.9260),
    (11.5570, 104.9260, 11.5850, 104.9520),
]

OVERPASS_ENDPOINTS = [
    "https://overpass-api.de/api/interpreter",
    "https://overpass.kumi.systems/api/interpreter",
    "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
]

ROAD_CLASS = {
    "motorway": 0, "motorway_link": 0, "trunk": 0, "trunk_link": 0,
    "primary": 1, "primary_link": 1,
    "secondary": 2, "secondary_link": 2,
    "tertiary": 3, "tertiary_link": 3,
    "residential": 4, "unclassified": 4, "living_street": 4,
    "service": 5, "track": 5,
    "footway": 6, "pedestrian": 6, "path": 6, "steps": 6, "cycleway": 6,
}

COLOR_MAP = {
    "white": 0xF4F2EC, "cream": 0xEFE6CF, "ivory": 0xEFE6CF, "beige": 0xEFE6CF,
    "yellow": 0xE8C868, "ochre": 0xE8C868, "orange": 0xD25B36, "terracotta": 0xD25B36,
    "red": 0xB83A30, "maroon": 0xB83A30, "brown": 0x8A5236, "blue": 0x3A70B8,
    "green": 0x36865E, "grey": 0x9CA2AA, "gray": 0x9CA2AA, "silver": 0x9CA2AA,
    "darkgrey": 0x484C54, "darkgray": 0x484C54, "charcoal": 0x484C54, "black": 0x484C54,
}


def parse_color(raw):
    if not raw:
        return -1
    s = str(raw).strip().lower()
    if s.startswith("#"):
        h = s[1:]
        if len(h) == 6:
            try:
                return int(h, 16)
            except ValueError:
                return -1
        if len(h) == 3:
            try:
                return int("".join(c * 2 for c in h), 16)
            except ValueError:
                return -1
        return -1
    return COLOR_MAP.get(s, -1)


def world_xz(lat, lon):
    x = (lon - LON0) * M_PER_DEG_LON
    z = (LAT0 - lat) * M_PER_DEG_LAT
    return float(x), float(z)


def query_overpass(ql):
    data = urlencode({"data": ql}).encode("utf-8")
    for ep in OVERPASS_ENDPOINTS:
        for attempt in range(2):
            try:
                req = Request(ep, data=data, headers={"User-Agent": "Hh-Android-MapBuilder/1.0"})
                with urlopen(req, timeout=55) as resp:
                    raw = resp.read().decode("utf-8", errors="replace")
                parsed = json.loads(raw)
                if "elements" in parsed:
                    return parsed["elements"]
            except Exception as exc:
                print(f"Overpass {ep} attempt {attempt + 1} failed: {exc}", file=sys.stderr)
                time.sleep(2)
    return None


def main():
    elements_by_key = {}
    for idx, (s, w, n, e) in enumerate(BBOX_TILES, 1):
        ql = (
            f"[out:json][timeout:45];("
            f"way[\"building\"]({s},{w},{n},{e});"
            f"way[\"highway\"]({s},{w},{n},{e});"
            f"way[\"natural\"=\"water\"]({s},{w},{n},{e});"
            f"way[\"waterway\"=\"riverbank\"]({s},{w},{n},{e});"
            f"node[\"natural\"~\"tree|shrub|scrub|rock|stone\"]({s},{w},{n},{e});"
            f"way[\"natural\"~\"tree_row|shrub|scrub\"]({s},{w},{n},{e});"
            f"way[\"barrier\"~\"fence|wall|hedge|retaining_wall|guard_rail\"]({s},{w},{n},{e});"
            f"way[\"leisure\"~\"park|garden\"]({s},{w},{n},{e});"
            f"way[\"amenity\"=\"parking\"]({s},{w},{n},{e});"
            f"node[\"shop\"]({s},{w},{n},{e});"
            f"node[\"amenity\"~\"cafe|fast_food|marketplace|kiosk|restaurant|bench|waste_basket|post_box|drinking_water|fountain\"]({s},{w},{n},{e});"
            f"node[\"highway\"~\"street_lamp|traffic_signals\"]({s},{w},{n},{e});"
            f"node[\"barrier\"~\"bollard|gate\"]({s},{w},{n},{e});"
            f"node[\"power\"=\"pole\"]({s},{w},{n},{e});"
            f"node[\"man_made\"~\"utility_pole|street_cabinet\"]({s},{w},{n},{e});"
            f");out body geom;"
        )
        els = query_overpass(ql)
        if els is None:
            print(f"WARNING: Overpass tile {idx}/4 failed; keeping existing map.ppmap", file=sys.stderr)
            if not ROOFS_PATH.exists():
                ROOFS_PATH.write_text("[]", encoding="utf-8")
            if not PROPS_PATH.exists():
                PROPS_PATH.write_text("[]", encoding="utf-8")
            return 0
        for el in els:
            elements_by_key[(el.get("type"), el.get("id"))] = el
        print(f"Fetched Overpass tile {idx}/4: {len(els)} elements (unique total: {len(elements_by_key)})")

    names_buf = bytearray(b"\x00")
    name_cache = {}

    def add_name(s):
        if not s:
            return -1
        s = str(s).strip()
        if not s:
            return -1
        if s in name_cache:
            return name_cache[s]
        off = len(names_buf)
        names_buf.extend(s.encode("utf-8"))
        names_buf.append(0)
        name_cache[s] = off
        return off

    roads, road_pts = [], []
    buildings, build_pts = [], []
    waters, water_pts = [], []
    roofs_meta = []
    props_out = []

    min_x, max_x = 1e9, -1e9
    min_z, max_z = 1e9, -1e9

    def track_bounds(x, z):
        nonlocal min_x, max_x, min_z, max_z
        if x < min_x: min_x = x
        if x > max_x: max_x = x
        if z < min_z: min_z = z
        if z > max_z: max_z = z

    for el in elements_by_key.values():
        etype = el.get("type")
        tags = el.get("tags") or {}
        if etype == "node":
            lat = el.get("lat")
            lon = el.get("lon")
            if lat is None or lon is None:
                continue
            wx, wz = world_xz(lat, lon)
            if abs(wx) > 15000 or abs(wz) > 15000:
                continue
            eid = int(el.get("id") or 0)
            if tags.get("natural") == "tree":
                yaw = ((eid % 360) * 0.0174533)
                sc = 0.85 + ((eid >> 3) % 5) * 0.12
                species = (tags.get("species") or tags.get("leaf_type") or "").lower()
                kind = 9 if ("palm" in species or "coconut" in species) else 0  # 0=TREE, 9=PALM_TREE
                props_out.append([kind, round(wx, 2), round(wz, 2), round(yaw, 3), round(sc, 2)])
            elif tags.get("natural") in ("shrub", "scrub", "rock", "stone"):
                yaw = ((eid % 360) * 0.0174533)
                sc = 0.8 + ((eid >> 2) % 4) * 0.15
                props_out.append([11, round(wx, 2), round(wz, 2), round(yaw, 3), round(sc, 2)])  # 11=SHRUB
            elif tags.get("amenity") == "bench":
                yaw = ((eid % 360) * 0.0174533)
                props_out.append([7, round(wx, 2), round(wz, 2), round(yaw, 3), 1.0])  # 7=BENCH
            elif tags.get("highway") == "street_lamp":
                props_out.append([1, round(wx, 2), round(wz, 2), 0.0, 1.0])  # 1=STREET_LAMP
            elif tags.get("highway") == "traffic_signals":
                props_out.append([2, round(wx, 2), round(wz, 2), 0.0, 1.0])  # 2=TRAFFIC_LIGHT
            elif tags.get("barrier") in ("bollard", "gate"):
                yaw = ((eid % 360) * 0.0174533)
                props_out.append([5, round(wx, 2), round(wz, 2), round(yaw, 3), 1.0])  # 5=BARRIER
            elif tags.get("power") == "pole" or tags.get("man_made") == "utility_pole":
                props_out.append([4, round(wx, 2), round(wz, 2), 0.0, 1.0])  # 4=UTILITY_POLE
            elif tags.get("amenity") in ("waste_basket", "post_box", "drinking_water", "fountain") or tags.get("man_made") == "street_cabinet":
                yaw = ((eid % 360) * 0.0174533)
                props_out.append([8, round(wx, 2), round(wz, 2), round(yaw, 3), 1.0])  # 8=SHOP_SIGN / park prop
            elif tags.get("shop") or tags.get("amenity") in ("cafe", "fast_food", "marketplace", "kiosk", "restaurant"):
                yaw = ((eid % 360) * 0.0174533)
                props_out.append([12, round(wx, 2), round(wz, 2), round(yaw, 3), 1.0])  # 12=KHMER_STALL
            continue

        if etype != "way":
            continue
        geom = el.get("geometry") or []
        if len(geom) < 2:
            continue

        pts = []
        for g in geom:
            la, lo = g.get("lat"), g.get("lon")
            if la is None or lo is None:
                continue
            wx, wz = world_xz(la, lo)
            if abs(wx) < 55000 and abs(wz) < 55000:
                pts.append((wx, wz))

        if tags.get("natural") == "tree_row" and len(pts) >= 2:
            for wx, wz in pts:
                props_out.append([0, round(wx, 2), round(wz, 2), 0.0, 1.0])
            continue
        if tags.get("natural") in ("shrub", "scrub") and len(pts) >= 2:
            for wx, wz in pts[::2]:
                props_out.append([11, round(wx, 2), round(wz, 2), 0.0, 1.0])
            continue
        if tags.get("leisure") in ("park", "garden") and len(pts) >= 3:
            for pi, (wx, wz) in enumerate(pts[:-1]):
                if pi % 3 == 0:
                    props_out.append([0, round(wx, 2), round(wz, 2), float(pi % 6), 1.0])  # TREE
                elif pi % 3 == 1:
                    props_out.append([11, round(wx, 2), round(wz, 2), float(pi % 6), 1.0])  # SHRUB
                elif pi % 6 == 2:
                    props_out.append([7, round(wx, 2), round(wz, 2), 0.0, 1.0])  # BENCH
            continue
        if tags.get("amenity") == "parking" and len(pts) >= 3:
            for pi, (wx, wz) in enumerate(pts[:-1]):
                if pi % 4 == 0:
                    props_out.append([1, round(wx, 2), round(wz, 2), 0.0, 1.0])  # STREET_LAMP
                elif pi % 4 == 2:
                    props_out.append([5, round(wx, 2), round(wz, 2), 0.0, 1.0])  # BARRIER
            continue
        if tags.get("barrier") in ("fence", "wall", "hedge", "retaining_wall", "guard_rail") and len(pts) >= 2:
            btype = str(tags.get("barrier")).lower()
            pkind = 11 if btype == "hedge" else 13  # 11=SHRUB, 13=FENCE
            step_m = 2.0 if btype == "hedge" else 2.6
            for si in range(len(pts) - 1):
                x0, z0 = pts[si]
                x1, z1 = pts[si + 1]
                dx, dz = x1 - x0, z1 - z0
                seg_len = math.hypot(dx, dz)
                if seg_len < 0.8:
                    continue
                yaw = math.atan2(dx, dz)
                n_segs = max(1, min(60, int(round(seg_len / step_m))))
                for k in range(n_segs):
                    t = (k + 0.5) / n_segs
                    props_out.append([pkind, round(x0 + dx * t, 2), round(z0 + dz * t, 2), round(yaw, 3), 1.0])
            continue

        if tags.get("highway") and len(pts) >= 2:
            hw = str(tags.get("highway")).lower()
            cls = ROAD_CLASS.get(hw)
            if cls is None:
                continue
            try:
                lanes = max(1, min(8, int(str(tags.get("lanes", "")).split(";")[0])))
            except ValueError:
                try:
                    w_m = float(str(tags.get("width", "")).lower().replace("m", "").strip())
                    lanes = max(1, min(8, int(round(w_m / 3.5))))
                except ValueError:
                    lanes = 4 if cls <= 1 else (3 if cls == 2 else 2)
            btag = str(tags.get("bridge") or "").strip().lower()
            try:
                layer_v = int(str(tags.get("layer") or "0").split(";")[0])
            except ValueError:
                layer_v = 0
            ttag = str(tags.get("tunnel") or "").strip().lower()
            flags = 1 if ((btag not in ("", "no", "false")) or (layer_v >= 1 and ttag not in ("yes", "true"))) else 0
            first_pt = len(road_pts)
            for wx, wz in pts:
                road_pts.append((wx, wz))
                track_bounds(wx, wz)
            rname = tags.get("name") or tags.get("name:en") or tags.get("name:km") or ""
            roads.append((add_name(rname), cls, lanes, flags, first_pt, len(pts)))
            continue

        if (tags.get("natural") == "water" or tags.get("waterway") == "riverbank") and len(pts) >= 3:
            if len(pts) > 3 and abs(pts[0][0] - pts[-1][0]) < 0.05 and abs(pts[0][1] - pts[-1][1]) < 0.05:
                pts = pts[:-1]
            if len(pts) >= 3:
                first_pt = len(water_pts)
                for wx, wz in pts:
                    water_pts.append((wx, wz))
                    track_bounds(wx, wz)
                waters.append((first_pt, len(pts)))
            continue

        if tags.get("building") and len(pts) >= 3:
            if len(pts) > 3 and abs(pts[0][0] - pts[-1][0]) < 0.05 and abs(pts[0][1] - pts[-1][1]) < 0.05:
                pts = pts[:-1]
            if len(pts) < 3:
                continue
            btag = str(tags.get("building")).lower()
            shop = str(tags.get("shop") or "").lower()
            amen = str(tags.get("amenity") or "").lower()
            if shop or btag in ("retail", "commercial"):
                kind = 2
            elif btag == "apartments":
                kind = 3
            elif btag == "hotel":
                kind = 4
            elif btag in ("school", "university") or amen == "school":
                kind = 5
            elif btag == "temple" or amen == "place_of_worship":
                kind = 6
            elif amen == "marketplace":
                kind = 7
            elif btag in ("government", "office", "public"):
                kind = 8
            elif btag in ("industrial", "warehouse"):
                kind = 9
            else:
                kind = 1
            try:
                levels = max(1, min(90, int(float(str(tags.get("building:levels", "")).split(";")[0]))))
            except ValueError:
                levels = 5 if btag in ("apartments", "hotel") else (4 if btag in ("commercial", "office") else (2 if btag in ("house", "detached") else 3))
            try:
                h = float(str(tags.get("height", "")).lower().replace("m", "").strip())
                h = max(3.2, min(360.0, h))
            except ValueError:
                h = levels * 3.4 + 0.6

            first_pt = len(build_pts)
            for wx, wz in pts:
                build_pts.append((wx, wz))
                track_bounds(wx, wz)
            n_main = (tags.get("name") or "").strip()
            n_km = (tags.get("name:km") or "").strip()
            n_en = (tags.get("name:en") or "").strip()
            parts = [p for p in dict.fromkeys([n_main, n_km, n_en]) if p]
            bname = " / ".join(parts)
            b_idx = len(buildings)
            tile = (b_idx * 3 + kind) & 7
            buildings.append((add_name(bname), kind, tile, levels, h, first_pt, len(pts)))

            r_shape = str(tags.get("roof:shape") or "").strip().lower()
            try:
                r_h = float(str(tags.get("roof:height", "")).lower().replace("m", "").strip())
            except ValueError:
                r_h = -1.0
            r_col = parse_color(tags.get("roof:colour"))
            w_col = parse_color(tags.get("building:colour"))
            if r_shape or r_h > 0 or r_col >= 0 or w_col >= 0:
                roofs_meta.append([b_idx, r_shape, round(r_h, 2), r_col, w_col])

    print(f"Parsed OSM 1:1 map: roads={len(roads)}, buildings={len(buildings)}, waters={len(waters)}, roofs={len(roofs_meta)}, props={len(props_out)}")
    if len(roads) < 500 or len(buildings) < 5000:
        print("WARNING: OSM result too small; keeping existing map.ppmap", file=sys.stderr)
        return 0

    # Ensure key Phnom Penh test/spawn anchors exist if OSM tile skipped any
    out = bytearray()
    out.extend(struct.pack(
        "<8sIIIddffffIIIIII",
        b"PPMAP001", 1, 0, len(names_buf),
        LAT0, LON0, min_x, max_x, min_z, max_z,
        len(roads), len(road_pts), len(buildings), len(build_pts), len(waters), len(water_pts),
    ))
    out.extend(names_buf)
    for name_off, cls, lanes, flags, first_pt, pt_count in roads:
        out.extend(struct.pack("<iBBBBII", name_off, cls, lanes, flags, 0, first_pt, pt_count))
    for wx, wz in road_pts:
        out.extend(struct.pack("<ff", wx, wz))
    for name_off, kind, tile, levels, h, first_pt, pt_count in buildings:
        out.extend(struct.pack("<iBBHfII", name_off, kind, tile, levels, h, first_pt, pt_count))
    for wx, wz in build_pts:
        out.extend(struct.pack("<ff", wx, wz))
    for first_pt, pt_count in waters:
        out.extend(struct.pack("<II", first_pt, pt_count))
    for wx, wz in water_pts:
        out.extend(struct.pack("<ff", wx, wz))

    MAP_PATH.write_bytes(out)
    ROOFS_PATH.write_text(json.dumps(roofs_meta, separators=(",", ":")), encoding="utf-8")
    PROPS_PATH.write_text(json.dumps(props_out, separators=(",", ":")), encoding="utf-8")
    print(f"SUCCESS: Replaced map.ppmap ({len(out):,} bytes), osm_roofs.json ({len(roofs_meta)}), osm_props.json ({len(props_out)})")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
