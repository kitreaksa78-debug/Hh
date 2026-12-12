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
    "dead", "bare", "dry", "winter", "snow", "ice", "autumn", "fall", "stump",
    "log", "logs", "branch", "twig", "mushroom", "fungus", "rock", "stone",
    "cactus", "crystal", "burnt", "charred", "spooky", "haunted", "pine",
    "spruce", "fir", "cypress", "cedar",
}

POLYHAVEN_EXCLUDE = {
    "interior", "food", "fruit", "vegetable", "pot", "vase", "cup", "mug",
    "chair", "table", "bed", "sofa", "rock", "cliff", "mushroom", "dead",
    "stump", "log", "indoor", "kitchen", "bathroom", "book", "shoe", "boot",
    "barrel", "crate", "pallet", "cardboard", "trash", "garbage",
}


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
            if (t & {"tree", "palm", "shrub", "bush"}) and not (t & TREE_EXCLUDE):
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

    chosen_people = []
    chosen_vehicles = []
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
            if cls in VEHICLE_CLASS_ORDER and len(chosen_vehicles) < 10:
                chosen_vehicles.append((f"Quaternius {stem}", url, {"source": "quaternius"}))
                vehicle_classes[url] = cls
                seen_urls.add(url)
        elif any(k in pl for k in ("nature", "tree", "forest", "plant")) and not (t & TREE_EXCLUDE):
            if t & {"tree", "palm", "coconut", "oak"} and len(chosen_trees) < 16:
                chosen_trees.append((f"Quaternius {stem}", url, {"source": "quaternius"}))
                seen_urls.add(url)
        elif "bench" in t and not (t & {"workbench"}) and len(chosen_props) < 8:
            chosen_props.append((f"Quaternius {stem}", url, {"source": "quaternius"}))
            seen_urls.add(url)

    # 2. Kenney CC0 Starter-Kit-City-Builder (lightweight vehicles, trees, benches)
    for path, url in sorted(k_files, key=lambda x: x[0].lower()):
        if url in seen_urls:
            continue
        stem = Path(path).stem
        t = set(tokens(stem))
        if t & {"road", "pavement", "grass", "water", "building", "house", "shop", "tower", "skyscraper", "tile"}:
            continue
        cls = vehicle_class(stem)
        if cls in VEHICLE_CLASS_ORDER and not (t & VEHICLE_EXCLUDE) and len(chosen_vehicles) < 14:
            chosen_vehicles.append((f"Kenney {stem}", url, {"source": "kenney"}))
            vehicle_classes[url] = cls
            seen_urls.add(url)
        elif (t & {"tree", "palm"}) and not (t & TREE_EXCLUDE) and len(chosen_trees) < 20:
            chosen_trees.append((f"Kenney {stem}", url, {"source": "kenney"}))
            seen_urls.add(url)
        elif "bench" in t and len(chosen_props) < 12:
            chosen_props.append((f"Kenney {stem}", url, {"source": "kenney"}))
            seen_urls.add(url)

    if not chosen_vehicles:
        raise SystemExit("ERROR: no CC0 vehicle GLBs found from Quaternius or Kenney")

    manifest = {
        "source": "Poly Haven (1K PBR), Quaternius & Kenney CC0",
        "license": "CC0 1.0 Universal",
        "people": [], "vehicles": [], "trees": [], "buildings": [], "props": []
    }
    jobs = []
    for group, records in (("people", chosen_people), ("vehicles", chosen_vehicles), ("trees", chosen_trees), ("props", chosen_props)):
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
            if len(data) < 20 or data[:4] != b"glTF":
                return (group, i, name, url, raw, filename, None, f"invalid header {data[:4]!r}")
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
        raise SystemExit("ERROR: no vehicle GLB models downloaded")
    print(f"SUCCESS: {len(manifest['people'])} people + {len(manifest['vehicles'])} vehicles + {len(manifest['trees'])} trees + {len(manifest['props'])} props")


if __name__ == "__main__":
    main()
