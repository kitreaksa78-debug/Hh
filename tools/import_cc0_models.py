#!/usr/bin/env python3
"""
Downloads high-detail CC0 3D models (.glb) and CC0 PBR textures during
GitHub Actions builds, normalizes scale/orientation/LODs, and bakes them
into app/src/main/assets/models.ppmodels (VertexPBR binary format).

Usage:
  python3 tools/import_cc0_models.py \
      --out app/src/main/assets/models.ppmodels \
      --tex-dir app/src/main/assets/tex
"""

import argparse
import io
import json
import math
import os
import re
import struct
import sys
import urllib.error
import urllib.parse
import urllib.request
import zipfile
from typing import Dict, List, Optional, Tuple

try:
    import numpy as np
except ImportError:
    np = None

try:
    from PIL import Image
except ImportError:
    Image = None


USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

# Target dimensions (width X, height Y, length Z) in meters matching core_game / mesh_vehicles.
# Forward axis is +Z, Up is +Y, bottom sits at Y = 0.
TARGET_SLOTS = {
    "veh_suv":     {"size": (1.96, 1.72, 4.45), "keywords": ["suv", "jeep", "4x4", "offroad", "rover", "crossover"], "rotate_y": math.pi, "is_vehicle": True},
    "veh_sedan":   {"size": (1.84, 1.44, 4.35), "keywords": ["sedan", "saloon", "luxury car", "car"], "rotate_y": math.pi, "is_vehicle": True},
    "veh_sports":  {"size": (1.92, 1.28, 4.42), "keywords": ["sports car", "supercar", "coupe", "race car", "lamborghini", "ferrari", "porsche"], "rotate_y": math.pi, "is_vehicle": True},
    "veh_hatchback":{"size": (1.76, 1.46, 3.92), "keywords": ["hatchback", "compact car", "city car", "mini"], "rotate_y": math.pi, "is_vehicle": True},
    "veh_taxi":    {"size": (1.84, 1.48, 4.35), "keywords": ["taxi", "cab"], "rotate_y": math.pi, "is_vehicle": True},
    "veh_police":  {"size": (1.86, 1.52, 4.48), "keywords": ["police", "patrol", "cop"], "rotate_y": math.pi, "is_vehicle": True},
    "veh_pickup":  {"size": (1.96, 1.76, 4.85), "keywords": ["pickup", "truck_pickup", "ute"], "rotate_y": math.pi, "is_vehicle": True},
    "veh_bus":     {"size": (2.48, 3.05, 9.20), "keywords": ["bus", "coach", "transit"], "rotate_y": math.pi, "is_vehicle": True},
    "veh_truck":   {"size": (2.45, 3.15, 7.60), "keywords": ["truck", "lorry", "semi", "cargo", "delivery", "van"], "rotate_y": math.pi, "is_vehicle": True},
    "veh_moto":    {"size": (0.76, 1.12, 2.05), "keywords": ["motorcycle", "motorbike", "scooter", "vespa", "moped"], "rotate_y": math.pi, "is_vehicle": True},
    "prop_tree":   {"size": (3.60, 5.80, 3.60), "keywords": ["tree", "oak", "pine", "maple", "banyan"], "rotate_y": 0.0, "is_vehicle": False},
    "prop_palm":   {"size": (3.40, 6.40, 3.40), "keywords": ["palm", "coconut"], "rotate_y": 0.0, "is_vehicle": False},
    "prop_lamp":   {"size": (1.60, 6.40, 0.50), "keywords": ["street lamp", "streetlamp", "lamp post", "lamppost"], "rotate_y": 0.0, "is_vehicle": False},
    "prop_bench":  {"size": (1.80, 0.90, 0.70), "keywords": ["bench", "park bench"], "rotate_y": 0.0, "is_vehicle": False},
    "prop_barrier":{"size": (1.60, 0.95, 0.60), "keywords": ["barrier", "barricade", "roadblock"], "rotate_y": 0.0, "is_vehicle": False},
    "char_ped1":   {"size": (0.70, 1.74, 0.45), "keywords": ["realistic young asian woman", "walking pedestrian", "realistic woman", "realistic female"], "rotate_y": math.pi, "is_vehicle": False},
    "char_ped2":   {"size": (0.72, 1.76, 0.45), "keywords": ["realistic man", "businesswoman", "male character", "human figure"], "rotate_y": math.pi, "is_vehicle": False},
}

