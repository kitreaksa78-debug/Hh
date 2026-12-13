#!/usr/bin/env python3
"""Fetch curated CC0 GLBs from Poly Haven (1K PBR), Quaternius, and Kenney."""
import json, os, re, shutil, socket, struct, subprocess, sys, tempfile, time

_orig_getaddrinfo = socket.getaddrinfo
def _ipv4_getaddrinfo(host, port, family=0, type=0, proto=0, flags=0):
    return _orig_getaddrinfo(host, port, socket.AF_INET, type, proto, flags)
socket.getaddrinfo = _ipv4_getaddrinfo
from pathlib import Path
from urllib.parse import urljoin
from urllib.error import HTTPError
from urllib.request import Request, urlopen
from concurrent.futures import ThreadPoolExecutor

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "app/src/main/assets/models/mint"
OUT.mkdir(parents=True, exist_ok=True)
UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

VEHICLE_CLASS_ORDER = ["sedan", "suv", "pickup", "tuktuk", "moto", "bus", "truck"]


def get(url, timeout=60, attempts=4):
    headers = {"User-Agent": UA, "Accept": "*/*"}
    gh_tok = os.environ.get("GITHUB_TOKEN")
    if gh_tok and "api.github.com" in url:
        headers["Authorization"] = f"Bearer {gh_tok}"
    last = None
    for attempt in range(1, attempts + 1):
        try:
            req = Request(url, headers=headers)
            with urlopen(req, timeout=timeout) as r:
                data = r.read()
                if not data:
                    raise RuntimeError("empty HTTP response")
                return data
        except HTTPError as exc:
            last = exc
            print(f"Attempt {attempt}/{attempts} failed: {url}: {exc}", file=sys.stderr)
            if exc.code == 404:
                raise RuntimeError(f"HTTP 404 Not Found: {url}")
            if attempt < attempts:
                time.sleep(min(2 ** attempt, 15))
        except Exception as exc:
            last = exc
            print(f"Attempt {attempt}/{attempts} failed: {url}: {exc}", file=sys.stderr)
            if attempt < attempts:
                time.sleep(min(2 ** attempt, 15))
    if shutil.which("curl"):
        try:
            res = subprocess.run(
                ["curl", "-4", "-fsSL", "--max-time", str(timeout), "-A", UA, url],
                capture_output=True, check=False
            )
            if res.returncode == 0 and res.stdout:
                return res.stdout
        except Exception:
            pass
    raise RuntimeError(f"Download failed after {attempts} attempts: {url}: {last}")


def tokens(s):
    return [t for t in re.split(r"[^a-z0-9]+", s.lower()) if t]


def vehicle_class(name):
    t = tokens(name)
    def has(*w):
        return any(x in t for x in w)
    if has("bicycle", "bmx", "cycle", "unicycle"):
        return "bicycle"
    if has("tuk", "tuktuk", "rickshaw"):
        return "tuktuk"
    if has("moto", "motorcycle", "motorbike", "scooter", "moped", "motocross", "chopper"):
        return "moto"
    if has("bike") and has("motor", "sport", "dirt", "racing"):
        return "moto"
    if has("bike"):
        return "bicycle"
    if has("bus", "minibus", "coach"):
        return "bus"
    if has("pickup") or (has("pick") and has("up")):
        return "pickup"
    if has("truck", "lorry", "semi", "trailer", "dumptruck", "garbage"):
        return "truck"
    if has("suv", "jeep", "van", "minivan", "crossover", "offroad", "4x4", "ambulance", "police"):
        return "suv"
    if has("sedan", "car", "hatchback", "coupe", "taxi", "limousine", "race", "sport", "sports", "supercar"):
        return "sedan"
    return "unknown"


PEOPLE_EXCLUDE = {
    "zombie", "skeleton", "mummy", "ghost", "monster", "alien", "goblin", "orc",
    "dragon", "mech", "robot", "cyborg", "animal", "dino", "dinosaur", "knight",
    "wizard", "witch", "pirate", "viking", "demon", "devil", "head", "hand",
    "foot", "arm", "leg", "hat", "helmet", "sword", "gun", "weapon",
}

VEHICLE_EXCLUDE = {
    "tank", "armored", "apc", "military", "cannon", "turret", "missile",
    "tractor", "harvester", "excavator", "bulldozer", "crane", "forklift",
    "train", "locomotive", "tram", "subway", "spaceship", "spacecraft", "rocket",
    "ufo", "hover", "scifi", "futuristic", "mech", "boat", "ship", "yacht",
    "plane", "airplane", "jet", "helicopter", "drone", "bicycle", "bmx",
    "wheel", "tire", "wagon", "cart", "carriage", "vintage", "1920", "1930",
    "1940", "1950", "1960", "1970", "1980", "old", "retro", "antique", "classic",
    "rust", "rusty", "wreck", "junk", "broken", "damaged", "hotrod",
    "formula", "f1", "kart", "gokart", "racetrack", "buggy", "rover",
}

TREE_EXCLUDE = {
    "dead", "bare", "dry", "winter", "snow", "ice", "fall", "fallen",
    "stump", "trunk", "log", "wood", "pile", "stack", "plank", "branch", "twig",
    "mushroom", "fungus", "rock", "stone", "cactus", "crystal", "burnt", "charred",
    "spooky", "haunted", "chop", "cut",
    "bush", "shrub", "fern", "grass", "flower", "lily", "reed", "bamboo",
    "coconut", "acorn", "seed", "boulder", "pebble", "icosphere", "sphere",
}


def has_bad_tree_sub(text):
    tl = text.lower()
    return any(bad in tl for bad in TREE_EXCLUDE)

BUILDING_INCLUDE = {
    "building", "skyscraper", "office", "apartment", "house", "villa",
    "shop", "store", "tower", "hotel", "condo", "shophouse", "cafe",
    "restaurant", "bank", "mall", "market",
}

BUILDING_EXCLUDE = {
    "ruin", "ruins", "castle", "fortress", "dungeon", "medieval", "fantasy",
    "scifi", "cyberpunk", "futuristic", "damaged", "abandoned", "destroyed",
    "scaffold", "construction", "tile", "road", "pavement", "grass", "water",
    "wall", "fence", "gate", "door", "interior", "bridge", "tunnel", "shed",
    "barn", "silo", "igloo", "tent", "mill", "windmill", "lighthouse",
}


