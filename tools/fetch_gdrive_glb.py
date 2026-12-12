#!/usr/bin/env python3
"""
Automatically download glTF/GLB models from a public Google Drive folder
(default: Quaternius folder 1IV3bXHzkNvuNWFHPi4KPx-G4ghuxIuT-), convert .gltf
to binary .glb if needed, and register them in app/src/main/assets/models/mint/manifest.json.
"""
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
from pathlib import Path
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parents[1]
MINT_DIR = ROOT / "app/src/main/assets/models/mint"
MANIFEST_PATH = MINT_DIR / "manifest.json"
DEFAULT_FOLDER_ID = "1IV3bXHzkNvuNWFHPi4KPx-G4ghuxIuT-"
MAX_GDRIVE_MODELS = 80
MAX_TOTAL_BYTES = 35 * 1024 * 1024


def find_gltf_subfolder_id(root_folder_id: str) -> str:
    """Try to locate the 'glTF' subfolder ID so we skip Blends/FBX/OBJ."""
    url = f"https://drive.google.com/embeddedfolderview?id={root_folder_id}#list"
    try:
        req = Request(url, headers={"User-Agent": "Mozilla/5.0"})
        html = urlopen(req, timeout=20).read().decode("utf-8", errors="replace")
        # Look for folder links with 'glTF' label nearby
        for m in re.finditer(r'href="https://drive\.google\.com/drive/(?:u/\d+/)?folders/([A-Za-z0-9_-]{15,})[^"]*"[^>]*>([^<]*)<', html, re.I):
            fid, label = m.group(1), m.group(2).strip().lower()
            if fid != root_folder_id and ("gltf" in label or "glb" in label):
                print(f"Found glTF subfolder ID: {fid} ({m.group(2).strip()})")
                return fid
        for m in re.finditer(r'id="entry-([A-Za-z0-9_-]{15,})"[\s\S]{0,400}?>\s*([^<]*glTF[^<]*)<', html, re.I):
            fid = m.group(1)
            if fid != root_folder_id:
                print(f"Found glTF entry subfolder ID: {fid} ({m.group(2).strip()})")
                return fid
    except Exception as exc:
        print(f"Subfolder lookup note: {exc}")
    return root_folder_id


def ensure_gdown():
    try:
        import gdown  # noqa: F401
        return True
    except ImportError:
        pass
    print("Installing gdown for Google Drive folder download...")
    res = subprocess.run(
        [sys.executable, "-m", "pip", "install", "-q", "gdown"],
        capture_output=True, text=True, check=False
    )
    return res.returncode == 0


def pack_gltf_to_glb(gltf_path: Path) -> bytes | None:
    """Pack a .gltf (+ external .bin + image URIs) into a single binary .glb."""
    try:
        doc = json.loads(gltf_path.read_text(encoding="utf-8"))
    except Exception:
        return None

    base_dir = gltf_path.parent
    bin_buf = bytearray()

    buffers = doc.get("buffers") or []
    bvs = doc.get("bufferViews") or []
    buffer_offsets = {}
    for bi, buf in enumerate(buffers):
        uri = buf.get("uri")
        raw = b""
        if not uri:
            raw = b""
        elif uri.startswith("data:"):
            import base64
            raw = base64.b64decode(uri.split(",", 1)[1])
        else:
            cand = base_dir / uri
            if not cand.exists():
                cand = base_dir / Path(uri).name
            if not cand.exists():
                return None
            raw = cand.read_bytes()
        while len(bin_buf) % 4 != 0:
            bin_buf.append(0)
        buffer_offsets[bi] = len(bin_buf)
        bin_buf.extend(raw)
        buf.pop("uri", None)

    for bv in bvs:
        bi = bv.get("buffer", 0)
        bv["buffer"] = 0
        bv["byteOffset"] = bv.get("byteOffset", 0) + buffer_offsets.get(bi, 0)

    for im in doc.get("images") or []:
        uri = im.get("uri")
        if not uri:
            continue
        if uri.startswith("data:"):
            import base64
            header, b64 = uri.split(",", 1)
            img_bytes = base64.b64decode(b64)
            mime = header.split(";")[0].split(":", 1)[1] if ":" in header else "image/png"
        else:
            cand = None
            for try_p in (
                base_dir / uri,
                base_dir / "Textures" / Path(uri).name,
                base_dir.parent / "Textures" / Path(uri).name,
                base_dir / Path(uri).name,
            ):
                if try_p.exists():
                    cand = try_p
                    break
            if cand is None:
                continue
            img_bytes = cand.read_bytes()
            ext = cand.suffix.lower()
            mime = "image/jpeg" if ext in (".jpg", ".jpeg") else "image/png"

        while len(bin_buf) % 4 != 0:
            bin_buf.append(0)
        bv_idx = len(bvs)
        bvs.append({"buffer": 0, "byteOffset": len(bin_buf), "byteLength": len(img_bytes)})
        bin_buf.extend(img_bytes)
        im.pop("uri", None)
        im["bufferView"] = bv_idx
        im["mimeType"] = mime

    while len(bin_buf) % 4 != 0:
        bin_buf.append(0)
    if buffers:
        doc["buffers"] = [{"byteLength": len(bin_buf)}]
    elif bin_buf:
        doc["buffers"] = [{"byteLength": len(bin_buf)}]

    json_bytes = json.dumps(doc, separators=(",", ":")).encode("utf-8")
    while len(json_bytes) % 4 != 0:
        json_bytes += b" "

    total = 12 + 8 + len(json_bytes) + 8 + len(bin_buf)
    out = bytearray()
    out.extend(struct.pack("<III", 0x46546C67, 2, total))
    out.extend(struct.pack("<II", len(json_bytes), 0x4E4F534A))
    out.extend(json_bytes)
    out.extend(struct.pack("<II", len(bin_buf), 0x004E4942))
    out.extend(bin_buf)
    return bytes(out)


