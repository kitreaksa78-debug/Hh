#!/usr/bin/env python3
"""Author real glTF-2.0 binary GLB models for every city prop the renderer knows.

The models are ordinary .glb files: one node, one mesh, one primitive per
material with a pbrMetallicRoughness.baseColorFactor. tools/convert_mint_glb.py
then turns them into app/src/main/assets/prop_pack.pppack + tex/prop_pack_atlas.png,
exactly like the human and vehicle packs, so the OpenGL renderer draws real GLB
geometry for trees, lamps, benches, bins, shelters, signs and pedestrians.

Order of CITY is PropKind ordinal order in engine/EnvironmentMeshLibrary.kt:
  0 TREE 1 STREET_LAMP 2 TRAFFIC_LIGHT 3 ROAD_SIGN 4 UTILITY_POLE 5 BARRIER
  6 DRAIN_COVER 7 BENCH 8 SHOP_SIGN 9 PALM_TREE 10 PEDESTRIAN 11 TRASH_BIN
  12 BUS_STOP 13 PLANTER 14 STREET_NAME

Any downloaded CC0/Khronos GLB can replace a generated file: drop it into
app/src/main/assets/models/mint/city/ and point mint_assets/props_manifest.json
at it (per-entry "height" in metres drives the fit).
"""
import json
import math
import struct
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / 'app/src/main/assets/models/mint/city'
MANIFEST = ROOT / 'mint_assets/props_manifest.json'


# ---------------------------------------------------------------- primitives
def box(sx, sy, sz, cx=0.0, cy=0.0, cz=0.0):
    hx, hy, hz = sx / 2, sy / 2, sz / 2
    v = [(cx - hx, cy - hy, cz - hz), (cx + hx, cy - hy, cz - hz),
         (cx + hx, cy + hy, cz - hz), (cx - hx, cy + hy, cz - hz),
         (cx - hx, cy - hy, cz + hz), (cx + hx, cy - hy, cz + hz),
         (cx + hx, cy + hy, cz + hz), (cx - hx, cy + hy, cz + hz)]
    f = [(0, 1, 2), (0, 2, 3), (4, 6, 5), (4, 7, 6), (0, 4, 5), (0, 5, 1),
         (1, 5, 6), (1, 6, 2), (2, 6, 7), (2, 7, 3), (3, 7, 4), (3, 4, 0)]
    return np.asarray(v, float), np.asarray(f, np.int64)


def cyl(r0, r1, h, seg=14, cx=0.0, cy=0.0, cz=0.0):
    v, f = [], []
    for i in range(seg):
        a = 2 * math.pi * i / seg
        v.append((cx + math.cos(a) * r0, cy, cz + math.sin(a) * r0))
    for i in range(seg):
        a = 2 * math.pi * i / seg
        v.append((cx + math.cos(a) * r1, cy + h, cz + math.sin(a) * r1))
    for i in range(seg):
        j = (i + 1) % seg
        f.append((i, j, seg + j))
        f.append((i, seg + j, seg + i))
    f.append(tuple(range(seg - 1, -1, -1)))
    f.append(tuple(range(seg, 2 * seg)))
    return np.asarray(v, float), np.asarray(f, np.int64)


def sphere(r, seg=12, rings=7, cx=0.0, cy=0.0, cz=0.0, squash=1.0):
    v, f = [], []
    for ri in range(rings + 1):
        phi = math.pi * ri / rings
        for si in range(seg):
            th = 2 * math.pi * si / seg
            v.append((cx + r * math.sin(phi) * math.cos(th),
                      cy + r * math.cos(phi) * squash,
                      cz + r * math.sin(phi) * math.sin(th)))
    for ri in range(rings):
        for si in range(seg):
            a = ri * seg + si
            b = ri * seg + (si + 1) % seg
            c = (ri + 1) * seg + si
            d = (ri + 1) * seg + (si + 1) % seg
            f.append((a, b, d))
            f.append((a, d, c))
    return np.asarray(v, float), np.asarray(f, np.int64)