def classify_building(stem):
    t = set(tokens(stem))
    if t & {"skyscraper", "tower", "office", "apartment", "condo", "hotel", "bank"}:
        return "tower"
    if t & {"shop", "store", "cafe", "restaurant", "market", "mall", "shophouse", "a", "b", "c", "d", "e", "f"}:
        return "shop"
    return "house"


POLYHAVEN_EXCLUDE = {
    "interior", "food", "fruit", "vegetable", "pot", "vase", "cup", "mug",
    "chair", "table", "bed", "sofa", "rock", "cliff", "mushroom", "dead",
    "stump", "log", "indoor", "kitchen", "bathroom", "book", "shoe", "boot",
    "barrel", "crate", "pallet", "cardboard", "trash", "garbage",
    "lantern", "sconce", "chandelier", "hanging", "wall",
}


def vehicle_priority_score(stem, cls):
    """Rank modern sports cars / sedans / SUVs ahead of utility vehicles."""
    tl = stem.lower()
    score = 0
    if cls == "tuktuk":
        score += 120
    elif cls == "sedan":
        score += 110
    elif cls == "suv":
        score += 105
    elif cls == "moto":
        score += 95
    elif cls == "pickup":
        score += 85
    for kw, pts in (
        ("tuktuk", 110), ("rickshaw", 105), ("lexus", 95), ("camry", 95),
        ("prius", 95), ("cruiser", 90), ("hilux", 90), ("toyota", 85),
        ("suv", 80), ("sedan", 80), ("modern", 75), ("luxury", 75),
        ("scooter", 75), ("moto", 70), ("pickup", 70), ("coupe", 65),
        ("hatchback", 60), ("sports", 55), ("sport", 50), ("taxi", 40),
    ):
        if kw in tl:
            score += pts
    for pen in ("ambulance", "firetruck", "fire", "garbage", "dump", "trash", "tractor", "forklift", "delivery", "debris", "cone", "wheel"):
        if pen in tl:
            score -= 80
    return score


def has_rich_appearance(data):
    """Return True if GLB has embedded textures or multiple distinct material colors."""
    try:
        j_len, j_type = struct.unpack_from("<II", data, 12)
        doc = json.loads(data[20:20 + j_len].decode("utf-8"))
        if doc.get("images"):
            return True
        mats = doc.get("materials") or []
        cols = set()
        for m in mats:
            pbr = m.get("pbrMetallicRoughness") or {}
            bc = pbr.get("baseColorFactor")
            if bc:
                cols.add(tuple(round(float(x), 2) for x in bc[:3]))
        return len(cols) >= 2
    except Exception:
        return False


def embed_glb_external_images(data, glb_url):
    """If a GLB references external image URIs (e.g. Kenney Textures/colormap.png), embed them into the BIN chunk."""
    if len(data) < 28 or data[:4] != b"glTF":
        return data
    j_len, j_type = struct.unpack_from("<II", data, 12)
    if j_type != 0x4E4F534A or 20 + j_len > len(data):
        return data
    doc = json.loads(data[20:20 + j_len].decode("utf-8"))
    imgs = doc.get("images") or []
    if not any((im.get("uri") and not str(im.get("uri")).startswith("data:")) for im in imgs):
        return data

    bin_off = 20 + ((j_len + 3) & ~3)
    if bin_off + 8 <= len(data):
        b_len, b_type = struct.unpack_from("<II", data, bin_off)
        if b_type == 0x004E4942 and bin_off + 8 + b_len <= len(data):
            bin_buf = bytearray(data[bin_off + 8:bin_off + 8 + b_len])
        else:
            bin_buf = bytearray()
    else:
        bin_buf = bytearray()

    while len(bin_buf) % 4 != 0:
        bin_buf.append(0)

    bvs = doc.setdefault("bufferViews", [])
    buffers = doc.setdefault("buffers", [{"byteLength": len(bin_buf)}])
    tex_cache = {}
    changed = False
    for im in imgs:
        uri = im.get("uri")
        if not uri or str(uri).startswith("data:"):
            continue
        img_bytes = tex_cache.get(uri)
        if img_bytes is None:
            candidates = [
                urljoin(glb_url, uri),
                urljoin(glb_url, "Textures/" + Path(uri).name),
                urljoin(glb_url, "../Textures/" + Path(uri).name),
                urljoin(glb_url, Path(uri).name),
            ]
            for cu in candidates:
                try:
                    img_bytes = get(cu, timeout=25, attempts=2)
                    if img_bytes and (img_bytes[:8] == b"\x89PNG\r\n\x1a\n" or img_bytes[:2] == b"\xff\xd8"):
                        break
                    img_bytes = None
                except Exception:
                    img_bytes = None
            tex_cache[uri] = img_bytes
        if not img_bytes:
            continue
        mime = "image/jpeg" if img_bytes[:2] == b"\xff\xd8" else "image/png"
        offset = len(bin_buf)
        bin_buf.extend(img_bytes)
        while len(bin_buf) % 4 != 0:
            bin_buf.append(0)
        bv_idx = len(bvs)
        bvs.append({"buffer": 0, "byteOffset": offset, "byteLength": len(img_bytes)})
        im.pop("uri", None)
        im["bufferView"] = bv_idx
        im["mimeType"] = mime
        changed = True

    if not changed:
        return data
    buffers[0].pop("uri", None)
    buffers[0]["byteLength"] = len(bin_buf)
    json_bytes = json.dumps(doc, separators=(",", ":")).encode("utf-8")
    while len(json_bytes) % 4 != 0:
        json_bytes += b" "
    total_len = 12 + 8 + len(json_bytes) + 8 + len(bin_buf)
    header = struct.pack("<III", 0x46546C67, 2, total_len)
    j_hdr = struct.pack("<II", len(json_bytes), 0x4E4F534A)
    b_hdr = struct.pack("<II", len(bin_buf), 0x004E4942)
    return header + j_hdr + json_bytes + b_hdr + bytes(bin_buf)


