#!/usr/bin/env python3
"""GLB -> PPMESH01 / PPPK0001 meshes, with each GLB's own textures baked into
the atlases the renderer already looks for:
  tex/human_pack_atlas.png and tex/vehicle_pack_atlas.png
"""
import base64, io, json, math, struct, sys
from pathlib import Path
import numpy as np
from PIL import Image
from scipy.spatial import cKDTree

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'app/src/main/assets'
MANIFEST = ASSETS / 'models/mint/manifest.json'
PROPS_MANIFEST = ROOT / 'mint_assets/props_manifest.json'
OVERRIDES = ROOT / 'tools/model_overrides.json'   # {"Model Name": yaw_degrees}
ATLAS, PAD, MAX_REPEAT = 2048, 8, 4
PEOPLE_FACES = (9000, 2500, 900)        # player / near / far; rebuilt on the CPU every frame
VEHICLE_FACES = (16000, 6000, 1800)     # LOD0..2
PROP_FACES = (3200, 1300, 480)          # street furniture: LOD0..2
CTYPE = {5120: 'i1', 5121: 'u1', 5122: '<i2', 5123: '<u2', 5125: '<u4', 5126: '<f4'}
NCOMP = {'SCALAR': 1, 'VEC2': 2, 'VEC3': 3, 'VEC4': 4, 'MAT4': 16}


class Glb:
    def __init__(self, path):
        data = Path(path).read_bytes()
        if data[:4] != b'glTF':
            raise ValueError('not a GLB')
        off, self.js, self.bin = 12, None, b''
        while off + 8 <= len(data):
            n, kind = struct.unpack_from('<II', data, off)
            chunk = data[off + 8:off + 8 + n]
            if kind == 0x4E4F534A:
                self.js = json.loads(chunk)
            elif kind == 0x004E4942:
                self.bin = chunk
            off += 8 + n
        bad = set(self.js.get('extensionsRequired', [])) & {
            'KHR_draco_mesh_compression', 'EXT_meshopt_compression'}
        if bad:
            raise ValueError(f'compressed GLB not supported: {sorted(bad)}')

    def view(self, i):
        bv = self.js['bufferViews'][i]
        s = bv.get('byteOffset', 0)
        return self.bin[s:s + bv['byteLength']], bv.get('byteStride')

    def acc(self, i):
        a = self.js['accessors'][i]
        if 'sparse' in a:
            raise ValueError('sparse accessor not supported')
        raw, stride = self.view(a['bufferView'])
        dt = np.dtype(CTYPE[a['componentType']])
        n, c = a['count'], NCOMP[a['type']]
        size = dt.itemsize * c
        stride = stride or size
        b = np.frombuffer(raw, np.uint8, offset=a.get('byteOffset', 0))
        rows = b[(np.arange(n) * stride)[:, None] + np.arange(size)]
        out = np.frombuffer(rows.tobytes(), dt).reshape(n, c)
        if a.get('normalized') and dt.kind in 'iu':
            out = np.maximum(out / np.iinfo(dt).max, -1.0)
        return out

    def image(self, tex_index):
        t = self.js['textures'][tex_index]
        src = t.get('extensions', {}).get('EXT_texture_webp', {}).get('source', t.get('source'))
        if src is None:
            return None
        im = self.js['images'][src]
        if 'bufferView' in im:
            raw = self.view(im['bufferView'])[0]
        elif im.get('uri', '').startswith('data:'):
            raw = base64.b64decode(im['uri'].split(',', 1)[1])
        else:
            print('  WARNING: external texture ignored')
            return None
        try:
            return Image.open(io.BytesIO(raw)).convert('RGB')
        except Exception as e:
            print(f'  WARNING: unreadable texture ({e}), using flat colour')
            return None


