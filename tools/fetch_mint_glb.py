#!/usr/bin/env python3
"""Fetch selected CC0 GLBs from Mint's public catalog into Android assets.

The GLBs are bundled in the APK and drawn at runtime by the game (see
engine/GlbModel.kt, engine/GlbAssets.kt and gl/PhnomPenhRenderer.kt).
The manifest gets a "class" per vehicle so the game can match each model to
the simulated vehicle type (sedan, suv, pickup, tuktuk, moto, bus, truck).
Trees are optional: if the catalog has none, the game keeps its built-in trees.
"""
import json, re, sys, time
from pathlib import Path
from urllib.request import Request, urlopen
from urllib.error import URLError, HTTPError

CATALOG_URLS = [
    "https://raw.githubusercontent.com/mintdotgg/free-3d-models/main/catalog.json",
    "https://raw.githubusercontent.com/mintdotgg/free-3d-models/main/data/catalog.json",
]
ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "app/src/main/assets/models/mint"
OUT.mkdir(parents=True, exist_ok=True)
UA = "Hh-Android-AssetBuilder/1.0 (+GitHub Actions)"

def get(url, timeout=60, attempts=5):
    last = None
    for attempt in range(1, attempts + 1):
        try:
            req = Request(url, headers={"User-Agent": UA, "Accept": "*/*"})
            with urlopen(req, timeout=timeout) as r:
                data = r.read()
                if not data:
                    raise RuntimeError("empty HTTP response")
                return data
        except Exception as exc:
            last = exc
            print(f"Attempt {attempt}/{attempts} failed: {url}: {exc}", file=sys.stderr)
            if attempt < attempts:
                time.sleep(min(2 ** attempt, 20))
    raise RuntimeError(f"Download failed after {attempts} attempts: {url}: {last}")

def walk(obj):
    if isinstance(obj, dict):
        if any(k in obj for k in ("glbUrl", "glb_url", "downloadUrl", "download_url")):
            yield obj
        for v in obj.values():
            yield from walk(v)
    elif isinstance(obj, list):
        for v in obj:
            yield from walk(v)

def field(d, *keys):
    for k in keys:
        v = d.get(k)
        if isinstance(v, str) and v.strip():
            return v.strip()
    return ""

def normalized(s):
    return re.sub(r"[^a-z0-9]+", " ", s.lower()).strip()

VEHICLE_CLASS_ORDER = ["sedan", "suv", "pickup", "tuktuk", "moto", "bus", "truck"]

def tokens(s):
    return [t for t in re.split(r"[^a-z0-9]+", s.lower()) if t]

def vehicle_class(name, hint=""):
    """Mirror of GlbLibraryBuilder.classifyVehicle in GlbAssets.kt.

    Returns "bicycle" for models to skip and "unknown" when no keyword matches
    (the game treats unknown as a sedan).
    """
    for text in (hint, name):
        t = tokens(text)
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
        if has("truck", "lorry", "semi", "trailer", "dumptruck"):
            return "truck"
        if has("suv", "jeep", "van", "minivan", "crossover", "offroad", "4x4"):
            return "suv"
        if has("sedan", "car", "hatchback", "coupe", "taxi", "police", "wagon", "limousine"):
            return "sedan"
    return "unknown"

TREE_WORDS = ("tree", "palm", "pine", "oak", "birch", "maple", "willow", "bamboo", "coconut", "banyan", "cypress", "spruce", "cedar")
TREE_EXCLUDE = (
    "crystal", "gem", "agave", "aloe", "cactus", "succulent", "mushroom", "fungus",
    "rock", "stone", "coral", "lily", "flower", "pot", "potted", "planter", "vase",
    "stump", "log", "logs", "christmas", "dead", "burnt", "firewood", "house", "treehouse",
    "sapling", "seedling", "bonsai", "bush", "shrub", "grass", "fern",
    "surgeon", "worker", "climber", "lumberjack", "arborist", "gardener", "farmer",
    "ranger", "forester", "cutter", "man", "woman", "person", "people", "human",
    "character", "guy", "girl", "boy", "doctor", "nurse", "officer", "guard",
    "pilot", "driver", "rider", "avatar", "npc"
)

