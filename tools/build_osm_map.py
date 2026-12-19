#!/usr/bin/env python3
"""
Fetch 1:1 OpenStreetMap data at CI build time (Geofabrik Cambodia PBF via osmium
primary, 16-tile IPv4 Overpass API fallback) and completely replace
app/src/main/assets/map.ppmap + write osm_roofs.json & osm_props.json.
"""
import json
import math
import shutil
import socket
import struct
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from urllib.parse import urlencode
from urllib.request import Request, urlopen

# Force IPv4 globally so GitHub Actions runners (no IPv6) never fail with Errno 101
_orig_getaddrinfo = socket.getaddrinfo


def _ipv4_getaddrinfo(host, port, family=0, type=0, proto=0, flags=0):
    return _orig_getaddrinfo(host, port, socket.AF_INET, type, proto, flags)


socket.getaddrinfo = _ipv4_getaddrinfo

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
BBOX_S, BBOX_W, BBOX_N, BBOX_E = 11.5290, 104.9000, 11.5850, 104.9520

GEOFABRIK_PBF_URL = "https://download.geofabrik.de/asia/cambodia-latest.osm.pbf"

OVERPASS_ENDPOINTS = [
    "https://overpass-api.de/api/interpreter",
    "https://overpass.private.coffee/api/interpreter",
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


def make_tiles(s, w, n, e, rows=4, cols=4):
    tiles = []
    dlat = (n - s) / rows
    dlon = (e - w) / cols
    for r in range(rows):
        for c in range(cols):
            tiles.append((
                round(s + r * dlat, 5),
                round(w + c * dlon, 5),
                round(s + (r + 1) * dlat, 5),
                round(w + (c + 1) * dlon, 5),
            ))
    return tiles


OVERPASS_DEADLINE = 0.0

def query_overpass(ql):
    data = urlencode({"data": ql}).encode("utf-8")
    for ep in OVERPASS_ENDPOINTS:
        if OVERPASS_DEADLINE and time.time() > OVERPASS_DEADLINE:
            print("Overpass overall time budget reached; aborting Overpass fallback.", file=sys.stderr)
            return None
        try:
            req = Request(ep, data=data, headers={"User-Agent": "Hh-Android-MapBuilder/2.0"})
            with urlopen(req, timeout=25) as resp:
                raw = resp.read().decode("utf-8", errors="replace")
            if not raw.lstrip().startswith("{"):
                print(f"Overpass {ep} returned non-JSON response (len={len(raw)})", file=sys.stderr)
                continue
            parsed = json.loads(raw)
            if "elements" in parsed:
                return parsed["elements"]
        except Exception as exc:
            print(f"Overpass {ep} failed: {exc}", file=sys.stderr)
            time.sleep(1)
    return None


class OsmMapBuilder:
    def __init__(self):
        self.names_buf = bytearray(b"\x00")
        self.name_cache = {}
        self.roads = []
        self.road_pts = []
        self.buildings = []
        self.build_pts = []
        self.waters = []
        self.water_pts = []
        self.roofs_meta = []
        self.props_out = []
        self.min_x = 1e9
        self.max_x = -1e9
        self.min_z = 1e9
        self.max_z = -1e9

    def add_name(self, s):
        if not s:
            return -1
        s = str(s).strip()
        if not s:
            return -1
        if s in self.name_cache:
            return self.name_cache[s]
        off = len(self.names_buf)
        self.names_buf.extend(s.encode("utf-8"))
        self.names_buf.append(0)
        self.name_cache[s] = off
        return off

    def track_bounds(self, x, z):
        if x < self.min_x: self.min_x = x
        if x > self.max_x: self.max_x = x
        if z < self.min_z: self.min_z = z
        if z > self.max_z: self.max_z = z

    def handle_node(self, eid, lat, lon, tags):
        wx, wz = world_xz(lat, lon)
        if abs(wx) > 15000 or abs(wz) > 15000:
            return
        nat = tags.get("natural")
        amen = tags.get("amenity")
        hw = tags.get("highway")
        bar = tags.get("barrier")
        mm = tags.get("man_made")
        if nat == "tree":
            yaw = (eid % 360) * 0.0174533
            sc = 0.85 + ((eid >> 3) % 5) * 0.12
            species = (tags.get("species") or tags.get("leaf_type") or "").lower()
            kind = 9 if ("palm" in species or "coconut" in species or "borassus" in species) else 0
            self.props_out.append([kind, round(wx, 2), round(wz, 2), round(yaw, 3), round(sc, 2)])
        elif nat in ("shrub", "scrub", "rock", "stone"):
            yaw = (eid % 360) * 0.0174533
            sc = 0.8 + ((eid >> 2) % 4) * 0.15
            self.props_out.append([11, round(wx, 2), round(wz, 2), round(yaw, 3), round(sc, 2)])
        elif amen == "bench":
            yaw = (eid % 360) * 0.0174533
            self.props_out.append([7, round(wx, 2), round(wz, 2), round(yaw, 3), 1.0])
        elif hw == "street_lamp":
            self.props_out.append([1, round(wx, 2), round(wz, 2), 0.0, 1.0])
        elif hw == "traffic_signals":
            self.props_out.append([2, round(wx, 2), round(wz, 2), 0.0, 1.0])
        elif hw in ("stop", "give_way") or tags.get("traffic_sign"):
            yaw = (eid % 360) * 0.0174533
            self.props_out.append([3, round(wx, 2), round(wz, 2), round(yaw, 3), 1.0])
        elif bar in ("bollard", "gate", "block", "jersey_barrier"):
            yaw = (eid % 360) * 0.0174533
            self.props_out.append([5, round(wx, 2), round(wz, 2), round(yaw, 3), 1.0])
        elif tags.get("power") in ("pole", "tower") or mm == "utility_pole":
            self.props_out.append([4, round(wx, 2), round(wz, 2), 0.0, 1.0])
        elif mm == "manhole" or tags.get("manhole"):
            self.props_out.append([6, round(wx, 2), round(wz, 2), 0.0, 1.0])
        elif amen in ("waste_basket", "post_box", "drinking_water", "fountain", "fuel", "atm", "bank", "pharmacy", "police") or mm == "street_cabinet" or tags.get("tourism") in ("attraction", "monument", "memorial", "artwork"):
            yaw = (eid % 360) * 0.0174533
            self.props_out.append([8, round(wx, 2), round(wz, 2), round(yaw, 3), 1.0])
        elif tags.get("shop") or amen in ("cafe", "fast_food", "marketplace", "kiosk", "restaurant", "food_court", "ice_cream"):
            yaw = (eid % 360) * 0.0174533
            self.props_out.append([12, round(wx, 2), round(wz, 2), round(yaw, 3), 1.0])

    def handle_way_or_poly(self, pts, tags, is_closed=False):
        if len(pts) < 2:
            return
        nat = tags.get("natural")
        leis = tags.get("leisure")
        lu = tags.get("landuse")
        amen = tags.get("amenity")
        bar = tags.get("barrier")

        if nat == "tree_row" and len(pts) >= 2:
            for wx, wz in pts:
                self.props_out.append([0, round(wx, 2), round(wz, 2), 0.0, 1.0])
            return
        if nat in ("shrub", "scrub") and len(pts) >= 2:
            for wx, wz in pts[::2]:
                self.props_out.append([11, round(wx, 2), round(wz, 2), 0.0, 1.0])
            return
        if (leis in ("park", "garden") or lu in ("grass", "meadow", "village_green", "forest", "orchard") or nat == "wood") and len(pts) >= 3:
            cx = sum(p[0] for p in pts) / len(pts)
            cz = sum(p[1] for p in pts) / len(pts)
            for pi, (wx, wz) in enumerate(pts[:-1]):
                if lu in ("forest", "orchard") or nat == "wood":
                    if pi % 2 == 0:
                        self.props_out.append([0, round(wx, 2), round(wz, 2), float(pi % 6), 1.0])
                else:
                    # Grass tufts & shrubs inside the park/garden + shade trees & benches
                    self.props_out.append([10, round((wx + cx) * 0.5, 2), round((wz + cz) * 0.5, 2), float(pi % 6), 1.0])
                    if pi % 3 == 0:
                        self.props_out.append([0, round(wx, 2), round(wz, 2), float(pi % 6), 1.0])
                    elif pi % 3 == 1:
                        self.props_out.append([11, round(wx, 2), round(wz, 2), float(pi % 6), 1.0])
                    elif pi % 6 == 2 and leis in ("park", "garden"):
                        self.props_out.append([7, round(wx, 2), round(wz, 2), 0.0, 1.0])
            return
        if amen == "parking" and len(pts) >= 3:
            for pi, (wx, wz) in enumerate(pts[:-1]):
                if pi % 4 == 0:
                    self.props_out.append([1, round(wx, 2), round(wz, 2), 0.0, 1.0])
                elif pi % 4 == 2:
                    self.props_out.append([5, round(wx, 2), round(wz, 2), 0.0, 1.0])
            return
        if bar in ("fence", "wall", "hedge", "retaining_wall", "guard_rail") and len(pts) >= 2:
            btype = str(bar).lower()
            pkind = 11 if btype == "hedge" else 13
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
                    self.props_out.append([pkind, round(x0 + dx * t, 2), round(z0 + dz * t, 2), round(yaw, 3), 1.0])
            return

        if tags.get("highway") and len(pts) >= 2 and not tags.get("building"):
            hw = str(tags.get("highway")).lower()
            cls = ROAD_CLASS.get(hw)
            if cls is None:
                return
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
            first_pt = len(self.road_pts)
            for wx, wz in pts:
                self.road_pts.append((wx, wz))
                self.track_bounds(wx, wz)
            rname = (tags.get("name") or "").strip()
            r_en = (tags.get("name:en") or "").strip()
            r_km = (tags.get("name:km") or "").strip()
            if not rname:
                rname = r_en or r_km
            elif r_en and r_en.lower() != rname.lower():
                # Keep the local (Khmer) name first and append the English name so English
                # street search and HUD street labels work for Phnom Penh roads.
                rname = f"{rname} ({r_en})"
            self.roads.append((self.add_name(rname), cls, lanes, flags, first_pt, len(pts)))
            return

        if (tags.get("waterway") in ("river", "canal") and not is_closed and len(pts) >= 2 and nat != "water"):
            half_w = 24.0 if tags.get("waterway") == "river" else 7.0
            left_pts, right_pts = [], []
            for si in range(len(pts)):
                x0, z0 = pts[si]
                if si + 1 < len(pts):
                    dx, dz = pts[si + 1][0] - x0, pts[si + 1][1] - z0
                else:
                    dx, dz = x0 - pts[si - 1][0], z0 - pts[si - 1][1]
                ln = math.hypot(dx, dz) or 1.0
                nx, nz = -dz / ln * half_w, dx / ln * half_w
                left_pts.append((x0 + nx, z0 + nz))
                right_pts.append((x0 - nx, z0 - nz))
            poly = left_pts + list(reversed(right_pts))
            if len(poly) >= 4:
                first_pt = len(self.water_pts)
                for wx, wz in poly:
                    self.water_pts.append((wx, wz))
                    self.track_bounds(wx, wz)
                self.waters.append((first_pt, len(poly)))
            return

        if (nat == "water" or tags.get("water") in ("river", "canal", "lake", "pond", "reservoir") or tags.get("waterway") == "riverbank") and len(pts) >= 3:
            if len(pts) > 3 and abs(pts[0][0] - pts[-1][0]) < 0.05 and abs(pts[0][1] - pts[-1][1]) < 0.05:
                pts = pts[:-1]
            # Clamp extreme river vertices to Phnom Penh map margin & decimate huge polygons so triangulate() stays fast
            pts = [(max(-6500.0, min(6500.0, wx)), max(-6500.0, min(6500.0, wz))) for wx, wz in pts]
            if len(pts) > 180:
                step = (len(pts) + 179) // 180
                pts = pts[::step]
            if len(pts) >= 3:
                first_pt = len(self.water_pts)
                for wx, wz in pts:
                    self.water_pts.append((wx, wz))
                    self.track_bounds(wx, wz)
                self.waters.append((first_pt, len(pts)))
            return

        if tags.get("building") and len(pts) >= 3:
            if len(pts) > 3 and abs(pts[0][0] - pts[-1][0]) < 0.05 and abs(pts[0][1] - pts[-1][1]) < 0.05:
                pts = pts[:-1]
            if len(pts) < 3:
                return
            btag = str(tags.get("building")).lower()
            shop = str(tags.get("shop") or "").lower()
            amen_l = str(amen or "").lower()
            if shop or btag in ("retail", "commercial"):
                kind = 2
            elif btag == "apartments":
                kind = 3
            elif btag == "hotel":
                kind = 4
            elif btag in ("school", "university") or amen_l == "school":
                kind = 5
            elif btag == "temple" or amen_l == "place_of_worship":
                kind = 6
            elif amen_l == "marketplace":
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

            first_pt = len(self.build_pts)
            for wx, wz in pts:
                self.build_pts.append((wx, wz))
                self.track_bounds(wx, wz)
            n_main = (tags.get("name") or "").strip()
            n_km = (tags.get("name:km") or "").strip()
            n_en = (tags.get("name:en") or "").strip()
            parts = [p for p in dict.fromkeys([n_main, n_km, n_en]) if p]
            bname = " / ".join(parts)
            b_idx = len(self.buildings)
            tile = (b_idx * 3 + kind) & 7
            self.buildings.append((self.add_name(bname), kind, tile, levels, h, first_pt, len(pts)))

            r_shape = str(tags.get("roof:shape") or "").strip().lower()
            try:
                r_h = float(str(tags.get("roof:height", "")).lower().replace("m", "").strip())
            except ValueError:
                r_h = -1.0
            r_col = parse_color(tags.get("roof:colour"))
            w_col = parse_color(tags.get("building:colour"))
            w_mat_raw = str(tags.get("building:material") or "").strip().lower()
            r_mat_raw = str(tags.get("roof:material") or "").strip().lower()
            w_mat = (
                "glass" if "glass" in w_mat_raw else
                "brick" if "brick" in w_mat_raw else
                "concrete" if ("concrete" in w_mat_raw or "cement" in w_mat_raw) else
                "plaster" if ("plaster" in w_mat_raw or "stucco" in w_mat_raw) else
                "wood" if "wood" in w_mat_raw else
                "metal" if "metal" in w_mat_raw else
                "stone" if "stone" in w_mat_raw else ""
            )
            r_mat = (
                "tile" if "tile" in r_mat_raw else
                "metal" if ("metal" in r_mat_raw or "zinc" in r_mat_raw or "tin" in r_mat_raw) else
                "concrete" if "concrete" in r_mat_raw else
                "slate" if "slate" in r_mat_raw else ""
            )
            if r_shape or r_h > 0 or r_col >= 0 or w_col >= 0 or w_mat or r_mat:
                self.roofs_meta.append([b_idx, r_shape, round(r_h, 2), r_col, w_col, w_mat, r_mat])

    def write_outputs(self):
        print(
            f"Parsed OSM 1:1 map: roads={len(self.roads)}, buildings={len(self.buildings)}, "
            f"waters={len(self.waters)}, roofs={len(self.roofs_meta)}, props={len(self.props_out)}"
        )
        if len(self.roads) < 500 or len(self.buildings) < 5000:
            print("WARNING: OSM result too small", file=sys.stderr)
            return False

        out = bytearray()
        out.extend(struct.pack(
            "<8sIIIddffffIIIIII",
            b"PPMAP001", 1, 0, len(self.names_buf),
            LAT0, LON0, self.min_x, self.max_x, self.min_z, self.max_z,
            len(self.roads), len(self.road_pts), len(self.buildings), len(self.build_pts), len(self.waters), len(self.water_pts),
        ))
        out.extend(self.names_buf)
        for name_off, cls, lanes, flags, first_pt, pt_count in self.roads:
            out.extend(struct.pack("<iBBBBII", name_off, cls, lanes, flags, 0, first_pt, pt_count))
        for wx, wz in self.road_pts:
            out.extend(struct.pack("<ff", wx, wz))
        for name_off, kind, tile, levels, h, first_pt, pt_count in self.buildings:
            out.extend(struct.pack("<iBBHfII", name_off, kind, tile, levels, h, first_pt, pt_count))
        for wx, wz in self.build_pts:
            out.extend(struct.pack("<ff", wx, wz))
        for first_pt, pt_count in self.waters:
            out.extend(struct.pack("<II", first_pt, pt_count))
        for wx, wz in self.water_pts:
            out.extend(struct.pack("<ff", wx, wz))

        MAP_PATH.write_bytes(out)
        ROOFS_PATH.write_text(json.dumps(self.roofs_meta, separators=(",", ":")), encoding="utf-8")
        PROPS_PATH.write_text(json.dumps(self.props_out, separators=(",", ":")), encoding="utf-8")
        print(f"SUCCESS: Replaced map.ppmap ({len(out):,} bytes), osm_roofs.json ({len(self.roofs_meta)}), osm_props.json ({len(self.props_out)})")
        print(f"Named roads: {sum(1 for r in self.roads if r[0] > 0)} of {len(self.roads)}")
        return True


def _ring_to_pts(ring):
    pts = []
    for coord in ring:
        if len(coord) < 2:
            continue
        lo, la = coord[0], coord[1]
        wx, wz = world_xz(la, lo)
        if abs(wx) < 55000 and abs(wz) < 55000:
            pts.append((wx, wz))
    return pts


def fetch_via_geofabrik_osmium():
    if not shutil.which("osmium"):
        print("osmium not installed; skipping Geofabrik PBF path", file=sys.stderr)
        return None
    with tempfile.TemporaryDirectory() as tmpdir:
        tmp = Path(tmpdir)
        cambodia_pbf = tmp / "cambodia-latest.osm.pbf"
        extract_pbf = tmp / "pp.osm.pbf"
        geojsonseq = tmp / "pp.geojsonseq"

        print(f"Downloading Geofabrik Cambodia OSM PBF: {GEOFABRIK_PBF_URL}")
        downloaded = False
        pbf_urls = [
            GEOFABRIK_PBF_URL,
            "https://download.openstreetmap.fr/extracts/asia/cambodia-latest.osm.pbf",
        ]
        for pbf_url in pbf_urls:
            if shutil.which("curl"):
                res = subprocess.run(
                    ["curl", "-4", "-fL", "--retry", "2", "--connect-timeout", "15", "--max-time", "60", "-o", str(cambodia_pbf), pbf_url],
                    check=False,
                )
                downloaded = res.returncode == 0 and cambodia_pbf.exists() and cambodia_pbf.stat().st_size > 1_000_000
            if not downloaded:
                try:
                    req = Request(pbf_url, headers={"User-Agent": "Hh-Android-MapBuilder/2.0"})
                    with urlopen(req, timeout=45) as resp:
                        cambodia_pbf.write_bytes(resp.read())
                    downloaded = cambodia_pbf.stat().st_size > 1_000_000
                except Exception as exc:
                    print(f"PBF download failed ({pbf_url}): {exc}", file=sys.stderr)
            if downloaded:
                break
        if not downloaded:
            return None

        bbox_arg = f"{BBOX_W},{BBOX_S},{BBOX_E},{BBOX_N}"
        subprocess.run(
            ["osmium", "extract", "-s", "smart", "-b", bbox_arg, str(cambodia_pbf), "-O", "-o", str(extract_pbf)],
            check=True,
        )
        subprocess.run(
            ["osmium", "export", str(extract_pbf), "-f", "geojsonseq", "-a", "id,type", "-O", "-o", str(geojsonseq)],
            check=True,
        )

        builder = OsmMapBuilder()
        feat_count = 0
        with geojsonseq.open("r", encoding="utf-8", errors="replace") as f:
            for line in f:
                s = line.lstrip("\x1e").strip()
                if not s:
                    continue
                feat = json.loads(s)
                geom = feat.get("geometry") or {}
                props = feat.get("properties") or {}
                gtype = geom.get("type")
                coords = geom.get("coordinates")
                if not coords:
                    continue
                feat_count += 1
                if gtype == "Point":
                    eid = int(props.get("@id") or feat_count)
                    builder.handle_node(eid, coords[1], coords[0], props)
                elif gtype == "LineString":
                    pts = _ring_to_pts(coords)
                    builder.handle_way_or_poly(pts, props, is_closed=False)
                elif gtype == "Polygon":
                    if coords:
                        pts = _ring_to_pts(coords[0])
                        builder.handle_way_or_poly(pts, props, is_closed=True)
                elif gtype == "MultiPolygon":
                    for poly in coords:
                        if poly:
                            pts = _ring_to_pts(poly[0])
                            builder.handle_way_or_poly(pts, props, is_closed=True)
        print(f"Processed {feat_count} GeoJSON features from Geofabrik PBF")
        return builder


def fetch_via_overpass():
    tiles = make_tiles(BBOX_S, BBOX_W, BBOX_N, BBOX_E, rows=4, cols=4)
    elements_by_key = {}
    for idx, (s, w, n, e) in enumerate(tiles, 1):
        ql = (
            f"[out:json][timeout:90];("
            f"way[\"building\"]({s},{w},{n},{e});"
            f"way[\"highway\"]({s},{w},{n},{e});"
            f"way[\"natural\"=\"water\"]({s},{w},{n},{e});"
            f"relation[\"natural\"=\"water\"]({s},{w},{n},{e});"
            f"way[\"waterway\"=\"riverbank\"]({s},{w},{n},{e});"
            f"relation[\"waterway\"=\"riverbank\"]({s},{w},{n},{e});"
            f"node[\"natural\"~\"tree|shrub|scrub|rock|stone\"]({s},{w},{n},{e});"
            f"way[\"natural\"~\"tree_row|shrub|scrub|wood\"]({s},{w},{n},{e});"
            f"way[\"barrier\"~\"fence|wall|hedge|retaining_wall|guard_rail\"]({s},{w},{n},{e});"
            f"way[\"leisure\"~\"park|garden\"]({s},{w},{n},{e});"
            f"way[\"landuse\"~\"grass|meadow|village_green|forest|orchard\"]({s},{w},{n},{e});"
            f"way[\"amenity\"=\"parking\"]({s},{w},{n},{e});"
            f"node[\"shop\"]({s},{w},{n},{e});"
            f"node[\"amenity\"~\"cafe|fast_food|marketplace|kiosk|restaurant|bench|waste_basket|post_box|drinking_water|fountain|fuel|atm|bank|pharmacy|police\"]({s},{w},{n},{e});"
            f"node[\"highway\"~\"street_lamp|traffic_signals|stop|give_way\"]({s},{w},{n},{e});"
            f"node[\"barrier\"~\"bollard|gate|block|jersey_barrier\"]({s},{w},{n},{e});"
            f"node[\"power\"~\"pole|tower\"]({s},{w},{n},{e});"
            f"node[\"man_made\"~\"utility_pole|street_cabinet|manhole\"]({s},{w},{n},{e});"
            f");out body geom;"
        )
        els = query_overpass(ql)
        if els is None:
            print(f"ERROR: Overpass tile {idx}/{len(tiles)} failed", file=sys.stderr)
            return None
        for el in els:
            elements_by_key[(el.get("type"), el.get("id"))] = el
        print(f"Fetched Overpass tile {idx}/{len(tiles)}: {len(els)} elements (unique total: {len(elements_by_key)})")

    builder = OsmMapBuilder()
    for el in elements_by_key.values():
        etype = el.get("type")
        tags = el.get("tags") or {}
        if etype == "node":
            lat, lon = el.get("lat"), el.get("lon")
            if lat is not None and lon is not None:
                builder.handle_node(int(el.get("id") or 0), lat, lon, tags)
        elif etype == "way":
            geom = el.get("geometry") or []
            pts = []
            for g in geom:
                la, lo = g.get("lat"), g.get("lon")
                if la is not None and lo is not None:
                    wx, wz = world_xz(la, lo)
                    if abs(wx) < 55000 and abs(wz) < 55000:
                        pts.append((wx, wz))
            builder.handle_way_or_poly(pts, tags)
    return builder


def main():
    global OVERPASS_DEADLINE
    builder = fetch_via_geofabrik_osmium()
    if builder is not None and builder.write_outputs():
        return 0

    print("Falling back to 16-tile IPv4 Overpass API (120s budget)...", file=sys.stderr)
    OVERPASS_DEADLINE = time.time() + 120.0
    builder = fetch_via_overpass()
    if builder is not None and builder.write_outputs():
        return 0

    if MAP_PATH.exists() and MAP_PATH.stat().st_size > 100_000:
        print(f"WARNING: Live OSM fetch failed; keeping pre-built {MAP_PATH} ({MAP_PATH.stat().st_size} bytes)", file=sys.stderr)
        if not ROOFS_PATH.exists() or ROOFS_PATH.stat().st_size == 0:
            ROOFS_PATH.write_text("[]\n", encoding="utf-8")
        if not PROPS_PATH.exists() or PROPS_PATH.stat().st_size == 0:
            PROPS_PATH.write_text("[]\n", encoding="utf-8")
        return 0

    print("ERROR: Failed to build 1:1 OpenStreetMap Phnom Penh map from both Geofabrik and Overpass!", file=sys.stderr)
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