# Verified fallback direct CC0 / open GLB URLs if catalog matching misses a slot.
FALLBACK_GLB_URLS = {
    "veh_sedan": [
        "https://raw.githubusercontent.com/KhronosGroup/glTF-Sample-Assets/main/Models/CarConcept/glTF-Binary/CarConcept.glb",
        "https://raw.githubusercontent.com/kayquer/kit-cidade-lowpoly/main/models/carro.glb",
    ],
    "veh_suv": [
        "https://raw.githubusercontent.com/kayquer/kit-cidade-lowpoly/main/models/carro_eletrico.glb",
    ],
    "veh_bus": [
        "https://raw.githubusercontent.com/kayquer/kit-cidade-lowpoly/main/models/onibus.glb",
    ],
    "veh_sports": [
        "https://raw.githubusercontent.com/mrdoob/three.js/dev/examples/models/gltf/ferrari.glb",
    ],
    "veh_truck": [
        "https://raw.githubusercontent.com/KhronosGroup/glTF-Sample-Assets/main/Models/CesiumMilkTruck/glTF-Binary/CesiumMilkTruck.glb",
        "https://raw.githubusercontent.com/kayquer/kit-cidade-lowpoly/main/models/caminhao_pipa.glb",
    ],
    "char_ped1": [
        "https://raw.githubusercontent.com/mrdoob/three.js/dev/examples/models/gltf/Soldier.glb",
    ],
}

AMBIENTCG_PACKS = {
    "road": ("https://ambientcg.com/get?file=Asphalt006_1K-JPG.zip", "asphalt_albedo.png", "asphalt_normal.png", "pbr_surface.png"),
    "car": ("https://ambientcg.com/get?file=Metal032_1K-JPG.zip", None, "car_normal.png", "car_roughness.png"),
    "human": ("https://ambientcg.com/get?file=Fabric030_1K-JPG.zip", None, "human_normal.png", "human_roughness.png"),
    "grass": ("https://ambientcg.com/get?file=Grass001_1K-JPG.zip", "grass_albedo.png", None, None),
}


def fetch_bytes(url: str, timeout: int = 20) -> Optional[bytes]:
    try:
        req = urllib.request.Request(url, headers={
            "User-Agent": USER_AGENT,
            "Accept": "*/*",
            "Accept-Language": "en-US,en;q=0.9",
        })
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.read()
    except Exception as exc:
        print(f"  [warn] fetch failed ({url}): {exc}", file=sys.stderr)
        return None


def fetch_glb_smart(url: str, timeout: int = 25) -> Optional[bytes]:
    data = fetch_bytes(url, timeout=timeout)
    if not data:
        return None
    if len(data) > 64 and data[:4] == b"glTF":
        return data
    # If server returned an HTML/JSON wrapper (e.g. mint.gg page), extract embedded .glb URL
    try:
        head = data[:250000].decode("utf-8", errors="ignore")
        matches = re.findall(r"""(https?://[^"'\s<>]+\.glb(?:\?[^"'\s<>]*)?|/[^"'\s<>]+\.glb(?:\?[^"'\s<>]*)?)""", head, re.I)
        for m in matches:
            sub_url = urllib.parse.urljoin(url, m)
            if sub_url == url:
                continue
            sub = fetch_bytes(sub_url, timeout=timeout)
            if sub and len(sub) > 64 and sub[:4] == b"glTF":
                print(f"  -> resolved embedded GLB: {sub_url} ({len(sub)} bytes)")
                return sub
        print(f"  [info] non-GLB response from {url} ({len(data)} bytes, starts={data[:24]!r})")
    except Exception:
        pass
    return None


def mat4_identity() -> List[float]:
    return [1, 0, 0, 0,
            0, 1, 0, 0,
            0, 0, 1, 0,
            0, 0, 0, 1]


def mat4_mul(a: List[float], b: List[float]) -> List[float]:
    # Column-major 4x4 multiplication (glTF convention)
    out = [0.0] * 16
    for col in range(4):
        for row in range(4):
            out[col * 4 + row] = (
                a[0 * 4 + row] * b[col * 4 + 0] +
                a[1 * 4 + row] * b[col * 4 + 1] +
                a[2 * 4 + row] * b[col * 4 + 2] +
                a[3 * 4 + row] * b[col * 4 + 3]
            )
    return out