def move(m, dx=0.0, dy=0.0, dz=0.0):
    v, f = m
    return v + np.array([dx, dy, dz]), f


def rot_y(m, deg):
    v, f = m
    c, s = math.cos(math.radians(deg)), math.sin(math.radians(deg))
    r = np.array([[c, 0, s], [0, 1, 0], [-s, 0, c]])
    return v @ r.T, f


def rot_x(m, deg):
    v, f = m
    c, s = math.cos(math.radians(deg)), math.sin(math.radians(deg))
    r = np.array([[1, 0, 0], [0, c, -s], [0, s, c]])
    return v @ r.T, f


def rot_z(m, deg):
    v, f = m
    c, s = math.cos(math.radians(deg)), math.sin(math.radians(deg))
    r = np.array([[c, -s, 0], [s, c, 0], [0, 0, 1]])
    return v @ r.T, f


# ------------------------------------------------------------------- palette
BARK = (0.28, 0.19, 0.12)
LEAF = (0.13, 0.40, 0.14)
LEAF_D = (0.09, 0.31, 0.11)
PALM_LEAF = (0.15, 0.44, 0.13)
METAL = (0.34, 0.36, 0.38)
STEEL = (0.55, 0.57, 0.59)
DARK = (0.13, 0.14, 0.15)
CONCRETE = (0.66, 0.65, 0.61)
GLASS = (0.55, 0.72, 0.82)
WOOD = (0.46, 0.31, 0.18)
LAMP_GLOW = (1.00, 0.95, 0.80)
RED = (0.72, 0.10, 0.10)
AMBER = (0.90, 0.62, 0.08)
GREEN = (0.10, 0.62, 0.24)
WHITE = (0.92, 0.92, 0.90)
SKIN = (0.72, 0.55, 0.42)
SHIRT = (0.24, 0.42, 0.68)
TROUSER = (0.20, 0.22, 0.30)
HAIR = (0.09, 0.07, 0.06)


# --------------------------------------------------------------------- props
def p_tree():
    parts = [(cyl(0.26, 0.15, 3.4, 10), BARK)]
    parts.append((move(sphere(1.95, squash=0.82), 0, 4.5, 0), LEAF))
    parts.append((move(sphere(1.45, squash=0.85), 0.85, 5.3, 0.5), LEAF_D))
    parts.append((move(sphere(1.30, squash=0.85), -0.75, 5.5, -0.55), LEAF_D))
    parts.append((move(sphere(1.05, squash=0.9), 0.1, 6.4, 0.1), LEAF))
    return parts, 7.2


def p_palm_tree():
    parts = []
    trunk = cyl(0.20, 0.13, 7.6, 10)
    v, f = trunk
    bend = (v[:, 1] / 7.6) ** 2 * 0.85
    parts.append(((v + np.stack([bend, np.zeros_like(bend), np.zeros_like(bend)], 1), f), BARK))
    for k in range(8):
        frond = box(2.6, 0.10, 0.42)
        frond = rot_z(frond, -18)
        frond = rot_y(frond, k * 45)
        frond = move(frond, 0.85 + 1.15 * math.cos(math.radians(k * 45)), 7.45,
                     1.15 * math.sin(math.radians(k * 45)))
        parts.append((frond, PALM_LEAF))
    parts.append((move(sphere(0.34, 8, 5), 0.85, 7.35, 0), BARK))
    return parts, 9.0


def p_street_lamp():
    parts = [(cyl(0.17, 0.13, 0.42, 10), METAL)]
    parts.append((move(cyl(0.085, 0.070, 7.1, 10), 0, 0.38, 0), METAL))
    parts.append((move(box(1.15, 0.09, 0.09), 0.55, 7.42, 0), METAL))
    parts.append((move(box(0.60, 0.15, 0.30), 1.05, 7.30, 0), DARK))
    parts.append((move(box(0.50, 0.05, 0.24), 1.05, 7.20, 0), LAMP_GLOW))
    return parts, 8.0