def is_uncompressed_glb(data):
    """Ensure GLB uses standard glTF 2.0 buffers without Draco or meshopt."""
    if len(data) < 20 or data[:4] != b"glTF":
        return False
    j_len, j_type = struct.unpack_from("<II", data, 12)
    if j_type != 0x4E4F534A or 20 + j_len > len(data):
        return False
    try:
        doc = json.loads(data[20:20 + j_len].decode("utf-8"))
    except Exception:
        return False
    reqs = set(doc.get("extensionsRequired") or [])
    if reqs & {"KHR_draco_mesh_compression", "EXT_meshopt_compression"}:
        return False
    for m in doc.get("meshes") or []:
        for prim in m.get("primitives") or []:
            exts = prim.get("extensions") or {}
            if "KHR_draco_mesh_compression" in exts or "EXT_meshopt_compression" in exts:
                return False
    return True


def decompress_glb_if_needed(data, name="model"):
    """Return uncompressed GLB bytes, using gltf-transform to decode Draco/Meshopt if needed."""
    if is_uncompressed_glb(data):
        return data
    if len(data) < 20 or data[:4] != b"glTF":
        return None
    cli = shutil.which("gltf-transform")
    npx = shutil.which("npx")
    if not cli and not npx:
        return None
    try:
        with tempfile.TemporaryDirectory() as td:
            in_p = Path(td) / "in.glb"
            out_p = Path(td) / "out.glb"
            in_p.write_bytes(data)
            cmd = [cli, "copy", str(in_p), str(out_p)] if cli else [npx, "-y", "@gltf-transform/cli", "copy", str(in_p), str(out_p)]
            res = subprocess.run(
                cmd,
                capture_output=True, text=True, timeout=60, check=False
            )
            if res.returncode == 0 and out_p.exists():
                out_data = out_p.read_bytes()
                if is_uncompressed_glb(out_data):
                    print(f"Decompressed Draco/Meshopt GLB: {name} ({len(data):,} -> {len(out_data):,} bytes)")
                    return out_data
    except Exception as exc:
        print(f"GLB decompress failed for {name}: {exc}", file=sys.stderr)
    return None


def pack_polyhaven_1k_glb(asset_id):
    """Fetch a Poly Haven 1K glTF model and pack its .bin + textures into a single .glb."""
    files_info = json.loads(get(f"https://api.polyhaven.com/files/{asset_id}", timeout=30, attempts=2).decode("utf-8"))
    gltf_entry = (files_info.get("gltf") or {}).get("1k", {}).get("gltf")
    if not gltf_entry or not gltf_entry.get("url"):
        return None
    gltf_url = gltf_entry["url"]
    include_map = gltf_entry.get("include") or {}

    # Download glTF JSON (or already-packed GLB)
    raw_gltf = get(gltf_url, timeout=45, attempts=2)
    if raw_gltf[:4] == b"glTF":
        return raw_gltf

    doc = json.loads(raw_gltf.decode("utf-8"))
    buffers = doc.get("buffers") or []
    if len(buffers) != 1:
        return None

    # Resolve included resources safely
    res_bytes = {}
    for rel_path, meta in include_map.items():
        if ".." in rel_path or rel_path.startswith("/"):
            continue
        rurl = meta.get("url")
        if rurl:
            res_bytes[rel_path] = get(rurl, timeout=45, attempts=2)

    buf_uri = buffers[0].get("uri")
    if not buf_uri:
        return None
    bin_data = res_bytes.get(buf_uri)
    if bin_data is None:
        bin_data = get(urljoin(gltf_url, buf_uri), timeout=45, attempts=2)

    bin_buf = bytearray(bin_data)
    while len(bin_buf) % 4 != 0:
        bin_buf.append(0)

    bvs = doc.setdefault("bufferViews", [])
    for img in doc.get("images") or []:
        uri = img.get("uri")
        if not uri or uri.startswith("data:"):
            continue
        img_data = res_bytes.get(uri)
        if img_data is None:
            img_data = get(urljoin(gltf_url, uri), timeout=45, attempts=2)
        ext = Path(uri).suffix.lower()
        if ext in (".jpg", ".jpeg"):
            mime = "image/jpeg"
        elif ext == ".png":
            mime = "image/png"
        else:
            continue
        offset = len(bin_buf)
        bin_buf.extend(img_data)
        while len(bin_buf) % 4 != 0:
            bin_buf.append(0)
        bv_idx = len(bvs)
        bvs.append({"buffer": 0, "byteOffset": offset, "byteLength": len(img_data)})
        img.pop("uri", None)
        img["bufferView"] = bv_idx
        img["mimeType"] = mime

    buffers[0].pop("uri", None)
    buffers[0]["byteLength"] = len(bin_buf)

    json_bytes = json.dumps(doc, separators=(",", ":")).encode("utf-8")
    while len(json_bytes) % 4 != 0:
        json_bytes += b" "

    total_len = 12 + 8 + len(json_bytes) + 8 + len(bin_buf)
    if total_len > 6 * 1024 * 1024:
        return None
    header = struct.pack("<III", 0x46546C67, 2, total_len)
    j_hdr = struct.pack("<II", len(json_bytes), 0x4E4F534A)
    b_hdr = struct.pack("<II", len(bin_buf), 0x004E4942)
    return header + j_hdr + json_bytes + b_hdr + bytes(bin_buf)



