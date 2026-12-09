#!/usr/bin/env python3
"""Convert a licensed GLB vehicle into the game's PPPK0001 mesh pack.
The runtime format is: magic[8], model_count[u32], then per model lod_count[u32],
then per LOD vertex_count[u32], index_count[u32], vertices (9 little-endian f32),
indices (u16). Vertex layout: position3, normal3, uv2, runtime ignores extra? 36 bytes.
"""
import argparse, struct, sys
from pathlib import Path
import numpy as np
import trimesh

MAGIC=b'PPPK0001'

def flatten_scene(scene):
    meshes=[]
    for geom in scene.geometry.values():
        if isinstance(geom, trimesh.Trimesh) and len(geom.faces):
            m=geom.copy()
            if not m.is_winding_consistent: m.fix_normals()
            meshes.append(m)
    if not meshes: raise RuntimeError('GLB contains no triangle meshes')
    merged=trimesh.util.concatenate(meshes)
    merged.remove_unreferenced_vertices()
    return merged

def make_lod(mesh, ratio):
    if ratio >= .999 or len(mesh.faces) < 200: return mesh.copy()
    target=max(100, int(len(mesh.faces)*ratio))
    try:
        out=mesh.simplify_quadric_decimation(face_count=target)
        if out is not None and len(out.faces): return out
    except Exception as e:
        print(f'LOD simplification unavailable ({e}); retaining source mesh', file=sys.stderr)
    return mesh.copy()

def encode_mesh(mesh):
    mesh=mesh.copy(); mesh.remove_unreferenced_vertices()
    # Normalize around the vehicle origin; preserve proportions and put wheels near y=0.
    v=np.asarray(mesh.vertices,dtype=np.float64)
    lo=v.min(axis=0); hi=v.max(axis=0)
    center=(lo+hi)*.5
    span=max(float((hi-lo).max()),1e-6)
    v=(v-center)/span*4.2
    v[:,1]-=v[:,1].min()-0.12
    normals=np.asarray(mesh.vertex_normals,dtype=np.float32)
    uv=np.zeros((len(v),2),dtype=np.float32)
    try:
        if mesh.visual.uv is not None and len(mesh.visual.uv)==len(v): uv=np.asarray(mesh.visual.uv,dtype=np.float32)
    except Exception: pass
    if len(v)>65535: raise RuntimeError(f'mesh has {len(v)} vertices; split/decimate below 65535')
    faces=np.asarray(mesh.faces,dtype=np.uint16).reshape(-1)
    if len(faces)%3: raise RuntimeError('invalid triangle index buffer')
    chunks=[]
    for i in range(len(v)):
        chunks.append(struct.pack('<8f', *v[i], *normals[i], *uv[i]))
        # Runtime parser expects 36-byte vertices; final float stores material flags.
        chunks.append(struct.pack('<f', 0.0))
    verts=b''.join(chunks)
    inds=faces.astype('<u2',copy=False).tobytes()
    return struct.pack('<II',len(v),len(faces))+verts+inds

def main():
    ap=argparse.ArgumentParser(); ap.add_argument('model_dir'); ap.add_argument('assets_dir'); a=ap.parse_args()
    src=Path(a.model_dir); files=list(src.rglob('*.glb'))+list(src.rglob('*.gltf'))
    if not files: raise SystemExit('No .glb/.gltf vehicle model found in downloaded asset folder')
    mesh=flatten_scene(trimesh.load(files[0], force='scene'))
    if len(mesh.faces)<1000: print(f'Warning: source mesh is only {len(mesh.faces)} triangles',file=sys.stderr)
    lods=[make_lod(mesh,1.0),make_lod(mesh,.45),make_lod(mesh,.15)]
    if any(len(x.vertices)>65535 for x in lods):
        lods=[make_lod(mesh,.55),make_lod(mesh,.25),make_lod(mesh,.10)]
    data=[MAGIC,struct.pack('<I',1),struct.pack('<I',3)]
    for lod in lods: data.append(encode_mesh(lod))
    out=Path(a.assets_dir); out.mkdir(parents=True,exist_ok=True)
    (out/'vehicle_pack.pppack').write_bytes(b''.join(data))
    print(f'Wrote {out}/vehicle_pack.pppack: source={len(mesh.faces)} triangles; LOD={[len(x.faces) for x in lods]}')
if __name__=='__main__': main()