def mat4_from_trs(t, r, s) -> List[float]:
    tx, ty, tz = t
    qx, qy, qz, qw = r
    sx, sy, sz = s
    xx, yy, zz = qx * qx, qy * qy, qz * qz
    xy, xz, yz = qx * qy, qx * qz, qy * qz
    wx, wy, wz = qw * qx, qw * qy, qw * qz
    return [
        (1.0 - 2.0 * (yy + zz)) * sx, (2.0 * (xy + wz)) * sx,       (2.0 * (xz - wy)) * sx,       0.0,
        (2.0 * (xy - wz)) * sy,       (1.0 - 2.0 * (xx + zz)) * sy, (2.0 * (yz + wx)) * sy,       0.0,
        (2.0 * (xz + wy)) * sz,       (2.0 * (yz - wx)) * sz,       (1.0 - 2.0 * (xx + yy)) * sz, 0.0,
        tx,                           ty,                           tz,                           1.0,
    ]


def transform_point(m: List[float], p: Tuple[float, float, float]) -> Tuple[float, float, float]:
    x, y, z = p
    return (
        m[0] * x + m[4] * y + m[8] * z + m[12],
        m[1] * x + m[5] * y + m[9] * z + m[13],
        m[2] * x + m[6] * y + m[10] * z + m[14],
    )


def transform_dir(m: List[float], d: Tuple[float, float, float]) -> Tuple[float, float, float]:
    x, y, z = d
    nx = m[0] * x + m[4] * y + m[8] * z
    ny = m[1] * x + m[5] * y + m[9] * z
    nz = m[2] * x + m[6] * y + m[10] * z
    ln = math.sqrt(nx * nx + ny * ny + nz * nz)
    if ln < 1e-8:
        return (0.0, 1.0, 0.0)
    return (nx / ln, ny / ln, nz / ln)


def read_accessor(gltf: dict, bin_blob: bytes, acc_idx: int) -> List[Tuple[float, ...]]:
    acc = gltf["accessors"][acc_idx]
    bv_idx = acc.get("bufferView")
    count = acc["count"]
    comp_type = acc["componentType"]
    acc_type = acc["type"]
    ncomp = {"SCALAR": 1, "VEC2": 2, "VEC3": 3, "VEC4": 4, "MAT4": 16}[acc_type]
    fmt_map = {5120: "b", 5121: "B", 5122: "h", 5123: "H", 5125: "I", 5126: "f"}
    comp_size = {5120: 1, 5121: 1, 5122: 2, 5123: 2, 5125: 4, 5126: 4}[comp_type]
    norm = acc.get("normalized", False)

    if bv_idx is None:
        return [(0.0,) * ncomp] * count

    bv = gltf["bufferViews"][bv_idx]
    offset = bv.get("byteOffset", 0) + acc.get("byteOffset", 0)
    stride = bv.get("byteStride") or (comp_size * ncomp)
    ch = fmt_map[comp_type]
    scale = 1.0
    if norm:
        if comp_type == 5121:
            scale = 1.0 / 255.0
        elif comp_type == 5123:
            scale = 1.0 / 65535.0
        elif comp_type == 5120:
            scale = 1.0 / 127.0
        elif comp_type == 5122:
            scale = 1.0 / 32767.0

    out = []
    unpack_fmt = "<" + ch * ncomp
    for i in range(count):
        pos = offset + i * stride
        vals = struct.unpack_from(unpack_fmt, bin_blob, pos)
        if norm:
            vals = tuple(v * scale for v in vals)
        out.append(vals)
    return out


def sample_embedded_texture_avg(gltf: dict, bin_blob: bytes, tex_idx: int) -> Optional[Tuple[float, float, float]]:
    if Image is None:
        return None
    try:
        tex = gltf["textures"][tex_idx]
        img_info = gltf["images"][tex["source"]]
        bv_idx = img_info.get("bufferView")
        if bv_idx is None:
            return None
        bv = gltf["bufferViews"][bv_idx]
        off = bv.get("byteOffset", 0)
        ln = bv["byteLength"]
        im = Image.open(io.BytesIO(bin_blob[off:off + ln])).convert("RGB").resize((8, 8))
        px = list(im.convert('RGB').resize((8, 8)).getdata()) if False else list(zip(*[iter(im.tobytes())]*3))
        r = sum(p[0] for p in px) / (len(px) * 255.0)
        g = sum(p[1] for p in px) / (len(px) * 255.0)
        b = sum(p[2] for p in px) / (len(px) * 255.0)
        return (r, g, b)
    except Exception:
        return None