def fetch_mint_cc0_candidates():
    """Query Mint CC0 open catalogs (GitHub catalog.json + mint.gg CSV/pages) for cars, characters, trees & nature."""
    mint_vehicles = []
    mint_people = []
    mint_trees = []
    mint_nature_props = []
    seen = set()

    # A. Mint CC0 GitHub catalog.json (mintdotgg/free-3d-models)
    try:
        raw = get("https://raw.githubusercontent.com/mintdotgg/free-3d-models/main/catalog.json", timeout=35, attempts=3)
        data = json.loads(raw.decode("utf-8"))
        def _walk_cat(obj, pcat=""):
            if isinstance(obj, dict):
                u = obj.get("glbUrl") or obj.get("glb_url") or obj.get("downloadUrl") or obj.get("modelUrl") or obj.get("glb") or obj.get("url") or ""
                if isinstance(u, str) and ".glb" in u.lower():
                    yield obj, pcat
                c_hint = obj.get("category") or obj.get("categorySlug") or obj.get("title") or obj.get("name") or pcat
                for k, v in obj.items():
                    if isinstance(v, (dict, list)):
                        yield from _walk_cat(v, str(c_hint or k))
            elif isinstance(obj, list):
                for el in obj:
                    yield from _walk_cat(el, pcat)
        for it, pcat in _walk_cat(data):
            url = str(it.get("glbUrl") or it.get("glb_url") or it.get("downloadUrl") or it.get("modelUrl") or it.get("glb") or it.get("url") or "").strip()
            if url.startswith("/"):
                url = "https://mint.gg" + url
            if not url.startswith("http") or ".glb" not in url.lower() or url in seen:
                continue
            name = str(it.get("title") or it.get("name") or it.get("slug") or Path(url.split("?")[0]).stem).strip()
            cat = f"{it.get('category') or it.get('categorySlug') or ''} {pcat}".lower()
            try:
                size_b = int(float(it.get("bytes") or it.get("size") or 0))
            except Exception:
                size_b = 0
            if size_b > 6 * 1024 * 1024:
                continue
            t = set(tokens(f"{name} {cat}"))
            if ("car" in cat or "vehicle" in cat or vehicle_class(name) in VEHICLE_CLASS_ORDER) and not (t & VEHICLE_EXCLUDE):
                cls = vehicle_class(name)
                if cls not in VEHICLE_CLASS_ORDER:
                    cls = "sedan"
                mint_vehicles.append((vehicle_priority_score(name, cls) + 220, f"Mint {name}", url, {"source": "mint"}, cls))
                seen.add(url)
            elif ("character" in cat or "human" in cat or "people" in cat or "person" in cat) and not (t & PEOPLE_EXCLUDE):
                mint_people.append((f"Mint {name}", url, {"source": "mint"}))
                seen.add(url)
            elif ("tree" in cat or (t & {"tree", "palm"})) and not has_bad_tree_sub(f"{name} {cat}"):
                mint_trees.append((f"Mint {name}", url, {"source": "mint"}))
                seen.add(url)
            elif ("plant" in cat or "flower" in cat or "rock" in cat or "nature" in cat or (t & {"bush", "shrub", "fern", "grass", "flower", "rock", "stone", "boulder"})) and not (t & {"dead", "stump", "crystal", "mushroom", "pot", "potted", "vase"}):
                p_cls = "shrub" if (t & {"bush", "shrub"}) else ("flower" if (t & {"flower", "petal"}) else ("rock" if (t & {"rock", "stone", "boulder", "pebble"}) else "grass"))
                mint_nature_props.append((f"Mint {name}", url, {"source": "mint", "class": p_cls}))
                seen.add(url)
        print(f"Mint CC0 GitHub catalog: {len(mint_vehicles)} vehicles, {len(mint_people)} people")
    except Exception as exc:
        print(f"Mint CC0 GitHub catalog skipped: {exc}", file=sys.stderr)

    # A2. Mint CC0 GitHub category Markdown indexes (mintdotgg/free-3d-models)
    if len(mint_vehicles) < 10 or len(mint_people) < 9:
        try:
            tree_data = json.loads(get("https://api.github.com/repos/mintdotgg/free-3d-models/git/trees/main?recursive=1", timeout=35, attempts=2).decode("utf-8"))
            for item in (tree_data.get("tree") or []):
                mpath = (item.get("path") or "").lower()
                if item.get("type") != "blob" or not mpath.endswith(".md"):
                    continue
                is_car_md = any(k in mpath for k in ("car", "vehicle", "transport", "moto"))
                is_char_md = any(k in mpath for k in ("character", "human", "people", "person"))
                is_tree_md = "tree" in mpath
                is_plant_md = any(k in mpath for k in ("plant", "flower", "nature", "rock"))
                if not (is_car_md or is_char_md or is_tree_md or is_plant_md):
                    continue
                md_text = get(f"https://raw.githubusercontent.com/mintdotgg/free-3d-models/main/{item['path']}", timeout=30, attempts=2).decode("utf-8", errors="ignore")
                for m in re.findall(r"""https://[^"'<>\s\)]+\.glb""", md_text):
                    if m in seen:
                        continue
                    stem = Path(m.split("?")[0]).stem.replace("-", " ").replace("_", " ").title()
                    t = set(tokens(stem))
                    if is_car_md and not (t & VEHICLE_EXCLUDE):
                        cls = vehicle_class(stem)
                        if cls not in VEHICLE_CLASS_ORDER:
                            cls = "sedan"
                        mint_vehicles.append((vehicle_priority_score(stem, cls) + 215, f"Mint {stem}", m, {"source": "mint"}, cls))
                        seen.add(m)
                    elif is_char_md and not (t & PEOPLE_EXCLUDE):
                        mint_people.append((f"Mint {stem}", m, {"source": "mint"}))
                        seen.add(m)
                    elif is_tree_md and not has_bad_tree_sub(stem):
                        mint_trees.append((f"Mint {stem}", m, {"source": "mint"}))
                        seen.add(m)
                    elif is_plant_md and not (t & {"dead", "stump", "crystal", "mushroom", "pot", "potted", "vase"}):
                        p_cls = "shrub" if (t & {"bush", "shrub"}) else ("flower" if (t & {"flower", "petal"}) else ("rock" if (t & {"rock", "stone", "boulder"}) else "grass"))
                        mint_nature_props.append((f"Mint {stem}", m, {"source": "mint", "class": p_cls}))
                        seen.add(m)
            print(f"Mint CC0 GitHub markdowns: {len(mint_vehicles)} vehicles, {len(mint_people)} people, {len(mint_trees)} trees")
        except Exception as exc:
            print(f"Mint CC0 GitHub markdowns skipped: {exc}", file=sys.stderr)

    # B. Mint CC0 public vehicles.csv (mint.gg/free-3d-models/category/cars/vehicles.csv)
    try:
        import csv, io
        csv_text = get("https://mint.gg/free-3d-models/category/cars/vehicles.csv", timeout=35, attempts=2).decode("utf-8", errors="ignore")
        reader = csv.DictReader(io.StringIO(csv_text))
        for row in reader:
            url = (row.get("glbUrl") or row.get("glb_url") or row.get("url") or row.get("download_url") or "").strip()
            if not url or ".glb" not in url.lower():
                for v in row.values():
                    if isinstance(v, str) and ".glb" in v.lower() and v.strip().startswith("http"):
                        url = v.strip()
                        break
            if not url or ".glb" not in url.lower() or url in seen:
                continue
            name = (row.get("title") or row.get("name") or row.get("model") or Path(url).stem).strip()
            try:
                size_b = int(float(row.get("bytes") or row.get("size") or 0))
            except Exception:
                size_b = 0
            if size_b > 4 * 1024 * 1024:
                continue
            t = set(tokens(name))
            if t & VEHICLE_EXCLUDE:
                continue
            cls = vehicle_class(name)
            if cls not in VEHICLE_CLASS_ORDER:
                cls = "sedan"
            mint_vehicles.append((vehicle_priority_score(name, cls) + 200, f"Mint {name}", url, {"source": "mint"}, cls))
            seen.add(url)
        print(f"Mint CC0 vehicles.csv total vehicles: {len(mint_vehicles)}")
    except Exception as exc:
        print(f"Mint CC0 vehicles.csv skipped: {exc}", file=sys.stderr)

    for page_url, default_cls in (
        ("https://mint.gg/free-3d-models/category/cars", "sedan"),
        ("https://mint.gg/free-3d-models/category/cars-and-road-vehicles", "sedan"),
        ("https://mint.gg/free-3d-models/collection/motorcycles", "moto"),
    ):
        try:
            html_cars = get(page_url, timeout=35, attempts=2).decode("utf-8", errors="ignore")
            for m in re.findall(r"https://[^\"'<>\s]+\.glb", html_cars.replace("\\", "")):
                if m in seen:
                    continue
                stem = Path(m.split("?")[0]).stem.replace("-", " ").replace("_", " ").title()
                t = set(tokens(stem))
                if t & VEHICLE_EXCLUDE:
                    continue
                cls = vehicle_class(stem)
                if cls not in VEHICLE_CLASS_ORDER:
                    cls = default_cls
                mint_vehicles.append((vehicle_priority_score(stem, cls) + 185, f"Mint {stem}", m, {"source": "mint"}, cls))
                seen.add(m)
        except Exception as exc:
            print(f"Mint CC0 {default_cls} HTML skipped: {exc}", file=sys.stderr)

    # C. Mint CC0 free human & character models pages (direct .glb links)
    for h_url in ("https://mint.gg/free-3d-human-models", "https://mint.gg/free-3d-models/category/characters"):
        try:
            html = get(h_url, timeout=35, attempts=2).decode("utf-8", errors="ignore")
            for m in re.findall(r"""https://[^"'<>\s]+\.glb""", html.replace("\\", "")):
                if m in seen:
                    continue
                stem = Path(m.split("?")[0]).stem.replace("-", " ").replace("_", " ").title()
                t = set(tokens(stem))
                if t & PEOPLE_EXCLUDE:
                    continue
                mint_people.append((f"Mint {stem}", m, {"source": "mint"}))
                seen.add(m)
                if len(mint_people) >= 24:
                    break
            if len(mint_people) >= 24:
                break
        except Exception as exc:
            print(f"Mint CC0 human models ({h_url}) skipped: {exc}", file=sys.stderr)
    print(f"Mint CC0 human models total people: {len(mint_people)}")

    # D. Mint CC0 trees & plants/flowers pages (ensure diverse broadleaf trees + park grass/shrubs)
    for t_url, is_tree_page in (
        ("https://mint.gg/free-3d-models/category/trees", True),
        ("https://mint.gg/free-3d-models/category/plants-and-flowers", False),
    ):
        try:
            html_t = get(t_url, timeout=35, attempts=2).decode("utf-8", errors="ignore")
            for m in re.findall(r"""https://[^"'<>\s]+\.glb""", html_t.replace("\\", "")):
                if m in seen:
                    continue
                stem = Path(m.split("?")[0]).stem.replace("-", " ").replace("_", " ").title()
                if has_bad_tree_sub(stem):
                    continue
                if is_tree_page:
                    mint_trees.append((f"Mint {stem}", m, {"source": "mint"}))
                else:
                    sl = stem.lower()
                    p_cls = "shrub" if any(k in sl for k in ("bush", "shrub")) else ("flower" if any(k in sl for k in ("flower", "rose", "lotus", "lily")) else "grass")
                    mint_nature_props.append((f"Mint {stem}", m, {"source": "mint", "class": p_cls}))
                seen.add(m)
        except Exception as exc:
            print(f"Mint CC0 {t_url} skipped: {exc}", file=sys.stderr)

    return mint_vehicles, mint_people, mint_trees, mint_nature_props

