# Phnom Penh Drive — Godot 4 version

A 3D open-city driving game built with **Godot 4.8 (GL Compatibility renderer)** from the
same real OpenStreetMap Phnom Penh map as the Android app.

## Open & run

1. Open `Hh/godot/project.godot` in Godot 4.8 (or newer 4.x).
2. Press **F5** (main scene: `main.tscn`).
3. First open imports the `.glb` models and textures automatically.

Headless logic/asset check (no GPU needed):

```bash
godot --headless --path Hh/godot -- --smoke-test
```

Expected last line: `SMOKE_TEST_PASS`.

## Controls

| Action | Keyboard / Mouse | Phone |
| --- | --- | --- |
| Accelerate / reverse | `W` / `S` or arrows | Right **GAS** / **BRAKE** pedals |
| Steer | `A` / `D` or arrows | Left virtual joystick |
| Enter / exit car | `E` | **ENTER / EXIT CAR** button |
| Walk (on foot) | `WASD` or arrows | Joystick (up/down = walk, left/right = turn) |
| Look around / zoom | Right-drag / mouse wheel | — |
| Reset car to road | `R` | — |
| Day / night | `N` | **DAY / NIGHT** button |
| Route | Pick a destination + **GO** | Same panel |

## What is in the game

- **Real Phnom Penh map** (`assets/map.ppmap`, 1:1 from OpenStreetMap): 4,977 roads with
  Khmer street names, 11,793 real building footprints with heights, 23 river polygons
  (Mekong / Tonlé Sap / Bassac), and 55 landmarks at their verified coordinates
  (Independence Monument, Wat Phnom, Royal Palace, Central Market, Olympic Stadium,
  Vattanac Capital, NagaWorld, Aeon Mall, Phnom Penh Airport, etc.).
- **3D city**: roads with asphalt/normal textures, lane lines, sidewalks-level marking,
  extruded Khmer buildings with a 24-tile facade atlas (shophouses, villas, shopfronts,
  glass towers, temples), hipped/pyramid roofs, river water shader, sky/cloud/sun shader,
  soft directional shadows and distance fog.
- **Imported `.glb` models** (assets/models): 8 vehicle models (tuk-tuk, sedan, hatchback,
  SUV, minivan, motorcycle, sports car), 5 Khmer/Asian building models (golden temple,
  Bayon tower, shophouse row, tube house, Thai stilt house), tropical palms and 6 light
  trees, street lamps, traffic lights, road signs and a rigged character.
- **PBR textures** (`assets/textures`): asphalt albedo + normal, grass, facade atlas
  (decoded from the Android app), glass facade, foliage, flag, sky panorama, landmark
  atlas. Textures import as VRAM-compressed (ETC2/ASTC) with mipmaps.
- **Gameplay systems**: arcade vehicle physics with building collisions, on-foot walking,
  third-person camera with orbit/zoom, touch joystick + pedals, 18 AI traffic cars
  (right-hand lane, braking near player, respawn near player), A* route finding over the
  real road network with a glowing 3D route line, destination beacon, GTA-style minimap,
  speed / street name (Khmer + English) / GPS HUD, day-night toggle.
- **Performance**: 118 merged city chunks (512 m) with frustum culling, visibility ranges
  for props/trees/cars, light 646-face trees, auto-generated GLB LODs, and an automatic
  low-FPS mode that disables shadows and shortens the view distance.

## Rebuilding assets

```bash
python3 godot/tools/prepare_assets.py   # map, textures, GLB models, landmarks.json
godot --headless --path godot --import
python3 godot/tools/optimize_imports.py # VRAM compress textures + mipmaps
godot --headless --path godot --import
```

## Android export

The project uses the GL Compatibility renderer and landscape orientation, so it can be
exported to Android from Godot's **Project → Export** after installing the Android SDK and
the Godot export templates. Save the debug keystore in the export preset.

## Credits

- Map data © OpenStreetMap contributors (ODbL 1.0).
- Facade / landmark / sky / grass / asphalt textures: see `app/src/main/assets/CREDITS.txt`.
- `.glb` vehicles, Khmer buildings, palms and props: CC0 assets already used by the project.
- Fonts: Noto Sans / Noto Sans Khmer (SIL Open Font License 1.1).