def parse_glb(glb_bytes: bytes, strip_wheel_nodes: bool = False):
    """
    Parses a glTF 2.0 .glb binary and returns:
      (vertices_list, indices_list, stripped_wheels_bool)
    Each vertex is a 15-float tuple matching pp::VertexPBR:
      (px, py, pz, nx, ny, nz, u, v, r, g, b, rough, metal, ao, emissive)
    """
    if len(glb_bytes) < 20 or glb_bytes[:4] != b"glTF":
        raise ValueError("Not a valid GLB file")
    version, total_len = struct.unpack_from("<II", glb_bytes, 4)
    if version != 2:
        raise ValueError(f"Unsupported glTF version {version}")

    pos = 12
    json_chunk = None
    bin_chunk = b""
    while pos + 8 <= len(glb_bytes):
        clen, ctype = struct.unpack_from("<II", glb_bytes, pos)
        pos += 8
        cdata = glb_bytes[pos:pos + clen]
        pos += clen
        if ctype == 0x4E4F534A:  # JSON
            json_chunk = json.loads(cdata.decode("utf-8"))
        elif ctype == 0x004E4942:  # BIN
            bin_chunk = cdata

    if json_chunk is None:
        raise ValueError("GLB missing JSON chunk")

    gltf = json_chunk
    nodes = gltf.get("nodes", [])
    meshes = gltf.get("meshes", [])
    materials = gltf.get("materials", [])
    scenes = gltf.get("scenes", [])
    scene_idx = gltf.get("scene", 0)
    root_nodes = scenes[scene_idx].get("nodes", []) if scenes else list(range(len(nodes)))

    tex_avg_cache: Dict[int, Optional[Tuple[float, float, float]]] = {}

    def get_mat_props(mat_idx: Optional[int]):
        r, g, b = 0.75, 0.75, 0.75
        rough, metal, ao, emissive = 0.55, 0.15, 0.96, 0.0
        if mat_idx is not None and 0 <= mat_idx < len(materials):
            m = materials[mat_idx]
            pbr = m.get("pbrMetallicRoughness", {})
            bc = pbr.get("baseColorFactor", [0.85, 0.85, 0.85, 1.0])
            r, g, b = float(bc[0]), float(bc[1]), float(bc[2])
            if "baseColorTexture" in pbr:
                tidx = pbr["baseColorTexture"]["index"]
                if tidx not in tex_avg_cache:
                    tex_avg_cache[tidx] = sample_embedded_texture_avg(gltf, bin_chunk, tidx)
                avg = tex_avg_cache[tidx]
                if avg is not None:
                    r *= avg[0]
                    g *= avg[1]
                    b *= avg[2]
            rough = float(pbr.get("roughnessFactor", 0.55))
            metal = float(pbr.get("metallicFactor", 0.10))
            ef = m.get("emissiveFactor", [0.0, 0.0, 0.0])
            emissive = max(float(ef[0]), float(ef[1]), float(ef[2])) * 1.5
        return (r, g, b, max(0.04, min(1.0, rough)), max(0.0, min(1.0, metal)), ao, min(4.0, emissive))

    vertices: List[Tuple[float, ...]] = []
    indices: List[int] = []
    stripped_wheels = False
    wheel_re = re.compile(r"(wheel|tire|tyre|rim)", re.IGNORECASE)

    def visit_node(n_idx: int, parent_mat: List[float]):
        nonlocal stripped_wheels
        node = nodes[n_idx]
        name = node.get("name", "")
        if strip_wheel_nodes and name and wheel_re.search(name):
            stripped_wheels = True
            return

        if "matrix" in node:
            local_mat = [float(v) for v in node["matrix"]]
        else:
            t = node.get("translation", [0.0, 0.0, 0.0])
            r = node.get("rotation", [0.0, 0.0, 0.0, 1.0])
            s = node.get("scale", [1.0, 1.0, 1.0])
            local_mat = mat4_from_trs(t, r, s)
        world_mat = mat4_mul(parent_mat, local_mat)

        if "mesh" in node:
            mesh = meshes[node["mesh"]]
            for prim in mesh.get("primitives", []):
                mode = prim.get("mode", 4)
                if mode != 4:  # TRIANGLES only
                    continue
                attrs = prim.get("attributes", {})
                if "POSITION" not in attrs:
                    continue
                positions = read_accessor(gltf, bin_chunk, attrs["POSITION"])
                normals = read_accessor(gltf, bin_chunk, attrs["NORMAL"]) if "NORMAL" in attrs else None
                uvs = read_accessor(gltf, bin_chunk, attrs["TEXCOORD_0"]) if "TEXCOORD_0" in attrs else None
                colors = read_accessor(gltf, bin_chunk, attrs["COLOR_0"]) if "COLOR_0" in attrs else None

                if "indices" in prim:
                    raw_idx = read_accessor(gltf, bin_chunk, prim["indices"])
                    prim_idx = [int(v[0]) for v in raw_idx]
                else:
                    prim_idx = list(range(len(positions)))

                mr, mg, mb, rough, metal, ao, emissive = get_mat_props(prim.get("material"))
                base_v = len(vertices)

                # Transform positions & normals
                t_pos = [transform_point(world_mat, (p[0], p[1], p[2])) for p in positions]
                if normals is not None:
                    t_norm = [transform_dir(world_mat, (n[0], n[1], n[2])) for n in normals]
                else:
                    t_norm = [(0.0, 1.0, 0.0)] * len(t_pos)
                    # Compute flat/accumulated normals from triangles
                    acc_n = [[0.0, 0.0, 0.0] for _ in range(len(t_pos))]
                    for i in range(0, len(prim_idx) - 2, 3):
                        ia, ib, ic = prim_idx[i], prim_idx[i + 1], prim_idx[i + 2]
                        pa, pb, pc = t_pos[ia], t_pos[ib], t_pos[ic]
                        ux, uy, uz = pb[0] - pa[0], pb[1] - pa[1], pb[2] - pa[2]
                        vx, vy, vz = pc[0] - pa[0], pc[1] - pa[1], pc[2] - pa[2]
                        fnx = uy * vz - uz * vy
                        fny = uz * vx - ux * vz
                        fnz = ux * vy - uy * vx
                        for k in (ia, ib, ic):
                            acc_n[k][0] += fnx
                            acc_n[k][1] += fny
                            acc_n[k][2] += fnz
                    for k, (nx, ny, nz) in enumerate(acc_n):
                        ln = math.sqrt(nx * nx + ny * ny + nz * nz)
                        t_norm[k] = (nx / ln, ny / ln, nz / ln) if ln > 1e-8 else (0.0, 1.0, 0.0)

                for i in range(len(t_pos)):
                    px, py, pz = t_pos[i]
                    nx, ny, nz = t_norm[i]
                    u, v = (float(uvs[i][0]), float(uvs[i][1])) if uvs else (0.0, 0.0)
                    cr, cg, cb = mr, mg, mb
                    if colors is not None:
                        cr *= float(colors[i][0])
                        cg *= float(colors[i][1])
                        cb *= float(colors[i][2])
                    vertices.append((px, py, pz, nx, ny, nz, u, v, cr, cg, cb, rough, metal, ao, emissive))

                for idx in prim_idx:
                    indices.append(base_v + idx)

        for child in node.get("children", []):
            visit_node(child, world_mat)

    for rn in root_nodes:
        visit_node(rn, mat4_identity())

    return vertices, indices, stripped_wheels