def is_valid_glb(data: bytes) -> bool:
    if len(data) < 28 or data[:4] != b"glTF":
        return False
    j_len, j_type = struct.unpack_from("<II", data, 12)
    if j_type != 0x4E4F534A or 20 + j_len > len(data):
        return False
    try:
        doc = json.loads(data[20:20 + j_len].decode("utf-8"))
        exts = set(doc.get("extensionsUsed") or []) | set(doc.get("extensionsRequired") or [])
        if "KHR_draco_mesh_compression" in exts or "EXT_meshopt_compression" in exts:
            return False
        return bool(doc.get("meshes"))
    except Exception:
        return False


def classify_asset(stem: str):
    s = stem.lower()
    if any(k in s for k in ("palm", "coconut")):
        return "trees", "palm"
    if any(k in s for k in ("tree", "pine", "oak", "birch", "willow", "maple", "spruce")):
        return "trees", "tree"
    if any(b in s for b in ("old", "vintage", "retro", "antique", "classic", "rust", "wreck", "1950", "1960", "1970")):
        return None, None
    if any(k in s for k in ("car", "sedan", "suv", "truck", "bus", "moto", "van", "pickup", "taxi", "tuktuk")):
        return "vehicles", "sedan"
    if any(k in s for k in ("character", "person", "human", "man", "woman", "pedestrian")):
        return "people", "person"
    if any(k in s for k in ("bush", "shrub")):
        return "props", "shrub"
    if any(k in s for k in ("flower", "petal", "plant")):
        return "props", "flower"
    if any(k in s for k in ("rock", "stone", "boulder")):
        return "props", "rock"
    if any(k in s for k in ("grass", "fern", "clover")):
        return "props", "grass"
    if "bench" in s:
        return "props", "bench"
    if "lamp" in s or "streetlight" in s:
        return "props", "streetlight"
    if any(k in s for k in ("fence", "gate", "railing", "wall", "barrier")):
        return "props", "fence"
    return "props", "park_prop"


def main():
    folder_id = os.environ.get("GDRIVE_GLB_FOLDER_ID", DEFAULT_FOLDER_ID).strip()
    if not folder_id:
        return 0
    MINT_DIR.mkdir(parents=True, exist_ok=True)
    if not MANIFEST_PATH.exists():
        MANIFEST_PATH.write_text(json.dumps({"people": [], "vehicles": [], "trees": [], "buildings": [], "props": []}, indent=2), encoding="utf-8")

    manifest = json.loads(MANIFEST_PATH.read_text(encoding="utf-8"))
    if not ensure_gdown():
        print("WARNING: gdown install failed; skipping Google Drive GLB download", file=sys.stderr)
        return 0

    target_id = find_gltf_subfolder_id(folder_id)
    with tempfile.TemporaryDirectory(prefix="gdrive_glb_") as tmp:
        tmp_dir = Path(tmp)
        cmd = [
            sys.executable, "-m", "gdown", "--folder",
            f"https://drive.google.com/drive/folders/{target_id}",
            "-O", str(tmp_dir), "--remaining-ok", "-q"
        ]
        print(f"Downloading Google Drive folder {target_id}...")
        subprocess.run(cmd, check=False, timeout=180)

        files = sorted(list(tmp_dir.rglob("*.glb")) + list(tmp_dir.rglob("*.gltf")))
        if not files and target_id != folder_id:
            print("Retrying Google Drive download on root folder...")
            subprocess.run(
                [sys.executable, "-m", "gdown", "--folder", f"https://drive.google.com/drive/folders/{folder_id}", "-O", str(tmp_dir), "--remaining-ok", "-q"],
                check=False, timeout=180
            )
            files = sorted(list(tmp_dir.rglob("*.glb")) + list(tmp_dir.rglob("*.gltf")))

        if not files:
            print("WARNING: No .glb/.gltf files downloaded from Google Drive (may be rate-limited or empty).", file=sys.stderr)
            return 0

        added = 0
        total_bytes = 0
        for f in files:
            if added >= MAX_GDRIVE_MODELS or total_bytes >= MAX_TOTAL_BYTES:
                break
            data = f.read_bytes() if f.suffix.lower() == ".glb" else pack_gltf_to_glb(f)
            if not data or not is_valid_glb(data):
                continue
            if len(data) > 4 * 1024 * 1024:
                continue
            group, cls = classify_asset(f.stem)
            safe_stem = re.sub(r"[^a-zA-Z0-9_-]+", "_", f.stem).strip("_")[:40] or "model"
            out_name = f"gdrive_{added + 1:03d}_{safe_stem}.glb"
            (MINT_DIR / out_name).write_bytes(data)
            rec = {"file": f"models/mint/{out_name}", "name": f.stem, "bytes": len(data)}
            if group != "people":
                rec["class"] = cls
            manifest.setdefault(group, []).append(rec)
            added += 1
            total_bytes += len(data)
            print(f"Added Google Drive {group}: {f.stem} -> {out_name} ({len(data):,} bytes)")

        MANIFEST_PATH.write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
        print(f"SUCCESS: Added {added} Google Drive GLB models ({total_bytes:,} bytes total)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
