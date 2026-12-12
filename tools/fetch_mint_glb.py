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
from concurrent.futures import ThreadPoolExecutor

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

PEOPLE_EXCLUDE = {
    # Anatomy, organs, and isolated body parts
    "anatomy", "anatomical", "organ", "organs", "eye", "eyeball", "eyes", "iris", "pupil",
    "heart", "cardiac", "mouth", "teeth", "tooth", "jaw", "tongue", "lip", "lips",
    "hand", "hands", "finger", "fingers", "thumb", "palm", "fist", "wrist",
    "foot", "feet", "toe", "toes", "ankle", "arm", "arms", "leg", "legs", "knee",
    "head", "heads", "face", "faces", "skull", "cranium", "brain", "ear", "ears", "nose",
    "lung", "lungs", "liver", "kidney", "kidneys", "stomach", "intestine", "colon",
    "pancreas", "spleen", "bladder", "thyroid", "spine", "vertebra", "rib", "ribcage",
    "pelvis", "femur", "bone", "bones", "muscle", "muscles", "vein", "veins",
    "artery", "arteries", "nerve", "nerves", "blood", "cell", "dna", "embryo", "fetus",
    "bust", "torso", "mannequin", "statue", "sculpture", "corpse",
    # Standalone clothing / props
    "mask", "helmet", "shoe", "shoes", "boot", "boots", "glove", "gloves", "hat",
    # Non-realistic / non-adult / fantasy
    "chibi", "cartoon", "stylized", "lowpoly", "voxel", "blocky", "minecraft", "pixel",
    "anime", "toy", "lego", "cute", "kid", "child", "baby", "robot", "cyborg",
    "zombie", "skeleton", "mummy", "ghost", "monster", "alien", "mascot", "plush",
    "dress", "gown", "skirt", "robe", "trench", "cape", "cloak", "bridal", "wedding",
}

PEOPLE_FULL_BODY_WORDS = {
    "man", "woman", "person", "people", "human", "pedestrian", "worker", "driver",
    "rider", "student", "doctor", "nurse", "officer", "guard", "chef", "farmer",
    "businessman", "businesswoman", "girl", "boy", "guy", "lady", "gentleman",
    "athlete", "runner", "walker", "tourist", "citizen", "soldier", "police",
    "firefighter", "delivery", "courier", "mechanic", "engineer", "waiter",
    "waitress", "bartender", "security", "passenger", "commuter",
}

VEHICLE_EXCLUDE = {
    "airport", "catering", "airstair", "pushback", "tug", "baggage", "runway",
    "tank", "armored", "apc", "military", "cannon", "turret", "missile", "humvee",
    "tractor", "harvester", "combine", "excavator", "bulldozer", "crane", "forklift",
    "loader", "grader", "roller", "steamroller", "backhoe",
    "train", "locomotive", "tram", "subway", "carriage", "stagecoach", "chariot",
    "wagon", "cart", "wheelbarrow",
    "spaceship", "spacecraft", "rocket", "ufo", "hover", "scifi", "futuristic", "mech",
    "toy", "rc", "lego", "antique", "vintage", "1900", "1910", "1920", "1930",
    "steampunk", "boat", "ship", "yacht", "submarine", "plane", "airplane", "jet",
    "helicopter", "drone", "bicycle", "bmx", "tricycle", "unicycle",
    "mail", "postal", "post", "usps", "ups", "fedex", "gift", "present", "santa", "christmas",
    "icecream", "hotdog", "cartoon", "stylized", "lowpoly", "chibi", "retro", "classic",
    "vintage", "old", "rusty", "wreck", "1920", "1930", "1940", "1950", "1960", "1970", "1980",
}

def vehicle_class(name, hint=""):
    """Mirror of GlbLibraryBuilder.classifyVehicle in GlbAssets.kt."""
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
        if has("sedan", "car", "hatchback", "coupe", "taxi", "police", "limousine"):
            return "sedan"
    return "unknown"