def local_matrix(n):
    if 'matrix' in n:
        return np.array(n['matrix'], float).reshape(4, 4).T
    x, y, z, w = n.get('rotation', [0, 0, 0, 1])
    r = np.array([[1 - 2*(y*y+z*z), 2*(x*y-z*w), 2*(x*z+y*w)],
                  [2*(x*y+z*w), 1 - 2*(x*x+z*z), 2*(y*z-x*w)],
                  [2*(x*z-y*w), 2*(y*z+x*w), 1 - 2*(x*x+y*y)]])
    m = np.eye(4)
    m[:3, :3] = r * np.array(n.get('scale', [1, 1, 1]))
    m[:3, 3] = n.get('translation', [0, 0, 0])
    return m


def normals_from_faces(v, f):
    fn = np.cross(v[f[:, 1]] - v[f[:, 0]], v[f[:, 2]] - v[f[:, 0]])
    n = np.zeros_like(v)
    for k in range(3):
        np.add.at(n, f[:, k], fn)
    return n / np.maximum(np.linalg.norm(n, axis=1, keepdims=True), 1e-12)


def material_of(glb, prim):
    m = glb.js.get('materials', [])
    m = m[prim['material']] if 'material' in prim else {}
    pbr = m.get('pbrMetallicRoughness', {})
    spec = m.get('extensions', {}).get('KHR_materials_pbrSpecularGlossiness', {})
    info = pbr.get('baseColorTexture') or spec.get('diffuseTexture')
    factor = pbr.get('baseColorFactor') or spec.get('diffuseFactor') or [1, 1, 1, 1]
    img = glb.image(info['index']) if info else None
    return img, np.array(factor[:3], float), info or {}