def p_traffic_light():
    parts = [(cyl(0.10, 0.085, 4.3, 10), STEEL)]
    parts.append((move(box(0.34, 0.95, 0.30), 0, 3.55, 0.02), DARK))
    for y, c in ((4.30, RED), (3.90, AMBER), (3.50, GREEN)):
        parts.append((move(sphere(0.105, 8, 5), 0, y, 0.19), c))
    parts.append((move(box(0.30, 0.06, 0.06), 0.30, 4.20, 0), STEEL))
    return parts, 4.8


def p_road_sign():
    parts = [(cyl(0.055, 0.050, 2.55, 8), STEEL)]
    parts.append((move(box(0.78, 0.56, 0.05), 0, 2.18, 0), (0.10, 0.32, 0.62)))
    parts.append((move(box(0.62, 0.40, 0.06), 0, 2.18, 0.01), WHITE))
    parts.append((move(box(0.50, 0.07, 0.07), 0, 2.26, 0.02), DARK))
    parts.append((move(box(0.34, 0.07, 0.07), 0, 2.10, 0.02), DARK))
    return parts, 2.8


def p_utility_pole():
    parts = [(cyl(0.16, 0.115, 8.6, 10), CONCRETE)]
    parts.append((move(box(1.90, 0.11, 0.12), 0, 7.95, 0), WOOD))
    for x in (-0.75, 0.0, 0.75):
        parts.append((move(cyl(0.05, 0.05, 0.16, 8), x, 8.02, 0), GLASS))
    parts.append((move(box(0.42, 0.5, 0.42), 0, 6.2, 0), METAL))
    return parts, 9.2


def p_barrier():
    parts = [(box(1.90, 0.55, 0.50, 0, 0.275, 0), CONCRETE)]
    parts.append((move(box(1.90, 0.45, 0.30, 0, 0.78, 0), CONCRETE),))
    parts = [(box(1.90, 0.55, 0.50, 0, 0.275, 0), CONCRETE),
             (move(box(1.90, 0.48, 0.28), 0, 0.79, 0), CONCRETE),
             (move(box(1.90, 0.08, 0.52), 0, 0.05, 0), (0.52, 0.51, 0.48))]
    return parts, 1.10


def p_drain_cover():
    parts = [(box(0.72, 0.07, 0.52, 0, 0.035, 0), (0.20, 0.21, 0.22))]
    for i in range(6):
        parts.append((move(box(0.05, 0.02, 0.44), -0.27 + i * 0.108, 0.075, 0), (0.09, 0.09, 0.10)))
    return parts, 0.09


def p_bench():
    parts = []
    for i in range(4):
        parts.append((move(box(1.72, 0.07, 0.11), 0, 0.47, -0.18 + i * 0.13), WOOD))
    parts.append((move(box(1.72, 0.42, 0.08), 0, 0.72, -0.26), WOOD))
    for x in (-0.68, 0.68):
        parts.append((move(box(0.09, 0.47, 0.46), x, 0.235, -0.02), DARK))
        parts.append((move(box(0.09, 0.30, 0.08), x, 0.62, -0.24), DARK))
    return parts, 0.95


def p_shop_sign():
    parts = [(cyl(0.065, 0.055, 3.05, 8), METAL)]
    parts.append((move(box(1.25, 0.62, 0.07), 0, 2.55, 0), (0.80, 0.16, 0.14)))
    parts.append((move(box(1.10, 0.46, 0.08), 0, 2.55, 0.01), (0.95, 0.86, 0.55)))
    for i, y in enumerate((2.68, 2.55, 2.42)):
        parts.append((move(box(0.78, 0.06, 0.09), 0, y, 0.02), DARK))
    return parts, 3.3