def fetch_polyhaven_candidates():
    """Query Poly Haven models API for realistic 1K PBR trees, nature bushes/grass & street props."""
    trees, nature, props = [], [], []
    try:
        catalog = json.loads(get("https://api.polyhaven.com/assets?type=models", timeout=35, attempts=2).decode("utf-8"))
        for aid, info in sorted(catalog.items()):
            name = info.get("name") or aid
            cats = " ".join(info.get("categories") or [])
            tags = " ".join(info.get("tags") or [])
            t = set(tokens(f"{aid} {name} {cats} {tags}"))
            if t & POLYHAVEN_EXCLUDE:
                continue
            if (t & {"tree", "palm", "sapling", "jacaranda", "pine", "oak", "birch", "fir"}) and not (t & {"dead", "stump", "log", "burnt", "snow", "winter", "pot", "potted", "indoor", "bonsai"}):
                trees.append((f"PolyHaven {name}", f"polyhaven://{aid}", {"source": "polyhaven", "aid": aid}))
            elif (t & {"bush", "shrub", "fern", "grass", "plant", "foliage", "hedge", "clover", "moss"}) and not (t & {"pot", "potted", "vase", "indoor", "dead", "dry"}):
                p_cls = "shrub" if (t & {"bush", "shrub", "hedge"}) else "grass"
                nature.append((f"PolyHaven {name}", f"polyhaven://{aid}", {"source": "polyhaven", "aid": aid, "class": p_cls}))
            elif t & {"bench", "streetlight", "lamppost", "fountain", "planter", "bollard", "hydrant", "trash_bin", "mailbox", "signpost"}:
                props.append((f"PolyHaven {name}", f"polyhaven://{aid}", {"source": "polyhaven", "aid": aid}))
        print(f"Poly Haven CC0 API: {len(trees)} tree candidates, {len(nature)} nature candidates, {len(props)} prop candidates")
    except Exception as exc:
        print(f"Poly Haven API skipped: {exc}", file=sys.stderr)
    return trees[:14], nature[:12], props[:10]