def normalize_mesh(vertices: List[Tuple[float, ...]], target_size: Tuple[float, float, float],
                   rotate_y: float) -> Tuple[List[Tuple[float, ...]], Tuple[float, float, float], Tuple[float, float, float]]:
    if not vertices:
        return [], (0.0, 0.0, 0.0), (0.0, 0.0, 0.0)

    c_rot = math.cos(rotate_y)
    s_rot = math.sin(rotate_y)

    rot_verts = []
    min_x = min_y = min_z = 1e9
    max_x = max_y = max_z = -1e9
    for v in vertices:
        px, py, pz, nx, ny, nz = v[0], v[1], v[2], v[3], v[4], v[5]
        rpx = px * c_rot + pz * s_rot
        rpz = -px * s_rot + pz * c_rot
        rnx = nx * c_rot + nz * s_rot
        rnz = -nx * s_rot + nz * c_rot
        min_x = min(min_x, rpx); max_x = max(max_x, rpx)
        min_y = min(min_y, py);  max_y = max(max_y, py)
        min_z = min(min_z, rpz); max_z = max(max_z, rpz)
        rot_verts.append((rpx, py, rpz, rnx, ny, rnz) + v[6:])

    cur_w = max(1e-4, max_x - min_x)
    cur_h = max(1e-4, max_y - min_y)
    cur_l = max(1e-4, max_z - min_z)
    tw, th, tl = target_size
    scale = min(tw / cur_w, th / cur_h, tl / cur_l)

    cx = 0.5 * (min_x + max_x)
    cz = 0.5 * (min_z + max_z)

    norm_verts = []
    bmin = [1e9, 1e9, 1e9]
    bmax = [-1e9, -1e9, -1e9]
    for v in rot_verts:
        px = (v[0] - cx) * scale
        py = (v[1] - min_y) * scale
        pz = (v[2] - cz) * scale
        bmin[0] = min(bmin[0], px); bmax[0] = max(bmax[0], px)
        bmin[1] = min(bmin[1], py); bmax[1] = max(bmax[1], py)
        bmin[2] = min(bmin[2], pz); bmax[2] = max(bmax[2], pz)
        norm_verts.append((px, py, pz) + v[3:])

    return norm_verts, tuple(bmin), tuple(bmax)