def p_pedestrian():
    parts = []
    for x in (-0.115, 0.115):
        parts.append((move(box(0.155, 0.86, 0.17), x, 0.43, 0), TROUSER))
        parts.append((move(box(0.165, 0.07, 0.28), x, 0.035, 0.04), DARK))
    parts.append((move(box(0.42, 0.62, 0.235), 0, 1.16, 0), SHIRT))
    parts.append((move(box(0.44, 0.10, 0.245), 0, 1.42, 0), (0.20, 0.36, 0.58)))
    for x in (-0.275, 0.275):
        parts.append((move(box(0.115, 0.50, 0.135), x, 1.16, 0), SHIRT))
        parts.append((move(box(0.105, 0.16, 0.125), x, 0.83, 0.01), SKIN))
    parts.append((move(cyl(0.065, 0.065, 0.10, 8), 0, 1.46, 0), SKIN))
    parts.append((move(sphere(0.115, 10, 7, squash=1.1), 0, 1.60, 0), SKIN))
    parts.append((move(box(0.20, 0.10, 0.21), 0, 1.68, 0), HAIR))
    return parts, 1.78


def p_trash_bin():
    parts = [(cyl(0.27, 0.245, 0.90, 12), (0.16, 0.30, 0.20))]
    parts.append((move(cyl(0.29, 0.29, 0.07, 12), 0, 0.88, 0), METAL))
    parts.append((move(cyl(0.27, 0.24, 0.06, 12), 0, 0.95, 0), DARK))
    parts.append((move(box(0.20, 0.06, 0.03), 0, 0.62, 0.25), DARK))
    return parts, 1.01


def p_bus_stop():
    parts = [(move(box(3.30, 0.12, 1.55), 0, 2.62, 0), STEEL)]
    parts.append((move(box(3.10, 0.16, 1.35), 0, 2.74, 0), (0.28, 0.42, 0.50)))
    for x in (-1.50, 1.50):
        for z in (-0.62, 0.62):
            parts.append((move(box(0.10, 2.58, 0.10), x, 1.29, z), STEEL))
    parts.append((move(box(3.06, 1.95, 0.06), 0, 1.42, -0.66), GLASS))
    parts.append((move(box(0.06, 1.95, 1.30), -1.52, 1.42, 0), GLASS))
    parts.append((move(box(2.30, 0.09, 0.42), 0, 0.52, -0.28), WOOD))
    for x in (-0.85, 0.85):
        parts.append((move(box(0.08, 0.50, 0.38), x, 0.26, -0.28), METAL))
    parts.append((move(box(0.70, 0.90, 0.05), 1.05, 1.55, -0.62), (0.92, 0.90, 0.78)))
    return parts, 2.85


def p_planter():
    parts = [(box(1.05, 0.60, 1.05, 0, 0.30, 0), CONCRETE)]
    parts.append((move(box(0.90, 0.08, 0.90), 0, 0.62, 0), (0.22, 0.16, 0.11)))
    for dx, dz, r in ((-0.22, -0.18, 0.30), (0.20, 0.16, 0.26), (0.02, -0.02, 0.22)):
        parts.append((move(sphere(r, 10, 6, squash=0.85), dx, 0.80, dz), LEAF_D))
    return parts, 1.00


def p_street_name():
    parts = [(cyl(0.055, 0.050, 2.45, 8), METAL)]
    plate = box(0.92, 0.21, 0.035)
    parts.append((move(plate, 0, 2.30, 0), (0.10, 0.34, 0.28)))
    parts.append((move(rot_y(plate, 90), 0, 2.30, 0), (0.10, 0.34, 0.28)))
    parts.append((move(box(0.80, 0.10, 0.045), 0, 2.30, 0), WHITE))
    parts.append((move(box(0.045, 0.10, 0.80), 0, 2.30, 0), WHITE))
    return parts, 2.55