def fetch_github_glb_tree(owner, repo, branches=("main", "master")):
    if isinstance(branches, str):
        branches = (branches,)
    for branch in branches:
        api_url = f"https://api.github.com/repos/{owner}/{repo}/git/trees/{branch}?recursive=1"
        try:
            data = json.loads(get(api_url, timeout=45, attempts=3).decode("utf-8"))
            tree = data.get("tree") or []
            out = []
            for item in tree:
                path = item.get("path") or ""
                if item.get("type") == "blob" and path.lower().endswith(".glb"):
                    raw_url = f"https://raw.githubusercontent.com/{owner}/{repo}/{branch}/{path}"
                    out.append((path, raw_url))
            if out:
                print(f"GitHub CC0 source {owner}/{repo}@{branch}: found {len(out)} GLBs")
                return out
        except Exception as exc:
            print(f"Source {owner}/{repo}@{branch} error: {exc}", file=sys.stderr)
    return []


def main():
    mint_vehicles, mint_people, mint_trees, mint_nature_props = fetch_mint_cc0_candidates()
    ph_trees, ph_nature, ph_props = fetch_polyhaven_candidates()
    q_files = fetch_github_glb_tree("trebeljahr", "quaternius-showcase")
    qn_files = fetch_github_glb_tree("SharpWizard", "ironvale")
    qn2_files = fetch_github_glb_tree("ggfat", "island", "master")
    k_files = fetch_github_glb_tree("KenneyNL", "Starter-Kit-City-Builder")
    kc_files = fetch_github_glb_tree("CagriCatik", "RaceTrack")
    ks_files = fetch_github_glb_tree("SublimeCT", "hole.io.webrtc")
    kt_files = fetch_github_glb_tree("tdrose01", "city-builder")
    sh_files = fetch_github_glb_tree("Touhid-HZ", "shooter-asset-library")
    plaza_files = fetch_github_glb_tree("Five-Squared-Interactive", "GitWorld-Plaza")
    pm_files = fetch_github_glb_tree("ToxSam", "cc0-models-Polygonal-Mind")

    chosen_people = list(mint_people[:20])
    vehicle_pool = list(mint_vehicles)
    building_pool = []
    all_tree_cands = mint_trees + ph_trees
    non_palm_trees = [r for r in all_tree_cands if "palm" not in r[0].lower() and "island" not in r[0].lower()]
    palm_trees = [r for r in all_tree_cands if "palm" in r[0].lower() or "island" in r[0].lower()]
    chosen_trees = list((non_palm_trees[:14] + palm_trees[:4])[:18])
    if len(non_palm_trees) < 4:
        for path, url in sorted(q_files, key=lambda x: x[0].lower()):
            pl = path.lower()
            stem = Path(path).stem
            if pl.startswith("public/glb/") and any(k in stem.lower() for k in ("commontree", "birchtree", "mapletree", "willow")) and not has_bad_tree_sub(pl):
                if url not in {r[1] for r in chosen_trees}:
                    chosen_trees.append((f"Quaternius {stem}", url, {"source": "quaternius"}))
                    if len(chosen_trees) >= 18:
                        break
    chosen_nature = list((ph_nature + mint_nature_props)[:16])
    chosen_props = list(ph_props[:14])
    vehicle_classes = {}
    seen_urls = {r[1] for r in chosen_trees + chosen_nature + chosen_props} | {r[1] for r in chosen_people} | {r[2] for r in vehicle_pool}

    # 1. Quaternius CC0 models (people, vehicles, trees, benches)
    for path, url in sorted(q_files, key=lambda x: x[0].lower()):
        pl = path.lower()
        if not pl.startswith("public/glb/") or url in seen_urls:
            continue
        parts = path.split("/")
        pack = parts[2].lower() if len(parts) > 2 else ""
        stem = Path(path).stem
        t = set(tokens(stem + " " + pack))

        if ("men" in pack or "women" in pack or "character" in pl or "human" in pl or "people" in pl or "citizen" in pl) and not (t & PEOPLE_EXCLUDE):
            if len(chosen_people) < 20:
                chosen_people.append((f"Quaternius {stem}", url, {"source": "quaternius"}))
                seen_urls.add(url)

        elif any(k in pl for k in ("nature", "tree", "forest", "plant", "birch", "maple", "willow", "common")) and not has_bad_tree_sub(pl):
            if (t & {"tree", "palm", "coconut", "oak", "birch", "maple", "willow", "commontree", "birchtree", "mapletree", "palmtree"}) or "tree" in stem.lower():
                if False:  # Skip low-poly Quaternius trees; use Poly Haven 1K PBR & Mint CC0
                    chosen_trees.append((f"Quaternius {stem}", url, {"source": "quaternius"}))
                    seen_urls.add(url)
        elif "bench" in t and not (t & {"workbench"}) and len(chosen_props) < 28:
            chosen_props.append((f"Quaternius {stem}", url, {"source": "quaternius", "class": "bench"}))
            seen_urls.add(url)
        elif (t & {"bush", "shrub", "fern", "grass", "clover"}) and not any(b in pl for b in ("alien", "scifi", "sci-fi", "fantasy", "space", "planet", "coral", "sea", "magic", "glow", "neon", "purple", "stylized", "toon", "cartoon", "island")) and not (t & {"icosphere", "sphere", "dead", "stump", "mushroom", "crystal", "snow", "winter", "alien", "coral", "flower", "petal", "rock", "stone", "pebble"}) and len(chosen_nature) < 18:
            p_cls = "shrub" if (t & {"bush", "shrub"}) else ("flower" if (t & {"flower", "petal"}) else ("rock" if (t & {"rock", "stone", "pebble"}) else "grass"))
            chosen_nature.append((f"Quaternius {stem}", url, {"source": "quaternius", "class": p_cls}))
            seen_urls.add(url)

    # 1b. Quaternius Ultimate Stylized Nature Pack (Trees + Bushes, Grass, Flowers, Rocks)
    for path, url in sorted(qn_files + qn2_files, key=lambda x: x[0].lower()):
        if url in seen_urls:
            continue
        pl = path.lower()
        stem = Path(path).stem
        sl = stem.lower()
        t = set(tokens(stem))
        if False and any(k in sl for k in ("commontree", "birchtree", "mapletree", "willow", "palmtree", "pinetree", "pine", "spruce", "oak", "tree")) and not any(b in sl for b in ("dead", "bare", "dry", "winter", "snow", "ice", "stump", "log", "burnt", "charred", "spooky", "haunted", "coconut", "acorn", "seed", "icosphere", "sphere")):
            chosen_trees.append((f"Quaternius {stem}", url, {"source": "quaternius"}))
            seen_urls.add(url)
        elif False and any(k in sl for k in ("bush", "shrub", "fern", "grass", "flower", "petal", "clover", "rock", "stone", "pebble", "plant")) and not any(b in sl for b in ("icosphere", "sphere", "dead", "stump", "mushroom", "crystal", "snow", "winter", "pot", "potted")):
            p_cls = "shrub" if any(k in sl for k in ("bush", "shrub")) else ("flower" if any(k in sl for k in ("flower", "petal")) else ("rock" if any(k in sl for k in ("rock", "stone", "pebble")) else "grass"))
            chosen_nature.append((f"Quaternius {stem}", url, {"source": "quaternius", "class": p_cls}))
            seen_urls.add(url)

    # 2. Kenney CC0 City Kit (Suburban + Commercial) & Car Kit from SublimeCT & tdrose01 FIRST
    for src_tag, flist in (("SublimeCT", ks_files), ("CityBuilder", kt_files), ("RaceTrack", kc_files)):
        for path, url in sorted(flist, key=lambda x: x[0].lower()):
            pl = path.lower()
            if url in seen_urls:
                continue
            stem = Path(path).stem
            t = set(tokens(stem))
            if "car-kit" in pl or "car_kit" in pl or "carkit" in pl:
                # Skip boxy Kenney Car Kit models so only smooth Mint CC0 3D cars are used
                continue
            elif any(k in pl for k in ("city-kit", "city_kit", "kenney-city", "suburban", "commercial")):
                if t & {"road", "pavement", "grass", "water", "tile", "fence", "sign", "lamp", "light", "tree", "path", "driveway", "planter", "bench"}:
                    continue
                if ((t & BUILDING_INCLUDE) or "building" in stem.lower() or "house" in stem.lower()) and not (t & BUILDING_EXCLUDE):
                    bcls = "house" if "suburban" in pl else classify_building(stem)
                    building_pool.append((f"Kenney {stem}", url, bcls))
                    seen_urls.add(url)

    # 3. Kenney CC0 Starter-Kit-City-Builder (trees, benches, fallback buildings)
    for path, url in sorted(k_files, key=lambda x: x[0].lower()):
        if url in seen_urls:
            continue
        stem = Path(path).stem
        t = set(tokens(stem))
        if (t & BUILDING_INCLUDE) and not (t & BUILDING_EXCLUDE) and not (t & {"road", "pavement", "grass", "water", "tile"}):
            building_pool.append((f"Kenney {stem}", url, classify_building(stem)))
            seen_urls.add(url)
            continue
        if t & {"road", "pavement", "grass", "water", "building", "house", "shop", "tower", "skyscraper", "tile"}:
            continue

        elif False:
            chosen_trees.append((f"Kenney {stem}", url, {"source": "kenney"}))
            seen_urls.add(url)
        elif False:
            chosen_props.append((f"Kenney {stem}", url, {"source": "kenney"}))
            seen_urls.add(url)

    # 3a. Auto-fetch Khmer-style Market Stalls / Marts ("stall") & Road Fences / Barriers ("fence")
    stall_kws = {"stall", "kiosk", "mart", "market", "booth", "stand", "minimart", "shop", "store", "cafe", "bakery"}
    stall_bad = {"ruin", "castle", "medieval", "dungeon", "scifi", "cyberpunk", "skyscraper", "tower", "office", "apartment", "condo"}
    stall_count = 0
    for src_name, flist in (("GitWorld", plaza_files), ("PolygonalMind", pm_files), ("CityBuilder", kt_files), ("SublimeCT", ks_files), ("Kenney", k_files)):
        for path, url in sorted(flist, key=lambda x: x[0].lower()):
            if stall_count >= 10:
                break
            if url in seen_urls:
                continue
            stem = Path(path).stem
            t = set(tokens(stem + " " + path))
            if (t & stall_kws) and not (t & stall_bad):
                chosen_props.append((f"{src_name} {stem}", url, {"source": src_name.lower(), "class": "stall"}))
                seen_urls.add(url)
                stall_count += 1

    fence_count = 0
    for aid, fname in (
        ("concrete_road_barrier", "PolyHaven Concrete Road Barrier"),
        ("concrete_road_barrier_02", "PolyHaven Concrete Road Barrier 02"),
        ("modular_chainlink_fence", "PolyHaven Modular Chainlink Fence"),
    ):
        url = f"polyhaven://{aid}"
        if url not in seen_urls:
            chosen_props.append((fname, url, {"source": "polyhaven", "aid": aid, "class": "fence"}))
            seen_urls.add(url)
            fence_count += 1

    fence_kws = {"fence", "barrier", "guardrail", "railing"}
    fence_bad = {"halloween", "spooky", "grave", "graveyard", "castle", "medieval", "dungeon", "fantasy"}
    for src_name, flist in (("CityBuilder", kt_files), ("RaceTrack", kc_files), ("SublimeCT", ks_files), ("Kenney", k_files), ("GitWorld", plaza_files)):
        for path, url in sorted(flist, key=lambda x: x[0].lower()):
            if fence_count >= 10:
                break
            if url in seen_urls:
                continue
            stem = Path(path).stem
            t = set(tokens(stem + " " + path))
            if (t & fence_kws) and not (t & fence_bad):
                chosen_props.append((f"{src_name} {stem}", url, {"source": src_name.lower(), "class": "fence"}))
                seen_urls.add(url)
                fence_count += 1

    # 3b. Touhid-HZ/shooter-asset-library CC0 characters & vehicles (fallback/supplement)
    for path, url in sorted(sh_files, key=lambda x: x[0].lower()):
        if url in seen_urls:
            continue
        pl = path.lower()
        stem = Path(path).stem
        t = set(tokens(stem + " " + pl))
        if any(k in pl for k in ("character", "human", "people", "person", "civilian", "citizen", "pedestrian", "npc")) and not (t & PEOPLE_EXCLUDE):
            if len(chosen_people) < 20:
                chosen_people.append((f"CC0 {stem}", url, {"source": "shooter-cc0"}))
                seen_urls.add(url)
        elif False and any(k in pl for k in ("vehicle", "car", "sedan", "suv", "truck", "pickup", "bus", "moto", "taxi", "police")) and not (t & VEHICLE_EXCLUDE):
            cls = vehicle_class(stem)
            if cls in VEHICLE_CLASS_ORDER:
                vehicle_pool.append((vehicle_priority_score(stem, cls) + 80, f"CC0 {stem}", url, {"source": "shooter-cc0"}, cls))
                seen_urls.add(url)

    # Use only complete multi-part/wheeled vehicles (fallback to built-in 3D SportsCoupe if none)

    for rec in mint_trees + ph_trees:
        if len(chosen_trees) >= 24:
            break
        if rec[1] not in seen_urls:
            chosen_trees.append(rec)
            seen_urls.add(rec[1])
    for rec in mint_nature_props:
        if len(chosen_nature) >= 24:
            break
        if rec[1] not in seen_urls:
            chosen_nature.append(rec)
            seen_urls.add(rec[1])

    vehicle_pool.sort(key=lambda x: (-x[0], x[1].lower()))

    manifest = {
        "source": "Mint CC0, Poly Haven (1K PBR), Quaternius & Kenney CC0",
        "license": "CC0 1.0 Universal",
        "people": [], "vehicles": [], "trees": [], "buildings": [], "props": []
    }

    # Balance across vehicle classes (ensure motos/scooters, SUVs, pickups, buses & sedans all get slots)
    per_cls = {}
    balanced_pool = []
    for item in vehicle_pool:
        c = item[4]
        if per_cls.get(c, 0) < 8:
            balanced_pool.append(item)
            per_cls[c] = per_cls.get(c, 0) + 1
    for item in vehicle_pool:
        if item not in balanced_pool:
            balanced_pool.append(item)

    chosen_vehicles = []
    for _score, name, url, raw, cls in balanced_pool:
        if len(chosen_vehicles) >= 34:
            break
        try:
            data = get(url, timeout=45, attempts=2)
            data = decompress_glb_if_needed(data, name)
            if not data:
                print(f"SKIP vehicle (Draco/meshopt/invalid): {name}")
                continue
            data = embed_glb_external_images(data, url)
            if len(data) > 6 * 1024 * 1024:
                print(f"SKIP vehicle (>6MB): {name}")
                continue
            idx = len(chosen_vehicles) + 1
            filename = f"vehicle_{idx:03d}.glb"
            (OUT / filename).write_bytes(data)
            rec_out = {
                "file": f"models/mint/{filename}",
                "name": name,
                "url": url,
                "bytes": len(data),
                "class": cls,
            }
            manifest["vehicles"].append(rec_out)
            chosen_vehicles.append((name, url, raw))
            print(f"Downloaded vehicles: {name} -> {filename} ({len(data):,} bytes)")
        except Exception as ex:
            print(f"SKIP vehicle ({ex}): {name}")

    # Buildings use exact 1:1 OSM polygon footprints in WorldGeometryBuilder for map accuracy

    jobs = []
    for group, records in (("people", chosen_people), ("trees", chosen_trees), ("props", chosen_nature + chosen_props)):
        for i, (name, url, raw) in enumerate(records, 1):
            filename = f"{group[:-1] if group != 'people' else 'person'}_{i:03d}.glb"
            jobs.append((group, i, name, url, raw, filename))

    def _fetch_one(job):
        group, i, name, url, raw, filename = job
        try:
            if url.startswith("polyhaven://"):
                data = pack_polyhaven_1k_glb(raw["aid"])
                if not data:
                    return (group, i, name, url, raw, filename, None, "polyhaven 1k pack skipped")
            else:
                data = get(url, timeout=60, attempts=3)
            data = decompress_glb_if_needed(data, name)
            if not data:
                return (group, i, name, url, raw, filename, None, "invalid or Draco/meshopt compressed GLB")
            if not url.startswith("polyhaven://"):
                data = embed_glb_external_images(data, url)
            (OUT / filename).write_bytes(data)
            return (group, i, name, url, raw, filename, len(data), None)
        except Exception as ex:
            return (group, i, name, url, raw, filename, None, str(ex))

    with ThreadPoolExecutor(max_workers=8) as pool:
        results = list(pool.map(_fetch_one, jobs))

    for group, i, name, url, raw, filename, size_b, err in results:
        if err is not None:
            print(f"SKIP {group}: {name} ({err})")
            continue
        rec_out = {
            "file": f"models/mint/{filename}",
            "name": name,
            "url": url,
            "bytes": size_b,
        }
        if group == "vehicles":
            rec_out["class"] = vehicle_classes.get(url, "sedan")
        elif group == "trees":
            rec_out["class"] = "palm" if "palm" in tokens(name) else "tree"
        elif group == "props":
            rec_out["class"] = raw.get("class") or "bench"
        manifest[group].append(rec_out)
        print(f"Downloaded {group}: {name} -> {filename} ({size_b:,} bytes)")

    (OUT / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    if not manifest["vehicles"]:
        print("WARNING: no uncompressed vehicle GLBs downloaded; built-in 3D vehicles will be used.")
    print(f"SUCCESS: {len(manifest['people'])} people + {len(manifest['vehicles'])} vehicles + {len(manifest['trees'])} trees + {len(manifest['props'])} props")


if __name__ == "__main__":
    main()
