#!/usr/bin/env python3
"""Prepare Godot assets for Phnom Penh Drive.

- Copies the real OpenStreetMap Phnom Penh map (map.ppmap from the Android app)
- Decodes facade_atlas.pptex -> PNG (2048x768 RGBA)
- Copies PBR textures, CC0 .glb vehicles / buildings / trees / props
- Extracts landmark coordinates from LandmarkLibrary.kt -> landmarks.json
"""
import json
import re
import shutil
import struct
from pathlib import Path

from PIL import Image

GODOT = Path(__file__).resolve().parents[1]
HH = GODOT.parent
APP_ASSETS = HH / "app/src/main/assets"
CC0 = HH.parent / "phnompenh-drive/assets_src/cc0"
TEX_OUT = GODOT / "assets/textures"
MODELS = GODOT / "assets/models"


def copy(src: Path, dst: Path) -> None:
    if not src.exists():
        print(f"[skip missing] {src}")
        return
    dst.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(src, dst)
    print(f"[copy] {src.name} -> {dst.relative_to(GODOT)} ({dst.stat().st_size:,} bytes)")


def decode_pptex(src: Path, dst: Path, max_w: int = 2048) -> None:
    data = src.read_bytes()
    if data[:8] != b"PPTX0001":
        raise RuntimeError(f"bad ptex magic in {src}")
    w, h = struct.unpack_from("<HH", data, 8)
    payload = data[14:14 + w * h * 4]
    if len(payload) != w * h * 4:
        raise RuntimeError(f"bad ptex size in {src}: {len(payload)} != {w*h*4}")
    im = Image.frombuffer("RGBA", (w, h), payload, "raw", "RGBA", 0, 1)
    if max_w and w > max_w:
        im = im.resize((max_w, h * max_w // w), Image.LANCZOS)
    dst.parent.mkdir(parents=True, exist_ok=True)
    im.save(dst, optimize=True)
    print(f"[ptex] {src.name} ({w}x{h}) -> {dst.relative_to(GODOT)} ({im.size[0]}x{im.size[1]}, {dst.stat().st_size:,} bytes)")


def main() -> None:
    # Real OSM map
    copy(APP_ASSETS / "map.ppmap", GODOT / "assets/map.ppmap")

    # Textures
    for name in [
        "asphalt_albedo.png", "asphalt_normal.png", "grass_albedo.png",
        "pbr_building_atlas.png", "landmark_atlas.png", "skybox_panorama.jpg",
        "monument_stone_albedo.png", "cambodian_flag.png",
        "glass_facade_albedo.png", "foliage_albedo.png",
    ]:
        copy(APP_ASSETS / "tex" / name, TEX_OUT / name)
    decode_pptex(APP_ASSETS / "tex/facade_atlas.pptex", TEX_OUT / "facade_atlas.png", 2048)

    # GLB: vehicles (CC0)
    vehicles = [
        "thai-tuk-tuk", "white-city-car", "silver-city-car", "black-electric-suv",
        "1990s-minivan", "electric-motorcycle", "hybrid-hatchback-car", "orange-sports-car",
    ]
    for n in vehicles:
        copy(CC0 / f"{n}.glb", MODELS / "vehicles" / f"{n}.glb")

    # GLB: Khmer / Phnom Penh buildings (CC0)
    buildings = [
        "asian-shophouse-row", "vietnamese-tube-house", "thai-stilt-house",
        "golden-temple", "bayon-temple-face-tower",
    ]
    for n in buildings:
        copy(CC0 / f"{n}.glb", MODELS / "buildings" / f"{n}.glb")

    # GLB: trees & props
    for n in ["coconut-palm-tree", "travelers-palm-tree"]:
        copy(CC0 / f"{n}.glb", MODELS / "trees" / f"{n}.glb")
    for n in ["double-arm-street-lamp"]:
        copy(CC0 / f"{n}.glb", MODELS / "props" / f"{n}.glb")

    # GLB: Hh plants_kit (light 646-face trees) + road_kit props
    for n in ["tree-01-1", "tree-01-2", "tree-02-1", "tree-02-2", "tree-03-1", "tree-03-2",
              "bush-01", "bush-02", "hedge-01", "grass-01"]:
        copy(APP_ASSETS / "models/plants_kit" / f"{n}.glb", MODELS / "trees" / f"{n}.glb")
    for p in sorted((APP_ASSETS / "models/road_kit").glob("*.glb")):
        copy(p, MODELS / "props" / p.name)
    # Character for on-foot mode
    copy(APP_ASSETS / "models/custom/gta_v_claude.glb", MODELS / "characters/gta_v_claude.glb")

    # Landmarks from LandmarkLibrary.kt
    src = (HH / "app/src/main/java/com/phnompenh/drive/engine/LandmarkLibrary.kt").read_text(encoding="utf-8")
    names = [
        "Independence Monument", "Sihanouk Memorial", "Wat Langka", "Wat Botum",
        "Royal Palace", "National Museum", "Chaktomuk Conference Hall", "Wat Phnom",
        "Central Market (Phsar Thmey)", "Olympic Stadium", "Phnom Penh Railway Station",
        "Wat Ounalom", "Riverside Colonial Shophouses", "Orussey Market", "Wat Koh",
        "Kandal Market (Phsar Kandal)", "Tuol Sleng Genocide Museum (S-21)",
        "Russian Market (Toul Tom Poung)", "Phnom Penh Night Market",
        "Forest Hill 1", "Forest Hill 2", "Forest Hill 3", "Forest Hill 4",
        "Flag - Independence 1", "Flag - Independence 2", "Flag - Independence 3",
        "Flag - Independence 4", "Flag - Riverside 1", "Flag - Riverside 2",
        "Flag - Riverside 3", "Flag - Wat Phnom", "Flag - Koh Pich", "Flag - Central Market",
        "Vattanac Capital", "Canadia Tower", "Exchange Square", "Sorya Center Point",
        "Flatiron by Meridian", "NagaWorld", "Aeon Mall 1", "The Peak & Shangri-La",
        "Morgan Tower (Koh Pich)", "Diamond Twin Tower", "Cambodia-Vietnam Friendship Monument",
        "Phnom Penh Post Office", "Sisowath Quay Waterfront Pavilion",
        "Neak Banh Tuek Park Fountain", "Wat Botum Park Plaza", "Samdech Chuon Nath Statue",
        "Samdech Hun Sen Park Promenade", "National Assembly of Cambodia",
        "Wat Phnom Giant Lawn Clock", "Two Deer Park", "Phnom Penh International Airport",
        "Sisowath Quay Boat Pier",
    ]
    pat = re.compile(
        r"LandmarkSpec\(\s*([0-9.]+)\s*,\s*([0-9.]+)\s*,\s*([-0-9.]+)f\s*,\s*::(\w+)"
        r"\s*,\s*([0-9.]+)f\s*,\s*([0-9.]+)f\s*,\s*(\w+)\s*\)"
    )
    specs = []
    type_map = {
        "buildIndependenceMonument": "independence", "buildSihanoukMemorial": "memorial",
        "buildWatTemple": "wat", "buildRoyalPalace": "palace", "buildNationalMuseum": "museum",
        "buildChaktomukHall": "hall", "buildWatPhnom": "wat_phnom", "buildCentralMarket": "market",
        "buildOlympicStadium": "stadium", "buildRailwayStation": "station",
        "buildRiversideColonial": "colonial", "buildTraditionalHouse": "house",
        "buildForestMountain": "mountain", "buildCambodianFlag": "flag",
        "buildVattanacCapital": "tower", "buildCanadiaTower": "tower",
        "buildModernSkyscraper": "tower", "buildFlatironTower": "tower",
        "buildNagaWorld": "hotel", "buildAeonMall": "mall", "buildThePeakTower": "tower",
        "buildMorganTower": "tower", "buildKohPichTower": "tower",
        "buildFriendshipMonument": "monument", "buildPostOfficeHeritage": "colonial",
        "buildRiverfrontPavilion": "pavilion", "buildNeakBanhTuekFountain": "fountain",
        "buildBotumParkPlaza": "plaza", "buildChuonNathStatue": "monument",
        "buildHunSenParkPromenade": "plaza", "buildNationalAssembly": "gov",
        "buildWatPhnomClock": "plaza", "buildTwoDeerPark": "plaza",
        "buildPhnomPenhAirport": "airport", "buildRiversidePier": "pier",
    }
    heights = {
        "Vattanac Capital": 187.0, "Canadia Tower": 118.0, "Exchange Square": 88.0,
        "Sorya Center Point": 75.0, "Flatiron by Meridian": 158.0,
        "The Peak & Shangri-La": 220.0, "Morgan Tower (Koh Pich)": 210.0,
        "Diamond Twin Tower": 126.0, "NagaWorld": 60.0, "Aeon Mall 1": 30.0,
    }
    for i, m in enumerate(pat.finditer(src)):
        lat, lon, yaw, builder, hx, hz, circular = m.groups()
        name = names[i] if i < len(names) else f"Landmark {i}"
        typ = type_map.get(builder, "monument")
        specs.append({
            "name": name, "type": typ, "lat": float(lat), "lon": float(lon),
            "yaw": float(yaw), "clear_x": float(hx), "clear_z": float(hz),
            "circular": circular == "true", "height": heights.get(name, 0.0),
            "dest": typ not in ("flag", "mountain"),
        })
    out = GODOT / "assets/landmarks.json"
    out.write_text(json.dumps(specs, ensure_ascii=False, indent=1), encoding="utf-8")
    print(f"[landmarks] {len(specs)} landmarks -> {out.relative_to(GODOT)}")


if __name__ == "__main__":
    main()