def load_parts(path):
    """List of parts: dict(v, n, uv (top-left origin), f, img, factor)."""
    g = Glb(path)
    nodes = g.js.get('nodes', [])
    world = {}

    def walk(i, parent):
        world[i] = parent @ local_matrix(nodes[i])
        for c in nodes[i].get('children', []):
            walk(c, world[i])

    children = {c for n in nodes for c in n.get('children', [])}
    scenes = g.js.get('scenes')
    roots = scenes[g.js.get('scene', 0)]['nodes'] if scenes else [i for i in range(len(nodes)) if i not in children]
    for r in roots:
        walk(r, np.eye(4))

    parts = []
    for i, mat in list(world.items()):
        node = nodes[i]
        if 'mesh' not in node:
            continue
        for prim in g.js['meshes'][node['mesh']]['primitives']:
            if prim.get('mode', 4) != 4:
                continue
            at = prim['attributes']
            v = g.acc(at['POSITION']).astype(float)
            f = (g.acc(prim['indices']).reshape(-1) if 'indices' in prim else np.arange(len(v))).astype(np.int64)
            f = f[:len(f) // 3 * 3].reshape(-1, 3)
            n = g.acc(at['NORMAL']).astype(float) if 'NORMAL' in at else normals_from_faces(v, f)
            img, factor, info = material_of(g, prim)
            tt = info.get('extensions', {}).get('KHR_texture_transform', {})
            key = f"TEXCOORD_{tt.get('texCoord', info.get('texCoord', 0))}"
            uv = g.acc(at[key]).astype(float) if key in at else np.zeros((len(v), 2))
            if tt:
                c, s = math.cos(tt.get('rotation', 0)), math.sin(tt.get('rotation', 0))
                uv = uv * tt.get('scale', [1, 1])
                uv = uv @ np.array([[c, -s], [s, c]]) + tt.get('offset', [0, 0])
            # Skinned meshes are posed by their joints, not by the mesh node.
            if 'skin' in node and 'JOINTS_0' in at:
                skin = g.js['skins'][node['skin']]
                ibm = (g.acc(skin['inverseBindMatrices']).reshape(-1, 4, 4).transpose(0, 2, 1)
                       if 'inverseBindMatrices' in skin else np.tile(np.eye(4), (len(skin['joints']), 1, 1)))
                jm = np.stack([world[j] @ ibm[k] for k, j in enumerate(skin['joints'])])
                w = g.acc(at['WEIGHTS_0']).astype(float)
                w = w / np.maximum(w.sum(1, keepdims=True), 1e-8)
                m = np.einsum('vk,vkij->vij', w, jm[g.acc(at['JOINTS_0']).astype(int)])
            else:
                m = np.broadcast_to(mat, (len(v), 4, 4))
            v = np.einsum('vij,vj->vi', m[:, :3, :3], v) + m[:, :3, 3]
            n = np.einsum('vij,vj->vi', np.linalg.pinv(m[:, :3, :3]).transpose(0, 2, 1), n)
            n /= np.maximum(np.linalg.norm(n, axis=1, keepdims=True), 1e-12)
            if np.linalg.det(mat[:3, :3]) < 0 and 'skin' not in node:
                f = f[:, ::-1]
            if len(f):
                parts.append(dict(v=v, n=n, uv=uv, f=f, img=img, factor=factor))
    if not parts:
        raise ValueError('no triangle geometry')
    return parts


def fit(parts, kind, yaw_deg, height=None):
    def bounds():
        a = np.concatenate([p['v'][np.unique(p['f'])] for p in parts])
        return a.min(0), a.max(0)

    lo, hi = bounds()
    if yaw_deg is None:   # vehicles must be long along Z (front/back needs an override)
        yaw_deg = 90 if kind == 'vehicles' and (hi - lo)[0] > (hi - lo)[2] else 0
    c, s = math.cos(math.radians(yaw_deg)), math.sin(math.radians(yaw_deg))
    r = np.array([[c, 0, s], [0, 1, 0], [-s, 0, c]])
    for p in parts:
        p['v'], p['n'] = p['v'] @ r.T, p['n'] @ r.T
    lo, hi = bounds()
    ext = hi - lo
    if kind == 'people':
        scale = 1.72 / max(ext[1], 1e-5)
    elif height:          # props carry their real-world height in the manifest
        scale = float(height) / max(ext[1], 1e-5)
    else:
        scale = 4.2 / max(ext[2], 1e-5)
    shift = np.array([(lo[0] + hi[0]) / 2, lo[1], (lo[2] + hi[2]) / 2])
    for p in parts:
        p['v'] = (p['v'] - shift) * scale


def bake_atlas(models):
    """One cell per part. Rewrites each part's UVs into atlas space."""
    parts = [p for m in models for p in m]
    grid = math.ceil(math.sqrt(len(parts)))
    cell = ATLAS // grid
    inner = cell - 2 * PAD
    if inner < 16:
        raise ValueError(f'too many materials for one atlas: {len(parts)}')
    atlas = Image.new('RGBA', (ATLAS, ATLAS), (128, 128, 128, 255))
    for i, p in enumerate(parts):
        used = p['uv'][np.unique(p['f'])]
        if p['img'] is None:
            tile = np.full((inner, inner, 3), 255.0)
            p['uv'] = np.full_like(p['uv'], 0.5)
        else:
            lo = np.floor(used.min(0) + 1e-4)
            span = np.maximum(np.ceil(used.max(0) - 1e-4) - lo, 1)
            if span.max() > MAX_REPEAT:
                print(f'  WARNING: texture repeats {span.max():.0f}x, clamped to {MAX_REPEAT}x')
                span = np.minimum(span, MAX_REPEAT)
            nx, ny = int(span[0]), int(span[1])
            one = p['img'].resize((max(inner // nx, 1), max(inner // ny, 1)), Image.LANCZOS)
            rep = Image.new('RGB', (one.width * nx, one.height * ny))
            for x in range(nx):
                for y in range(ny):
                    rep.paste(one, (x * one.width, y * one.height))
            tile = np.asarray(rep.resize((inner, inner), Image.LANCZOS), float)
            p['uv'] = np.clip((p['uv'] - lo) / span, 0, 1)
        # glTF factors are linear, the texture is sRGB
        tile = np.clip(tile * np.power(np.clip(p['factor'], 0, 1), 1 / 2.2), 0, 255).astype(np.uint8)
        padded = np.pad(tile, ((PAD, PAD), (PAD, PAD), (0, 0)), mode='edge')
        ox, oy = (i % grid) * cell, (i // grid) * cell
        atlas.paste(Image.fromarray(padded, 'RGB'), (ox, oy))
        p['uv'] = (np.array([ox + PAD, oy + PAD]) + p['uv'] * inner) / ATLAS
    return atlas


def simplify(part, target):
    """Decimate one part; UVs and normals are re-projected from the source surface."""
    v, f = part['v'], part['f']
    if len(f) <= target:
        return v, part['n'], part['uv'], f
    import fast_simplification
    wv, inv = np.unique(np.round(v, 5), axis=0, return_inverse=True)
    wf = inv.reshape(-1)[f]
    sv, sf = fast_simplification.simplify(wv.astype(np.float32), wf.astype(np.int32),
                                          target_reduction=float(1 - target / len(f)))
    sv, sf = sv.astype(float), sf.astype(np.int64)
    _, src = cKDTree(v[f].mean(1)).query(sv[sf].mean(1))
    tri = v[f[src]]
    e0, e1 = tri[:, 1] - tri[:, 0], tri[:, 2] - tri[:, 0]
    d00, d01, d11 = (e0*e0).sum(1), (e0*e1).sum(1), (e1*e1).sum(1)
    den = np.maximum(d00*d11 - d01*d01, 1e-18)
    out_v = sv[sf].reshape(-1, 3)
    d = sv[sf] - tri[:, None, 0]
    d20, d21 = (d * e0[:, None]).sum(2), (d * e1[:, None]).sum(2)
    b1 = (d11[:, None]*d20 - d01[:, None]*d21) / den[:, None]
    b2 = (d00[:, None]*d21 - d01[:, None]*d20) / den[:, None]
    bary = np.clip(np.stack([1 - b1 - b2, b1, b2], 2), 0, 1)
    bary /= np.maximum(bary.sum(2, keepdims=True), 1e-9)
    uv = np.einsum('tck,tkj->tcj', bary, part['uv'][f[src]]).reshape(-1, 2)
    n = np.einsum('tck,tkj->tcj', bary, part['n'][f[src]]).reshape(-1, 3)
    n /= np.maximum(np.linalg.norm(n, axis=1, keepdims=True), 1e-12)
    key = np.round(np.hstack([out_v, uv, n]), 5)
    _, first, remap = np.unique(key, axis=0, return_index=True, return_inverse=True)
    return out_v[first], n[first], uv[first], remap.reshape(-1).reshape(-1, 3)


def smooth_normals(v, n, f, crease=0.35):
    """Average normals across welded positions, keeping edges sharper than ~70 degrees."""
    _, weld = np.unique(np.round(v, 4), axis=0, return_inverse=True)
    weld = weld.reshape(-1)
    avg = normals_from_faces(v[np.unique(weld, return_index=True)[1]], weld[f])[weld]
    keep = (avg * n).sum(1) > crease
    return np.where(keep[:, None], avg, n)


def limb_weights(v):
    """Bone ids used by CharacterRig: 1/2 left/right arm, 3/4 left/right leg (+X is left)."""
    x, y = v[:, 0], v[:, 1]
    arm = (np.abs(x) > 0.21) & (y > 0.65) & (y < 1.45)
    leg = ~arm & (y < 0.92)
    bone = np.zeros(len(v), np.uint8)
    weight = np.zeros(len(v))
    bone[arm] = np.where(x[arm] > 0, 1, 2)
    weight[arm] = np.clip((np.abs(x[arm]) - 0.21) / 0.07, 0, 1)
    bone[leg] = np.where(x[leg] > 0, 3, 4)
    weight[leg] = np.clip((0.92 - y[leg]) / 0.16, 0, 1)
    return bone, np.round(weight * 255).astype(np.uint8)


def build_lod(parts, budget):
    total = sum(len(p['f']) for p in parts)
    vs, ns, uvs, fs, base = [], [], [], [], 0
    for p in parts:
        share = max(int(budget * len(p['f']) / total), 4)
        v, n, uv, f = simplify(p, share)
        n = smooth_normals(v, n, f)
        used, remap = np.unique(f, return_inverse=True)
        vs.append(v[used]); ns.append(n[used]); uvs.append(uv[used])
        fs.append(remap.reshape(-1, 3) + base)
        base += len(used)
    if base > 65535:
        raise ValueError(f'{base} vertices exceeds the 16-bit index limit')
    return np.concatenate(vs), np.concatenate(ns), np.concatenate(uvs), np.concatenate(fs).reshape(-1)


def write_lod(lod, human=False):
    v, n, uv, idx = lod
    rec = np.zeros(len(v), dtype=[('f', '<f4', 8), ('bone', 'u1'), ('weight', 'u1'), ('pad', '<u2')])
    rec['f'] = np.hstack([v, n, uv])
    if human:
        rec['bone'], rec['weight'] = limb_weights(v)
    else:
        rec['weight'] = 255
    return struct.pack('<II', len(v), len(idx)) + rec.tobytes() + idx.astype('<u2').tobytes()


def write_pack(path, models, human=False):
    out = bytearray(b'PPPK0001' + struct.pack('<I', len(models)))
    for lods in models:
        out += struct.pack('<I', len(lods))
        for lod in lods:
            out += write_lod(lod, human)
    path.write_bytes(out)


def write_colors(path, models, atlas):
    """Per-vertex RGB sampled from the baked atlas, so the renderer can shade
    GLB props with their real material colours and no texture binding."""
    px = np.asarray(atlas.convert('RGB'), np.uint8)
    h, w = px.shape[:2]
    out = bytearray(struct.pack('<I', len(models)))
    for lods in models:
        out += struct.pack('<I', len(lods))
        for v, n, uv, idx in lods:
            c = np.clip(uv, 0, 1)
            xs = np.clip((c[:, 0] * (w - 1)).astype(np.int64), 0, w - 1)
            ys = np.clip((c[:, 1] * (h - 1)).astype(np.int64), 0, h - 1)
            out += struct.pack('<I', len(v)) + px[ys, xs].tobytes()
    path.write_bytes(bytes(out))


def main():
    manifest = json.loads(MANIFEST.read_text(encoding='utf-8'))
    props = (json.loads(PROPS_MANIFEST.read_text(encoding='utf-8'))
             if PROPS_MANIFEST.is_file() else {'props': []})
    yaws = json.loads(OVERRIDES.read_text()) if OVERRIDES.is_file() else {}
    (ASSETS / 'tex').mkdir(parents=True, exist_ok=True)
    for group, budgets, pack, atlas_name in (
            ('people', PEOPLE_FACES, 'human_pack.pppack', 'human_pack_atlas.png'),
            ('vehicles', VEHICLE_FACES, 'vehicle_pack.pppack', 'vehicle_pack_atlas.png'),
            ('props', PROP_FACES, 'prop_pack.pppack', 'prop_pack_atlas.png')):
        recs = (props if group == 'props' else manifest).get(group, [])
        if not recs:
            print(f'{group}: no manifest entries, keeping the committed pack')
            continue
        models = []
        for rec in recs:
            try:
                parts = load_parts(ASSETS / rec['file'])
                fit(parts, group, yaws.get(rec['name']), rec.get('height'))
                models.append((rec, parts))
            except Exception as e:
                print(f"WARNING: skipped {rec['name']}: {e}")
        if not models:
            print(f'{group}: no usable GLB, keeping the committed pack')
            continue
        atlas = bake_atlas([p for _, p in models])
        atlas.save(ASSETS / 'tex' / atlas_name)
        lods = []
        for rec, parts in models:
            lods.append([build_lod(parts, b) for b in budgets])
            textured = sum(p['img'] is not None for p in parts)
            print(f"{group}: {rec['name']} parts={len(parts)} textured={textured} "
                  f"faces={[len(l[3]) // 3 for l in lods[-1]]}")
        write_pack(ASSETS / pack, lods, group == 'people')
        if group == 'people':
            (ASSETS / 'human_real.ppmesh').write_bytes(
                b'PPMESH01' + struct.pack('<I', 1) + write_lod(lods[0][0], True))
        if group == 'props':
            write_colors(ASSETS / 'prop_colors.bin', lods, atlas)
            print(f'props: {len(lods)} models -> {pack} + prop_colors.bin')
    print('Done')


if __name__ == '__main__':
    main()
