#!/usr/bin/env python3
"""Fetch curated CC0 GLBs from Poly Haven (1K PBR), Quaternius, and Kenney."""
import json, os, re, struct, sys, time
from pathlib import Path
from urllib.parse import urljoin
from urllib.request import Request, urlopen
from concurrent.futures import ThreadPoolExecutor

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "app/src/main/assets/models/mint"
OUT.mkdir(parents=True, exist_ok=True)
UA = "Hh-Android-AssetBuilder/1.0 (+GitHub Actions)"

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
        except Exception as exc:
            last = exc
            print(f"Attempt {attempt}/{attempts} failed: {url}: {exc}", file=sys.stderr)
            if attempt < attempts:
                time.sleep(min(2 ** attempt, 15))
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
    "wheel", "tire", "wagon", "cart", "carriage", "vintage", "1950", "1960",
}

TREE_EXCLUDE = {
    "dead", "bare", "dry", "winter", "snow", "ice", "autumn", "fall", "fallen",
    "stump", "trunk", "log", "wood", "pile", "stack", "plank", "branch", "twig",
    "mushroom", "fungus", "rock", "stone", "cactus", "crystal", "burnt", "charred",
    "spooky", "haunted", "pine", "spruce", "fir", "cypress", "cedar", "chop", "cut",
    "bush", "shrub", "fern", "grass", "flower", "lily", "reed", "bamboo",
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
}