CITY = [
    ('tree', p_tree),
    ('street_lamp', p_street_lamp),
    ('traffic_light', p_traffic_light),
    ('road_sign', p_road_sign),
    ('utility_pole', p_utility_pole),
    ('barrier', p_barrier),
    ('drain_cover', p_drain_cover),
    ('bench', p_bench),
    ('shop_sign', p_shop_sign),
    ('palm_tree', p_palm_tree),
    ('pedestrian', p_pedestrian),
    ('trash_bin', p_trash_bin),
    ('bus_stop', p_bus_stop),
    ('planter', p_planter),
    ('street_name', p_street_name),
]


# ---------------------------------------------------------------- GLB writer
def write_glb(path, parts):
    """parts: [( (verts, faces), rgb )] -> one primitive + material per part."""
    blob = bytearray()
    views, accs, prims, mats = [], [], [], []

    def add_view(data):
        off = len(blob)
        blob.extend(data)
        while len(blob) % 4:
            blob.append(0)
        views.append({'buffer': 0, 'byteOffset': off, 'byteLength': len(data)})
        return len(views) - 1

    for mesh, rgb in parts:
        verts, faces = mesh
        pos = np.asarray(verts, np.float32)
        idx = np.asarray(faces, np.int64).reshape(-1).astype(np.uint32)
        if len(pos) == 0 or len(idx) == 0:
            continue
        pv = add_view(pos.tobytes())
        iv = add_view(idx.tobytes())
        accs.append({'bufferView': pv, 'componentType': 5126, 'count': int(len(pos)),
                     'type': 'VEC3',
                     'min': [float(x) for x in pos.min(0)],
                     'max': [float(x) for x in pos.max(0)]})
        pa = len(accs) - 1
        accs.append({'bufferView': iv, 'componentType': 5125, 'count': int(len(idx)),
                     'type': 'SCALAR'})
        ia = len(accs) - 1
        mats.append({'name': 'm%d' % len(mats), 'doubleSided': True,
                     'pbrMetallicRoughness': {
                         'baseColorFactor': [float(rgb[0]), float(rgb[1]), float(rgb[2]), 1.0],
                         'metallicFactor': 0.0, 'roughnessFactor': 0.85}})
        prims.append({'attributes': {'POSITION': pa}, 'indices': ia,
                      'material': len(mats) - 1, 'mode': 4})

    js = {'asset': {'version': '2.0', 'generator': 'Hh city props'},
          'scene': 0, 'scenes': [{'nodes': [0]}],
          'nodes': [{'mesh': 0, 'name': path.stem}],
          'meshes': [{'name': path.stem, 'primitives': prims}],
          'materials': mats, 'accessors': accs, 'bufferViews': views,
          'buffers': [{'byteLength': len(blob)}]}
    jb = json.dumps(js, separators=(',', ':')).encode('utf-8')
    while len(jb) % 4:
        jb += b' '
    bb = bytes(blob)
    while len(bb) % 4:
        bb += b'\x00'
    total = 12 + 8 + len(jb) + 8 + len(bb)
    out = bytearray(b'glTF')
    out += struct.pack('<II', 2, total)
    out += struct.pack('<II', len(jb), 0x4E4F534A) + jb
    out += struct.pack('<II', len(bb), 0x004E4942) + bb
    path.write_bytes(out)
    return len(out)


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    entries = []
    for name, fn in CITY:
        parts, height = fn()
        path = OUT / (name + '.glb')
        size = write_glb(path, parts)
        tris = sum(len(m[1]) for m, _ in parts)
        entries.append({'name': name,
                        'file': 'models/mint/city/%s.glb' % name,
                        'height': round(float(height), 3)})
        print('%-14s %7d B  %4d tris  %5.2f m  %d materials'
              % (name, size, tris, height, len(parts)))
    MANIFEST.parent.mkdir(parents=True, exist_ok=True)
    MANIFEST.write_text(json.dumps({'props': entries}, indent=2) + '\n', encoding='utf-8')
    print('wrote %s (%d props)' % (MANIFEST.relative_to(ROOT), len(entries)))


if __name__ == '__main__':
    main()