def decimate_grid(vertices: List[Tuple[float, ...]], indices: List[int],
                  bmin: Tuple[float, float, float], bmax: Tuple[float, float, float],
                  grid_res: int) -> Tuple[List[Tuple[float, ...]], List[int]]:
    """Fast spatial vertex-clustering LOD generator."""
    if len(indices) // 3 <= 48:
        return vertices, indices

    dx = max(1e-4, bmax[0] - bmin[0])
    dy = max(1e-4, bmax[1] - bmin[1])
    dz = max(1e-4, bmax[2] - bmin[2])

    cell_map: Dict[Tuple[int, int, int], int] = {}
    new_verts: List[Tuple[float, ...]] = []
    remap = [0] * len(vertices)

    for i, v in enumerate(vertices):
        gx = min(grid_res - 1, max(0, int(((v[0] - bmin[0]) / dx) * grid_res)))
        gy = min(grid_res - 1, max(0, int(((v[1] - bmin[1]) / dy) * grid_res)))
        gz = min(grid_res - 1, max(0, int(((v[2] - bmin[2]) / dz) * grid_res)))
        key = (gx, gy, gz)
        if key not in cell_map:
            cell_map[key] = len(new_verts)
            new_verts.append(v)
        remap[i] = cell_map[key]

    new_idx: List[int] = []
    for i in range(0, len(indices) - 2, 3):
        a = remap[indices[i]]
        b = remap[indices[i + 1]]
        c = remap[indices[i + 2]]
        if a != b and b != c and a != c:
            new_idx.extend((a, b, c))

    if len(new_idx) < 12:
        return vertices, indices
    return new_verts, new_idx


def build_lods(vertices, indices, bmin, bmax):
    # Cap LOD0 at ~12,000 tris for smooth 60 FPS on 8GB Android phones
    tri_count = len(indices) // 3
    if tri_count > 12000:
        lod0_v, lod0_i = decimate_grid(vertices, indices, bmin, bmax, 42)
    else:
        lod0_v, lod0_i = vertices, indices

    lod1_v, lod1_i = decimate_grid(lod0_v, lod0_i, bmin, bmax, 24)
    lod2_v, lod2_i = decimate_grid(lod0_v, lod0_i, bmin, bmax, 14)
    lod3_v, lod3_i = decimate_grid(lod0_v, lod0_i, bmin, bmax, 8)
    return [(lod0_v, lod0_i), (lod1_v, lod1_i), (lod2_v, lod2_i), (lod3_v, lod3_i)]


def write_ppmodels(out_path: str, entries: List[dict]):
    os.makedirs(os.path.dirname(os.path.abspath(out_path)), exist_ok=True)
    with open(out_path, "wb") as f:
        f.write(b"PPMD")
        f.write(struct.pack("<II", 1, len(entries)))
        for e in entries:
            name_bytes = e["name"].encode("utf-8")[:31]
            name_padded = name_bytes + b"\x00" * (32 - len(name_bytes))
            flags = 1 if e["has_baked_wheels"] else 0
            lods = e["lods"]
            f.write(name_padded)
            f.write(struct.pack("<BBH", flags, len(lods), 0))
            f.write(struct.pack("<3f3f", *e["bmin"], *e["bmax"]))
            for lv, li in lods:
                f.write(struct.pack("<II", len(lv), len(li)))
                for v in lv:
                    f.write(struct.pack("<15f", *v))
                if li:
                    f.write(struct.pack(f"<{len(li)}I", *li))


def write_pptex(path: str, img_rgb_or_rgba: "Image.Image"):
    w, h = img_rgb_or_rgba.size
    rgba = img_rgb_or_rgba.convert("RGBA").tobytes()
    with open(path, "wb") as f:
        f.write(b"PPTX")
        f.write(struct.pack("<II", w, h))
        f.write(rgba)