BUILDING_WORDS = (
    "building", "house", "villa", "apartment", "shophouse", "shop", "store",
    "cafe", "office", "tower", "skyscraper", "hotel", "restaurant", "market",
    "pavilion", "cottage", "townhouse", "condo", "residence", "mansion", "bank"
)
BUILDING_EXCLUDE = (
    "ruin", "ruins", "castle", "fortress", "dungeon", "medieval", "fantasy",
    "waitress", "waiter", "chef", "hand", "finger", "phone", "smartphone", "eiffel",
    "necromancer", "wizard", "magic", "pet", "paw", "cheese", "trophy", "clock",
    "church", "chapel", "shrine", "temple", "palace", "monument", "dragon", "goblin", "orc", "zombie",
    "donut", "ice", "cream", "icecream", "cupcake", "candy", "motorcycle", "moto", "bowling", "ball", "sphere", "orb", "globe", "arabian", "desert", "adobe", "mosque",
    "scifi", "cyberpunk", "futuristic", "space", "alien", "interior", "room",
    "furniture", "chair", "table", "bed", "sofa", "door", "window", "wall",
    "kit", "modular", "pack", "city", "block", "street", "bridge", "statue",
    "toy", "lego", "minecraft", "voxel", "pixel", "dollhouse", "birdhouse",
    "doghouse", "treehouse", "greenhouse", "warehouse_kit", "destroyed", "burned",
    "lowpoly", "stylized", "cartoon", "isometric", "diorama", "abstract",
    "billboard", "sign", "awning", "booth", "tent", "shed", "barn", "windmill",
    "lighthouse", "pyramid", "cathedral", "helicopter", "helipad", "chopper", "aircraft", "airplane", "plane",
    "rock", "cliff", "cave", "boulder", "stone", "mountain", "hill", "abandoned", "derelict",
    "damaged", "broken", "moss", "overgrown", "dirty", "grunge", "rust", "rusty", "slum",
    "shanty", "hut", "cabin", "stall", "stand", "vendor", "cart", "door", "entrance",
    "photogrammetry", "scan", "raw", "stilt", "stilts", "carport", "parking", "garage",
    "victorian", "gothic", "pagoda", "japanese", "chinese", "igloo", "silo", "farmhouse",
    "unfinished", "construction", "scaffold", "container", "cutaway", "section", "floorplan", "exploded", "ai", "generated", "meshy", "tripo", "luma", "rodin", "scanned", "lidar", "polycam"
)

def building_class(name):
    t = set(tokens(name))
    if t & {"tower", "skyscraper", "office", "apartment", "condo", "hotel", "bank"}:
        return "tower"
    if t & {"shop", "store", "cafe", "restaurant", "market", "shophouse"}:
        return "shop"
    if t & {"house", "villa", "cottage", "townhouse", "mansion", "residence"}:
        return "house"
    return "building"

TREE_WORDS = ("tree", "palm", "pine", "oak", "birch", "maple", "willow", "bamboo", "coconut", "banyan", "cypress", "spruce", "cedar")
TREE_EXCLUDE = (
    "crystal", "gem", "agave", "aloe", "cactus", "succulent", "mushroom", "fungus",
    "rock", "stone", "coral", "lily", "flower", "pot", "potted", "planter", "vase",
    "stump", "log", "logs", "christmas", "dead", "burnt", "firewood", "house", "treehouse",
    "sapling", "seedling", "bonsai", "bush", "shrub", "grass", "fern",
    "surgeon", "worker", "climber", "lumberjack", "arborist", "gardener", "farmer",
    "ranger", "forester", "cutter", "man", "woman", "person", "people", "human",
    "character", "guy", "girl", "boy", "doctor", "nurse", "officer", "guard",
    "pilot", "driver", "rider", "avatar", "npc",
    "lowpoly", "stylized", "cartoon", "leafless", "snow", "winter", "autumn", "bare",
    "frog", "toad", "lizard", "gecko", "snake", "turtle", "bird", "fish", "crab",
    "insect", "bug", "butterfly", "spider", "animal", "creature", "monster",
    "dinosaur", "dragon", "gnome", "fairy", "cone", "lamp", "helicopter",
    "leaf", "leaves", "foliage", "frond", "branch", "twig", "voxel", "cube", "block", "blocky", "toon", "flat",
    "bamboo", "stalk", "cane", "reed", "banyan", "umbrella", "blob", "sphere", "ball"
)