def main():
    catalog = None
    errors = []
    for url in CATALOG_URLS:
        try:
            catalog = json.loads(get(url).decode("utf-8"))
            print("Catalog source:", url)
            break
        except Exception as e:
            errors.append(f"{url}: {e}")
    if catalog is None:
        raise SystemExit("Could not read Mint catalog:\n" + "\n".join(errors))

    people, vehicles = [], []
    seen = set()
    for d in walk(catalog):
        name = field(d, "name", "title", "label")
        url = field(d, "glbUrl", "glb_url", "downloadUrl", "download_url")
        cat = field(d, "category", "categoryName", "collection", "type")
        page = field(d, "url", "pageUrl", "modelUrl")
        if not name or not url or url in seen:
            continue
        seen.add(url)
        n, c = normalized(name), normalized(cat + " " + page)
        # Avoid obvious non-game and couple/group entries.
        if any(x in n for x in ("couple", "group", "crowd", "kitbash", "bundle")):
            continue
        rec = (name, url, d)
        if any(x in c for x in ("people", "person", "character", "human")):
            people.append(rec)
        elif any(x in c for x in ("vehicle", "car", "transport", "motorcycle", "truck", "bus")):
            vehicles.append(rec)

    # If category labels are absent, infer from names as a conservative fallback.
    if not people or not vehicles:
        for d in walk(catalog):
            name = field(d, "name", "title", "label")
            url = field(d, "glbUrl", "glb_url", "downloadUrl", "download_url")
            if not name or not url:
                continue
            n = normalized(name)
            rec = (name, url, d)
            if not people and any(x in n for x in ("man", "woman", "person", "character", "rider", "worker", "driver")):
                people.append(rec)
            if not vehicles and any(x in n for x in ("car", "sedan", "suv", "pickup", "tuk tuk", "tuk-tuk", "motorcycle", "scooter", "bus", "truck")):
                vehicles.append(rec)

    def choose(items, keywords, limit):
        ranked = []
        for rec in items:
            n = normalized(rec[0])
            score = sum(2 for k in keywords if k in n)
            ranked.append((score, rec))
        ranked.sort(key=lambda x: (-x[0], x[1][0].lower()))
        return [r for _, r in ranked[:limit]]

    # Prefer broadly useful city traffic and pedestrian models.
    realistic_people = [
        r for r in people
        if not any(x in tokens(r[0]) for x in (
            "chibi", "cartoon", "stylized", "lowpoly", "low", "poly", "voxel", "blocky", "minecraft", "pixel",
            "anime", "toy", "lego", "cute", "kid", "child", "baby", "robot", "zombie", "skeleton",
            "monster", "alien", "mascot", "plush"
        ))
    ]
    chosen_people = choose(
        realistic_people or people,
        ["realistic", "photoreal", "human", "asian", "casual", "street", "jeans", "jacket", "tshirt", "delivery", "driver", "worker"],
        24
    )

    # Optional trees (plants/palms). Any record whose category or name says tree/palm/plant.
    trees, tree_seen = [], set()
    for d in walk(catalog):
        name = field(d, "name", "title", "label")
        url = field(d, "glbUrl", "glb_url", "downloadUrl", "download_url")
        cat = field(d, "category", "categoryName", "collection", "type")
        page = field(d, "url", "pageUrl", "modelUrl")
        if not name or not url or url in tree_seen:
            continue
        nt = tokens(name)
        ct = tokens(cat + " " + page)
        if any(x in nt for x in TREE_EXCLUDE) or any(x in ct for x in (
            "crystal", "rock", "mushroom", "cactus", "people", "person", "character", "human", "avatar", "npc", "man", "woman"
        )):
            continue
        if any(w in nt for w in TREE_WORDS) or any(w in ct for w in ("tree", "trees")):
            tree_seen.add(url)
            trees.append((name, url, d))
    palms = [r for r in trees if "palm" in tokens(r[0])]
    others = [r for r in trees if "palm" not in tokens(r[0])]
    chosen_trees = sorted(palms, key=lambda r: r[0].lower())[:2] + sorted(others, key=lambda r: r[0].lower())[:4]
    # Up to 2 models per simulated vehicle class so traffic, motorbikes, tuk-tuks and buses all have a model.
    by_class = {c: [] for c in VEHICLE_CLASS_ORDER}
    for rec in sorted(vehicles, key=lambda r: r[0].lower()):
        cls = vehicle_class(rec[0])
        if cls in by_class and len(by_class[cls]) < 4:
            by_class[cls].append((rec, cls))
    chosen_vehicles = []
    vehicle_classes = {}
    for cls in VEHICLE_CLASS_ORDER:
        for rec, c in by_class[cls]:
            chosen_vehicles.append(rec)
            vehicle_classes[rec[1]] = c
    if not chosen_vehicles:
        chosen_vehicles = choose(vehicles, ["sedan", "suv", "pickup", "tuk tuk", "tuk-tuk", "motorcycle", "scooter", "bus"], 8)
        for rec in chosen_vehicles:
            cls = vehicle_class(rec[0])
            vehicle_classes[rec[1]] = cls if cls in VEHICLE_CLASS_ORDER else "sedan"
    if not chosen_people or not chosen_vehicles:
        raise SystemExit(
            f"Catalog parsed but category selection failed: people={len(people)}, vehicles={len(vehicles)}. "
            "Check Mint catalog schema before building."
        )

    manifest = {"source": "Mint public CC0 catalog", "license": "Check each model page/license before redistribution",
                "people": [], "vehicles": [], "trees": []}
    for group, records in (("people", chosen_people), ("vehicles", chosen_vehicles), ("trees", chosen_trees)):
        for i, (name, url, raw) in enumerate(records, 1):
            filename = f"{group[:-1] if group != 'people' else 'person'}_{i:02d}.glb"
            target = OUT / filename
            data = get(url, timeout=90, attempts=5)
            if len(data) < 20 or data[:4] != b"glTF":
                raise SystemExit(f"Invalid GLB response for {name}: {len(data)} bytes, header={data[:4]!r}")
            target.write_bytes(data)
            rec_out = {
                "file": f"models/mint/{filename}",
                "name": name,
                "url": url,
                "bytes": len(data),
                "triangles": raw.get("triangles") or raw.get("triangleCount")
            }
            if group == "vehicles":
                rec_out["class"] = vehicle_classes.get(url, "sedan")
            elif group == "trees":
                rec_out["class"] = "palm" if "palm" in tokens(name) else "tree"
            manifest[group].append(rec_out)
            print(f"Downloaded {group}: {name} -> {filename} ({len(data):,} bytes)")
    (OUT / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    for group in ("people", "vehicles"):
        if not manifest[group]:
            raise SystemExit(f"ERROR: no {group} GLB models downloaded")
    if not manifest["trees"]:
        print("WARNING: no tree GLBs found in the catalog; the game keeps its built-in trees", file=sys.stderr)
    for group in ("people", "vehicles", "trees"):
        for item in manifest[group]:
            local = ROOT / "app/src/main/assets" / item["file"]
            if not local.is_file() or local.stat().st_size != item["bytes"]:
                raise SystemExit(f"ERROR: downloaded asset missing or size mismatch: {local}")
    classes = sorted({v.get("class", "?") for v in manifest["vehicles"]})
    print(f"SUCCESS: {len(manifest['people'])} people GLBs + {len(manifest['vehicles'])} vehicle GLBs "
          f"(classes: {', '.join(classes)}) + {len(manifest['trees'])} tree GLBs")

if __name__ == "__main__":
    main()