def fetch_ambientcg_pbr(tex_dir: str):
    if Image is None:
        return
    os.makedirs(tex_dir, exist_ok=True)
    for pack_name, (url, albedo_fn, norm_fn, rough_fn) in AMBIENTCG_PACKS.items():
        print(f"[cc0] Fetching AmbientCG {pack_name} PBR maps (Albedo/Normal/Roughness)...")
        zbytes = fetch_bytes(url, timeout=25)
        if not zbytes:
            continue
        try:
            with zipfile.ZipFile(io.BytesIO(zbytes)) as zf:
                col_img = norm_img = rough_img = ao_img = None
                for name in zf.namelist():
                    low = name.lower()
                    if not low.endswith(".jpg"):
                        continue
                    if "color" in low and albedo_fn:
                        col_img = Image.open(io.BytesIO(zf.read(name))).convert("RGBA").resize((512, 512))
                    elif "normalgl" in low and norm_fn:
                        norm_img = Image.open(io.BytesIO(zf.read(name))).convert("RGB").resize((512, 512))
                    elif "roughness" in low and rough_fn:
                        rough_img = Image.open(io.BytesIO(zf.read(name))).convert("L").resize((512, 512))
                    elif "ambientocclusion" in low and rough_fn:
                        ao_img = Image.open(io.BytesIO(zf.read(name))).convert("L").resize((512, 512))
                if col_img is not None and albedo_fn:
                    col_img.save(os.path.join(tex_dir, albedo_fn))
                    print(f"  -> wrote {albedo_fn} (512x512)")
                if norm_img is not None and norm_fn:
                    norm_rgba = Image.merge("RGBA", (*norm_img.split(), Image.new("L", (512, 512), 128)))
                    norm_rgba.save(os.path.join(tex_dir, norm_fn))
                    print(f"  -> wrote {norm_fn} (512x512)")
                if rough_img is not None and rough_fn:
                    ao = ao_img if ao_img is not None else Image.new("L", (512, 512), 240)
                    surf_rgba = Image.merge("RGBA", (rough_img, ao, rough_img, Image.new("L", (512, 512), 255)))
                    surf_rgba.save(os.path.join(tex_dir, rough_fn))
                    print(f"  -> wrote {rough_fn} (512x512)")
        except Exception as exc:
            print(f"  [warn] AmbientCG {pack_name} parse failed: {exc}", file=sys.stderr)


def _collect_glb_records(obj, out_list):
    if isinstance(obj, dict):
        glb_val = None
        for k in ("glbUrl", "glb_url", "glb", "downloadUrl", "url", "file", "path"):
            v = obj.get(k)
            if isinstance(v, str) and ".glb" in v.lower():
                glb_val = v.strip()
                break
        if not glb_val:
            slug = obj.get("slug") or obj.get("id")
            if isinstance(slug, str) and slug and not slug.startswith("http") and " " not in slug:
                # mint.gg catalog.json entries use slug -> https://mint.gg/free-3d-models/<slug>?download=glb
                if any(k in obj for k in ("style", "category", "triangles", "title", "name")):
                    glb_val = f"https://mint.gg/free-3d-models/{slug.strip('/')}?download=glb"
        if glb_val:
            if glb_val.startswith("/"):
                glb_val = "https://mint.gg" + glb_val
            elif not glb_val.startswith("http"):
                glb_val = "https://raw.githubusercontent.com/mintdotgg/free-3d-models/main/" + glb_val.lstrip("./")
            label = " ".join(str(obj.get(k, "")) for k in ("name", "title", "slug", "style", "category", "id"))
            tags = obj.get("tags", [])
            if isinstance(tags, list):
                label += " " + " ".join(str(t) for t in tags)
            label += " " + os.path.basename(glb_val.split("?")[0])
            out_list.append((label.lower(), glb_val))
        for v in obj.values():
            _collect_glb_records(v, out_list)
    elif isinstance(obj, list):
        for item in obj:
            _collect_glb_records(item, out_list)


def _fetch_github_repo_glbs(owner_repo: str) -> List[Tuple[str, str]]:
    api_url = f"https://api.github.com/repos/{owner_repo}/git/trees/main?recursive=1"
    raw = fetch_bytes(api_url, timeout=20)
    if not raw:
        return []
    try:
        tree = json.loads(raw.decode("utf-8")).get("tree", [])
        out = []
        for node in tree:
            p = node.get("path", "")
            if p.lower().endswith(".glb"):
                raw_url = f"https://raw.githubusercontent.com/{owner_repo}/main/{urllib.parse.quote(p)}"
                out.append((p.lower().replace("/", " ").replace("_", " ").replace("-", " "), raw_url))
        return out
    except Exception:
        return []