def fetch_github_glb_tree(owner, repo):
    """Discover .glb files in a public GitHub repo via Git Trees API (safe fallback on error)."""
    for branch in ("main", "master"):
        api_url = f"https://api.github.com/repos/{owner}/{repo}/git/trees/{branch}?recursive=1"
        try:
            data = json.loads(get(api_url, timeout=30, attempts=2).decode("utf-8"))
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
            print(f"Optional GitHub source {owner}/{repo}@{branch} skipped: {exc}", file=sys.stderr)
    return []


def collect_extra_cc0_models():
    """Fetch curated CC0 GLB records from Quaternius & Kenney alongside Mint."""
    extra_vehicles = []
    extra_trees = []
    extra_benches = []

    # 1. Quaternius CC0 showcase (public/glb/<pack>/<model>.glb)
    q_files = fetch_github_glb_tree("trebeljahr", "quaternius-showcase")
    for path, url in q_files:
        pl = path.lower()
        if not pl.startswith("public/glb/"):
            continue
        stem = Path(path).stem
        t = set(tokens(stem + " " + path.split("/")[2]))
        if t & {"tank", "spaceship", "mech", "dino", "dinosaur", "animal", "zombie", "monster", "skeleton", "dungeon", "scifi", "medieval", "weapon", "sword", "gun", "wheel", "tire"}:
            continue
        if any(k in pl for k in ("vehicle", "car", "transport", "city")) and not (t & VEHICLE_EXCLUDE):
            cls = vehicle_class(stem)
            if cls in VEHICLE_CLASS_ORDER:
                extra_vehicles.append((f"Quaternius {stem}", url, {"source": "quaternius"}, cls))
        elif any(k in pl for k in ("nature", "tree", "forest", "plant")) and not (t & set(TREE_EXCLUDE)):
            if t & {"tree", "palm", "coconut", "oak"}:
                extra_trees.append((f"Quaternius {stem}", url, {"source": "quaternius"}))
        elif "bench" in t and not (t & {"workbench"}):
            extra_benches.append((f"Quaternius {stem}", url, {"source": "quaternius"}))

    # 2. Kenney CC0 Starter-Kit-City-Builder (models/*.glb)
    k_files = fetch_github_glb_tree("KenneyNL", "Starter-Kit-City-Builder")
    for path, url in k_files:
        stem = Path(path).stem
        t = set(tokens(stem))
        if t & {"road", "pavement", "grass", "water", "building", "house", "shop", "tower", "skyscraper", "tile"}:
            continue
        cls = vehicle_class(stem)
        if cls in VEHICLE_CLASS_ORDER and not (t & VEHICLE_EXCLUDE):
            extra_vehicles.append((f"Kenney {stem}", url, {"source": "kenney"}, cls))
        elif t & {"tree", "palm"} and not (t & set(TREE_EXCLUDE)):
            extra_trees.append((f"Kenney {stem}", url, {"source": "kenney"}))
        elif "bench" in t:
            extra_benches.append((f"Kenney {stem}", url, {"source": "kenney"}))

    return extra_vehicles, extra_trees, extra_benches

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
        nt = set(tokens(name))
        ct = set(tokens(cat + " " + page))
        if any(x in n for x in ("couple", "group", "crowd", "kitbash", "bundle")):
            continue
        rec = (name, url, d)
        if any(x in c for x in ("people", "person", "character", "human")) and "anatomy" not in ct:
            if not (nt & PEOPLE_EXCLUDE) and (nt & PEOPLE_FULL_BODY_WORDS or "human" in nt or "person" in nt):
                people.append(rec)
        elif any(x in c for x in ("vehicle", "car", "transport", "motorcycle", "truck", "bus")):
            if not (nt & VEHICLE_EXCLUDE):
                vehicles.append(rec)

    # Fallback scan if category labels were sparse
    if not people or not vehicles:
        for d in walk(catalog):
            name = field(d, "name", "title", "label")
            url = field(d, "glbUrl", "glb_url", "downloadUrl", "download_url")
            cat = field(d, "category", "categoryName", "collection", "type")
            if not name or not url:
                continue
            nt = set(tokens(name))
            ct = set(tokens(cat))
            rec = (name, url, d)
            if not people and "anatomy" not in ct and not (nt & PEOPLE_EXCLUDE) and (nt & PEOPLE_FULL_BODY_WORDS):
                people.append(rec)
            if not vehicles and not (nt & VEHICLE_EXCLUDE) and any(x in nt for x in ("car", "sedan", "suv", "pickup", "tuktuk", "motorcycle", "scooter", "bus", "truck")):
                vehicles.append(rec)

    def is_woman_rec(rec):
        t = set(tokens(rec[0]))
        return bool(t & {"woman", "women", "female", "lady", "girl", "businesswoman", "waitress"})

    def is_man_rec(rec):
        t = set(tokens(rec[0]))
        return not is_woman_rec(rec) and bool(
            t & {"man", "men", "male", "gentleman", "guy", "boy", "businessman", "policeman", "worker", "farmer", "officer", "guard", "chef", "driver", "mechanic", "engineer", "courier"}
        )

    def score_person(rec):
        t = set(tokens(rec[0]))
        kws = {"realistic", "photoreal", "human", "asian", "casual", "street", "jeans", "jacket", "tshirt", "shirt", "pants", "sneakers", "driver", "worker", "business", "sport", "modern"}
        return sum(2 for k in kws if k in t)

    men_pool = sorted([r for r in people if is_man_rec(r)], key=lambda r: (-score_person(r), r[0].lower()))
    women_pool = sorted([r for r in people if is_woman_rec(r)], key=lambda r: (-score_person(r), r[0].lower()))
    other_pool = sorted([r for r in people if not is_man_rec(r) and not is_woman_rec(r)], key=lambda r: (-score_person(r), r[0].lower()))

    chosen_people = []
    seen_p = set()
    # Balance 50 men + 50 women (total 100) so pedestrians are not all women
    for pool, quota in ((men_pool, 50), (women_pool, 50)):
        for rec in pool:
            if len([x for x in chosen_people if x[1] != ""]) >= 100:
                break
            if rec[1] not in seen_p:
                chosen_people.append(rec)
                seen_p.add(rec[1])
                quota -= 1
                if quota <= 0:
                    break
    for pool in (men_pool, women_pool, other_pool):
        for rec in pool:
            if len(chosen_people) >= 100:
                break
            if rec[1] not in seen_p:
                chosen_people.append(rec)
                seen_p.add(rec[1])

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
            "crystal", "rock", "mushroom", "cactus", "dead", "bare", "dry", "winter", "autumn", "fall", "orange", "red", "yellow", "pink", "purple", "stump", "log", "branch", "pot", "potted", "bonsai", "snow", "ice", "spooky", "haunted", "twisted", "deadwood", "burnt", "charred", "baobab", "sparse", "twig", "blue", "pine", "spruce", "fir", "cypress", "cedar", "silver", "white", "lowpoly", "stylized", "cartoon", "minecraft", "voxel", "people", "person", "character", "human", "avatar", "npc", "man", "woman", "anatomy"
        )):
            continue
        if any(w in nt for w in TREE_WORDS) or any(w in ct for w in ("tree", "trees")):
            tree_seen.add(url)
            trees.append((name, url, d))
    def tree_score(rec):
        t = set(tokens(rec[0]))
        s = sum(2 for kw in ("realistic", "tropical", "palm", "coconut", "royal", "banana", "banyan", "leafy", "green") if kw in t)
        return -s, rec[0].lower()
    palms = sorted([r for r in trees if "palm" in tokens(r[0]) or "coconut" in tokens(r[0])], key=tree_score)
    others = sorted([r for r in trees if r not in palms], key=tree_score)
    chosen_trees = palms[:6] + others[:14]

    buildings, bld_seen = [], set()
    for d in walk(catalog):
        name = field(d, "name", "title", "label")
        url = field(d, "glbUrl", "glb_url", "downloadUrl", "download_url")
        cat = field(d, "category", "categoryName", "collection", "type")
        page = field(d, "url", "pageUrl", "modelUrl")
        if not name or not url or url in bld_seen:
            continue
        desc = field(d, "description", "tags", "author", "source")
        nt = set(tokens(name))
        ct = set(tokens(cat + " " + page))
        dt = set(tokens(desc + " " + url))
        scan_kws = {"photogrammetry", "scan", "scanned", "lidar", "polycam", "meshy", "tripo", "luma", "rodin", "stilt", "stilts", "carport"}
        if (nt & set(BUILDING_EXCLUDE)) or (dt & scan_kws) or (ct & {"people", "person", "character", "human", "vehicle", "car", "anatomy", "furniture", "scifi", "fantasy"}):
            continue
        if (nt & set(BUILDING_WORDS)):
            bld_seen.add(url)
            buildings.append((name, url, d))

    def bld_score(rec):
        t = set(tokens(rec[0]))
        s = 0
        for kw in ("realistic", "photoreal", "modern", "city", "urban", "shophouse", "tropical", "asian", "house", "villa", "apartment", "condo", "commercial", "office", "tower", "shop", "storefront", "cafe", "bakery", "hotel", "townhouse", "building"):
            if kw in t:
                s += 2
        return -s, rec[0].lower()

    bld_caps = {"house": 28, "shop": 22, "tower": 18, "building": 12}
    bld_by_cls = {k: [] for k in bld_caps}
    ranked_blds = sorted(buildings, key=bld_score)
    for rec in ranked_blds:
        bc = building_class(rec[0])
        if len(bld_by_cls[bc]) < bld_caps[bc]:
            bld_by_cls[bc].append(rec)
    chosen_buildings = [r for k in ("house", "shop", "tower", "building") for r in bld_by_cls[k]]
    if len(chosen_buildings) < 80:
        picked_b = {r[1] for r in chosen_buildings}
        for rec in ranked_blds:
            if len(chosen_buildings) >= 80:
                break
            if rec[1] not in picked_b:
                chosen_buildings.append(rec)
                picked_b.add(rec[1])

    # Rank sleek modern GTA-style street vehicles & motos first (total up to 100)
    def veh_score(rec):
        t = set(tokens(rec[0]))
        s = 0
        for kw in ("modern", "city", "street", "sedan", "suv", "hatchback", "coupe", "sport", "supercar", "hypercar", "muscle", "luxury", "gt", "taxi", "police", "pickup", "motorcycle", "sportbike", "scooter", "moped", "tuktuk", "bus", "coach"):
            if kw in t:
                s += 2
        return -s, rec[0].lower()

    class_caps = {"sedan": 24, "suv": 20, "pickup": 15, "moto": 22, "tuktuk": 7, "bus": 6, "truck": 6}
    by_class = {c: [] for c in VEHICLE_CLASS_ORDER}
    ranked_vehicles = sorted(vehicles, key=veh_score)
    for rec in ranked_vehicles:
        cls = vehicle_class(rec[0])
        if cls in by_class and len(by_class[cls]) < class_caps.get(cls, 12):
            by_class[cls].append((rec, cls))
    # Fill up to 100 total if any class had fewer models in catalog
    total_v = sum(len(v) for v in by_class.values())
    if total_v < 100:
        picked_urls = {rec[1] for lst in by_class.values() for rec, _ in lst}
        for rec in ranked_vehicles:
            if total_v >= 100:
                break
            cls = vehicle_class(rec[0])
            if cls in by_class and rec[1] not in picked_urls:
                by_class[cls].append((rec, cls))
                picked_urls.add(rec[1])
                total_v += 1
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

    props, prop_seen = [], set()
    prop_keywords = {
        "bench", "streetlight", "lamppost",
        "busstop", "signpost", "fountain", "planter", "flowerbed", "gazebo", "hydrant",
        "stoplight", "boat", "speedboat", "yacht", "ferry", "kayak", "canoe"
    }
    prop_exclude = {
        "flag", "banner", "atv", "quad", "buggy", "vehicle", "car", "truck", "bus", "motorcycle", "scooter", "hydrant", "hanging", "basket", "barrel", "crate", "trash", "garbage", "dumpster",
        "vise", "clamp", "tool", "wrench", "hammer", "drill", "saw", "lathe", "anvil",
        "workbench", "bamboo", "pipe", "lion", "gargoyle", "donut", "ice", "cream",
        "icecream", "cupcake", "candy", "potted", "bowling", "ball", "sphere", "orb", "globe", "snow", "christmas",
        "human", "person", "man", "woman", "character", "anatomy", "toy", "lego", "cartoon",
        "minecraft", "voxel", "furniture", "bedroom", "sofa", "desk", "table", "chair",
        "pumpkin", "jack", "halloween", "lantern", "candle", "bowl", "cup", "mug", "plate",
        "food", "fruit", "vegetable", "spooky", "skull", "ghost", "cube", "box",
        "cone", "pylon", "oil", "genie", "aladdin", "teapot", "magic",
        "helicopter", "helipad", "chopper", "aircraft", "airplane", "plane"
    }
    for d in walk(catalog):
        name = field(d, "name", "title", "label")
        url = field(d, "glbUrl", "glb_url", "downloadUrl", "download_url")
        cat = field(d, "category", "categoryName", "collection", "type")
        if not name or not url or url in prop_seen:
            continue
        nt = set(tokens(name))
        ct = set(tokens(cat))
        if nt & prop_exclude or ct & prop_exclude:
            continue
        if nt & prop_keywords:
            prop_seen.add(url)
            props.append((name, url, d))
    def prop_class(name):
        t = set(tokens(name))
        if t & {"boat", "speedboat", "yacht", "ferry", "kayak", "canoe"}:
            return "boat"
        if t & {"lamp", "streetlight", "lamppost", "traffic", "stoplight"}:
            return "lamp"
        if "bench" in t:
            return "bench"
        return "park"
    chosen_props = []
    for want_cls, quota in (("boat", 10), ("bench", 12), ("lamp", 12), ("park", 14)):
        cands = [r for r in sorted(props, key=lambda x: x[0].lower()) if prop_class(r[0]) == want_cls]
        chosen_props.extend(cands[:quota])

    # Single test player + single modern car for city exploration
    chosen_people = (men_pool[:1] if men_pool else chosen_people[:1])
    vintage_kws = {
        "vintage", "classic", "retro", "antique", "old", "cadillac", "hotrod", "rusty", "wreck",
        "chevy", "chevrolet", "belair", "impala", "buick", "pontiac", "oldsmobile", "chrysler",
        "mercury", "studebaker", "packard", "lincoln", "cruiser", "lowrider", "noir", "mafia",
        "50s", "60s", "70s", "80s", "1940", "1950", "1951", "1952", "1953", "1954", "1955",
        "1956", "1957", "1958", "1959", "1960", "1965", "1970", "1980"
    }
    sport_kws = {"supercar", "hypercar", "sportscar", "sport", "sports", "coupe", "gt", "lamborghini", "ferrari", "porsche", "audi", "bmw", "tesla", "gtr", "mustang", "camaro", "corvette", "modern"}
    modern_sedans = [r for r in ranked_vehicles if vehicle_class(r[0]) in ("sedan", "suv", "unknown") and not (set(tokens(r[0])) & vintage_kws)]
    hyper_kws = {"supercar", "hypercar", "sportscar", "lamborghini", "ferrari", "porsche", "mclaren", "bugatti", "audi", "bmw", "gtr", "tesla", "corvette"}
    hyper_pool = [r for r in ranked_vehicles if (set(tokens(r[0])) & hyper_kws) and not (set(tokens(r[0])) & vintage_kws)]
    sport_pool = hyper_pool or [r for r in ranked_vehicles if (set(tokens(r[0])) & sport_kws) and not (set(tokens(r[0])) & vintage_kws)]
    chosen_vehicles = (sport_pool[:1] if sport_pool else (modern_sedans[:1] if modern_sedans else ranked_vehicles[:1]))
    for rec in chosen_vehicles:
        vehicle_classes[rec[1]] = "sedan"

    # Enrich with curated lightweight CC0 vehicles, trees & benches from Quaternius & Kenney
    q_vehicles, q_trees, q_benches = collect_extra_cc0_models()
    seen_extra_urls = {r[1] for r in chosen_vehicles}
    extra_caps = {"sedan": 2, "suv": 2, "pickup": 1, "moto": 2, "bus": 1, "truck": 1}
    extra_counts = {k: 0 for k in extra_caps}
    for name, url, raw, cls in q_vehicles:
        if url in seen_extra_urls:
            continue
        if cls in extra_caps and extra_counts[cls] < extra_caps[cls]:
            chosen_vehicles.append((name, url, raw))
            vehicle_classes[url] = cls
            seen_extra_urls.add(url)
            extra_counts[cls] += 1
    seen_tree_urls = {r[1] for r in chosen_trees}
    for rec in q_trees[:8]:
        if rec[1] not in seen_tree_urls:
            chosen_trees.append(rec)
            seen_tree_urls.add(rec[1])
    seen_prop_urls = {r[1] for r in chosen_props}
    for rec in q_benches[:4]:
        if rec[1] not in seen_prop_urls:
            chosen_props.append(rec)
            seen_prop_urls.add(rec[1])

    manifest = {"source": "Mint public CC0 catalog", "license": "Check each model page/license before redistribution",
                "people": [], "vehicles": [], "trees": [], "buildings": [], "props": []}
    jobs = []
    chosen_buildings = []  # Buildings are generated in Kotlin (WorldGeometryBuilder.kt)
    for group, records in (("people", chosen_people), ("vehicles", chosen_vehicles), ("trees", chosen_trees), ("props", chosen_props)):
        for i, (name, url, raw) in enumerate(records, 1):
            filename = f"{group[:-1] if group != 'people' else 'person'}_{i:03d}.glb"
            jobs.append((group, i, name, url, raw, filename))

    def _fetch_one(job):
        group, i, name, url, raw, filename = job
        try:
            data = get(url, timeout=90, attempts=4)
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
            "triangles": raw.get("triangles") or raw.get("triangleCount")
        }
        if group == "vehicles":
            rec_out["class"] = vehicle_classes.get(url, "sedan")
        elif group == "trees":
            rec_out["class"] = "palm" if "palm" in tokens(name) else "tree"
        elif group == "buildings":
            rec_out["class"] = building_class(name)
        elif group == "props":
            rec_out["class"] = prop_class(name)
        manifest[group].append(rec_out)
        print(f"Downloaded {group}: {name} -> {filename} ({size_b:,} bytes)")
    (OUT / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    for group in ("people", "vehicles"):
        if not manifest[group]:
            raise SystemExit(f"ERROR: no {group} GLB models downloaded")
    if not manifest["trees"]:
        print("WARNING: no tree GLBs found in the catalog; the game keeps its built-in trees", file=sys.stderr)
    for group in ("people", "vehicles", "trees", "buildings", "props"):
        for item in manifest[group]:
            local = ROOT / "app/src/main/assets" / item["file"]
            if not local.is_file() or local.stat().st_size != item["bytes"]:
                raise SystemExit(f"ERROR: downloaded asset missing or size mismatch: {local}")
    classes = sorted({v.get("class", "?") for v in manifest["vehicles"]})
    print(f"SUCCESS: {len(manifest['people'])} people GLBs + {len(manifest['vehicles'])} vehicle GLBs "
          f"(classes: {', '.join(classes)}) + {len(manifest['trees'])} tree GLBs + {len(manifest['buildings'])} building GLBs")

if __name__ == "__main__":
    main()