def vehicle_priority_score(stem, cls):
    """Rank modern sports cars / sedans / SUVs ahead of utility vehicles."""
    tl = stem.lower()
    score = 0
    if cls == "sedan":
        score += 100
    elif cls == "suv":
        score += 70
    elif cls == "pickup":
        score += 50
    elif cls == "moto":
        score += 40
    for kw, pts in (
        ("supercar", 90), ("sports", 80), ("sport", 75), ("coupe", 70),
        ("sedan", 65), ("hatchback", 60), ("luxury", 55), ("race", 50),
        ("suv", 45), ("taxi", 35), ("police", 30), ("pickup", 25),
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


def fetch_polyhaven_candidates():
    """Query Poly Haven models API for outdoor trees & street props."""
    trees, props = [], []
    try:
        catalog = json.loads(get("https://api.polyhaven.com/assets?type=models", timeout=35, attempts=2).decode("utf-8"))
        for aid, info in sorted(catalog.items()):
            name = info.get("name") or aid
            cats = " ".join(info.get("categories") or [])
            tags = " ".join(info.get("tags") or [])
            t = set(tokens(f"{aid} {name} {cats} {tags}"))
            if t & POLYHAVEN_EXCLUDE:
                continue
            if (t & {"tree", "palm"}) and not has_bad_tree_sub(f"{aid} {name} {cats} {tags}"):
                trees.append((f"PolyHaven {name}", f"polyhaven://{aid}", {"source": "polyhaven", "aid": aid}))
            elif t & {"bench", "streetlight", "lamppost", "fountain", "planter"}:
                props.append((f"PolyHaven {name}", f"polyhaven://{aid}", {"source": "polyhaven", "aid": aid}))
        print(f"Poly Haven CC0 API: {len(trees)} tree candidates, {len(props)} prop candidates")
    except Exception as exc:
        print(f"Poly Haven API skipped: {exc}", file=sys.stderr)
    return trees[:6], props[:4]


def fetch_github_glb_tree(owner, repo):
    for branch in ("main", "master"):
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
    ph_trees, ph_props = fetch_polyhaven_candidates()
    q_files = fetch_github_glb_tree("trebeljahr", "quaternius-showcase")
    k_files = fetch_github_glb_tree("KenneyNL", "Starter-Kit-City-Builder")
    kc_files = fetch_github_glb_tree("CagriCatik", "RaceTrack")
    ks_files = fetch_github_glb_tree("SublimeCT", "hole.io.webrtc")
    kt_files = fetch_github_glb_tree("tdrose01", "city-builder")

    chosen_people = []
    vehicle_pool = []
    building_pool = []
    chosen_trees = list(ph_trees)
    chosen_props = list(ph_props)
    vehicle_classes = {}
    seen_urls = {r[1] for r in chosen_trees + chosen_props}

    # 1. Quaternius CC0 models (people, vehicles, trees, benches)
    for path, url in sorted(q_files, key=lambda x: x[0].lower()):
        pl = path.lower()
        if not pl.startswith("public/glb/") or url in seen_urls:
            continue
        parts = path.split("/")
        pack = parts[2].lower() if len(parts) > 2 else ""
        stem = Path(path).stem
        t = set(tokens(stem + " " + pack))

        if ("men" in pack or "women" in pack or "character" in pack or "people" in pack) and not (t & PEOPLE_EXCLUDE):
            if len(chosen_people) < 4:
                chosen_people.append((f"Quaternius {stem}", url, {"source": "quaternius"}))
                seen_urls.add(url)
        elif any(k in pl for k in ("vehicle", "car", "transport", "city")) and not (t & VEHICLE_EXCLUDE):
            cls = vehicle_class(stem)
            if cls in VEHICLE_CLASS_ORDER:
                vehicle_pool.append((vehicle_priority_score(stem, cls), f"Quaternius {stem}", url, {"source": "quaternius"}, cls))
                seen_urls.add(url)
        elif any(k in pl for k in ("nature", "tree", "forest", "plant")) and not has_bad_tree_sub(pl):
            if t & {"tree", "palm", "coconut", "oak"} and len(chosen_trees) < 16:
                chosen_trees.append((f"Quaternius {stem}", url, {"source": "quaternius"}))
                seen_urls.add(url)
        elif "bench" in t and not (t & {"workbench"}) and len(chosen_props) < 8:
            chosen_props.append((f"Quaternius {stem}", url, {"source": "quaternius"}))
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
                if t & VEHICLE_EXCLUDE or t & {"debris", "cone", "door", "spoiler"}:
                    continue
                cls = vehicle_class(stem)
                if cls in VEHICLE_CLASS_ORDER:
                    vehicle_pool.append((vehicle_priority_score(stem, cls) + 25, f"Kenney {stem}", url, {"source": "kenney"}, cls))
                    seen_urls.add(url)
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
        cls = vehicle_class(stem)
        if cls in VEHICLE_CLASS_ORDER and not (t & VEHICLE_EXCLUDE):
            vehicle_pool.append((vehicle_priority_score(stem, cls), f"Kenney {stem}", url, {"source": "kenney"}, cls))
            seen_urls.add(url)
        elif (t & {"tree", "palm"}) and not has_bad_tree_sub(path) and len(chosen_trees) < 20:
            chosen_trees.append((f"Kenney {stem}", url, {"source": "kenney"}))
            seen_urls.add(url)
        elif (t & {"bench", "streetlight", "lamppost", "planter", "fountain", "hydrant"}) and len(chosen_props) < 14:
            chosen_props.append((f"Kenney {stem}", url, {"source": "kenney"}))
            seen_urls.add(url)

    # Use only complete multi-part/wheeled vehicles (fallback to built-in 3D SportsCoupe if none)

    vehicle_pool.sort(key=lambda x: (-x[0], x[1].lower()))

    manifest = {
        "source": "Poly Haven (1K PBR), Quaternius & Kenney CC0",
        "license": "CC0 1.0 Universal",
        "people": [], "vehicles": [], "trees": [], "buildings": [], "props": []
    }

    # Pre-filter vehicles in priority order so Draco/meshopt GLBs don't consume the 14-car cap
    chosen_vehicles = []
    for _score, name, url, raw, cls in vehicle_pool:
        if len(chosen_vehicles) >= 14:
            break
        try:
            data = get(url, timeout=45, attempts=2)
            if not is_uncompressed_glb(data):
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

    # Pre-filter uncompressed modern Kenney City Kit building GLBs (up to 18 distinct models)
    chosen_buildings = 0
    seen_bnames = set()
    for name, url, bcls in building_pool:
        if chosen_buildings >= 24:
            break
        bkey = name.lower()
        if bkey in seen_bnames:
            continue
            break
        try:
            data = get(url, timeout=45, attempts=2)
            if not is_uncompressed_glb(data) or not has_rich_appearance(data) or len(data) > 6 * 1024 * 1024:
                print(f"SKIP building (Draco/meshopt/oversized): {name}")
                continue
            data = embed_glb_external_images(data, url)
            seen_bnames.add(bkey)
            chosen_buildings += 1
            filename = f"building_{chosen_buildings:03d}.glb"
            (OUT / filename).write_bytes(data)
            manifest["buildings"].append({
                "file": f"models/mint/{filename}",
                "name": name,
                "url": url,
                "bytes": len(data),
                "class": bcls,
            })
            print(f"Downloaded buildings: {name} -> {filename} ({len(data):,} bytes)")
        except Exception as ex:
            print(f"SKIP building ({ex}): {name}")

    jobs = []
    for group, records in (("people", chosen_people), ("trees", chosen_trees), ("props", chosen_props)):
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
            if not is_uncompressed_glb(data):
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
            rec_out["class"] = "bench"
        manifest[group].append(rec_out)
        print(f"Downloaded {group}: {name} -> {filename} ({size_b:,} bytes)")

    (OUT / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    if not manifest["vehicles"]:
        print("WARNING: no uncompressed vehicle GLBs downloaded; built-in 3D vehicles will be used.")
    print(f"SUCCESS: {len(manifest['people'])} people + {len(manifest['vehicles'])} vehicles + {len(manifest['trees'])} trees + {len(manifest['props'])} props")


if __name__ == "__main__":
    main()