def pick_urls_from_mintdotgg() -> Dict[str, List[str]]:
    import urllib.parse
    picked: Dict[str, List[str]] = {k: [] for k in TARGET_SLOTS}
    records: List[Tuple[str, str]] = []

    url = "https://raw.githubusercontent.com/mintdotgg/free-3d-models/main/catalog.json"
    print(f"[cc0] Fetching model catalog from {url} ...")
    raw = fetch_bytes(url, timeout=20)
    if raw:
        try:
            catalog = json.loads(raw.decode("utf-8"))
            _collect_glb_records(catalog, records)
            print(f"[cc0] Found {len(records)} GLB entries in mint.gg catalog.json")
        except Exception as exc:
            print(f"  [warn] catalog.json parse failed: {exc}", file=sys.stderr)

    # Verified mint.gg realistic CC0 GLB direct downloads
    records.extend([
        ("realistic modern car sedan", "https://mint.gg/free-3d-models/realistic-modern-car?download=glb"),
        ("realistic white car sedan", "https://mint.gg/free-3d-models/white-car?download=glb"),
        ("realistic human pedestrian man", "https://mint.gg/free-3d-models/realistic-man?download=glb"),
        ("realistic human pedestrian", "https://mint.gg/free-3d-models/realistic-human?download=glb"),
    ])
    for repo in ("mintdotgg/free-3d-models", "kayquer/kit-cidade-lowpoly"):
        repo_glbs = _fetch_github_repo_glbs(repo)
        if repo_glbs:
            print(f"[cc0] Discovered {len(repo_glbs)} GLB files in {repo}")
            records.extend(repo_glbs)

    def _score_record(rec):
        lbl = rec[0]
        sc = 0
        if "realistic" in lbl: sc -= 10
        if "cartoon" in lbl or "toy" in lbl or "low poly" in lbl or "low-poly" in lbl: sc += 10
        return sc
    records.sort(key=_score_record)

    for label, glb_url in records:
        for slot, cfg in TARGET_SLOTS.items():
            if len(picked[slot]) >= 3:
                continue
            if any(kw in label for kw in cfg["keywords"]):
                if glb_url not in picked[slot]:
                    picked[slot].append(glb_url)
    return picked


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True, help="Output models.ppmodels path")
    ap.add_argument("--tex-dir", default="", help="Optional texture output directory")
    ap.add_argument("--local-glb", action="append", default=[], help="slot=path.glb for offline testing")
    args = ap.parse_args()

    local_overrides: Dict[str, str] = {}
    for spec in args.local_glb:
        if "=" in spec:
            k, p = spec.split("=", 1)
            local_overrides[k.strip()] = p.strip()

    catalog_urls = {} if local_overrides else pick_urls_from_mintdotgg()
    entries = []

    for slot, cfg in TARGET_SLOTS.items():
        glb_bytes = None
        if slot in local_overrides:
            with open(local_overrides[slot], "rb") as f:
                glb_bytes = f.read()
        else:
            candidates = catalog_urls.get(slot, []) + FALLBACK_GLB_URLS.get(slot, [])
            for u in candidates:
                print(f"[cc0] {slot}: downloading {u}")
                glb_bytes = fetch_glb_smart(u, timeout=25)
                if glb_bytes and len(glb_bytes) > 64 and glb_bytes[:4] == b"glTF":
                    break
                glb_bytes = None

        if not glb_bytes:
            continue

        try:
            verts, idx, stripped = parse_glb(glb_bytes, strip_wheel_nodes=cfg["is_vehicle"])
            if not verts or not idx:
                continue
            norm_v, bmin, bmax = normalize_mesh(verts, cfg["size"], cfg["rotate_y"])
            lods = build_lods(norm_v, idx, bmin, bmax)
            # If it's a vehicle and no wheel nodes were stripped, wheels are baked in the mesh
            has_baked_wheels = cfg["is_vehicle"] and (not stripped)
            entries.append({
                "name": slot,
                "has_baked_wheels": has_baked_wheels,
                "bmin": bmin,
                "bmax": bmax,
                "lods": lods,
            })
            print(f"  -> {slot}: LOD0={len(lods[0][1])//3} tris, LOD3={len(lods[3][1])//3} tris, bakedWheels={has_baked_wheels}")
        except Exception as exc:
            print(f"  [warn] failed processing {slot}: {exc}", file=sys.stderr)

    if entries:
        write_ppmodels(args.out, entries)
        print(f"[cc0] Wrote {len(entries)} high-detail models to {args.out} ({os.path.getsize(args.out)} bytes)")
    else:
        print("[cc0] No external models downloaded; engine will use built-in procedural PBR meshes.")

    if args.tex_dir and not local_overrides:
        fetch_ambientcg_pbr(args.tex_dir)


if __name__ == "__main__":
    main()
