# Phnom Penh Drive

An open-world driving and exploration Android app set across a real **OpenStreetMap** map of central Phnom Penh, rewritten in **Kotlin** and **Jetpack Compose** with an **OpenGL ES 3.0** 3D renderer.

## Features

- **Phnom Penh City Map (`map.ppmap`)**: Real roads (Khmer name + English name in parentheses), building footprints and heights, Mekong/Tonlé Sap/Bassac river polygons, elevated bridges, and 50+ landmarks placed on their OpenStreetMap-verified coordinates (Independence Monument, Royal Palace, Wat Phnom, Wat Botum, Wat Ounalom, Wat Langka, Wat Koh, Central Market, Kandal Market, Orussey Market, Russian Market, Night Market, Sorya Center Point, Olympic Stadium, Vattanac Capital, National Museum, NagaWorld, Aeon Mall 1, Koh Pich, Railway Station, Post Office, National Assembly, Hun Sen Park, and the airport). The in-game map pins and khan labels (Daun Penh, Prampir Makara, Boeng Keng Kang, Chamkar Mon, Toul Kork, Tuol Svay Prey, BKK 1, Tonle Bassac, Tuol Tom Poung, etc.) use real coordinates; rivers are labelled on the water.
- **Driving, Traffic & Pedestrians**: Steer, accelerate, brake/reverse, enter/exit vehicles (tuk-tuks, sedans, hatchbacks, SUVs, pickups, buses, trucks, and motorcycles), and explore on foot or swim in the rivers, surrounded by ambient traffic, rigged pedestrians, and orbiting airplanes. The traffic mix follows Phnom Penh streets: mostly motorbikes (Honda Dream/Wave), white/silver/black cars, tuk-tuks, with a few buses and trucks; Khmer cyclos (pedicabs) are parked around the Riverside, old-town markets, Royal Palace, Wat Phnom and Central Market.
- **OpenGL ES 3.0 Rendering**: Procedural and textured PBR materials, dynamic day/night sky cycle with lit night windows, 2048×2048 directional shadow map, chunked building geometry, custom HUD, circular minimap radar, and interactive pan/zoom full-screen city map.
- **Khmer Car Radio**: Plays and loops `assets/khmer_radio.m4a` automatically while driving.

## Controls

- **Driving**: Touch/drag the left pad to steer; hold the lower-right gas pedal to accelerate or upper-right brake pedal to brake/reverse; tap the enter/exit button to step out.
- **On Foot**: Drag the left thumbstick to walk/run; tap jump on the right; tap enter/exit near any vehicle to drive.
- **Map**: Tap the circular minimap in the top-left to open the full interactive city map; drag to pan, tap `+` / `-` to zoom, or tap `CLOSE` (or system Back).

## Project Structure

- `app/src/main/java/com/phnompenh/drive/MainActivity.kt` — Edge-to-edge activity lifecycle and car radio audio playback (`khmer_radio.m4a`).
- `app/src/main/java/com/phnompenh/drive/ui/` — Jetpack Compose host (`DriveScreen.kt`) with `GLSurfaceView`, loading/error overlays, Back handling, and Material 3 theme.
- `app/src/main/java/com/phnompenh/drive/engine/` — Kotlin port of math, `.ppmap` parser & spatial grids (`MapData.kt`), physics/traffic/pedestrian simulation (`GameSimulation.kt`), `.ppmesh` skeletal character rig (`CharacterRig.kt`), procedural vehicles (`VehicleMeshLibrary.kt`), landmarks (`LandmarkLibrary.kt`), and street props/bridges (`EnvironmentMeshLibrary.kt`).
- `app/src/main/java/com/phnompenh/drive/gl/` — OpenGL ES 3.0 GLSL shaders (`Shaders.kt`), texture/atlas decoding (`TextureLoader.kt`), chunked world geometry (`WorldGeometryBuilder.kt`), HUD & interactive map (`HudAndMapBuilder.kt`), and frame renderer/touch controller (`PhnomPenhRenderer.kt`).
- `app/src/main/assets/` — Bundled map (`map.ppmap`), human mesh (`human_real.ppmesh`), audio (`khmer_radio.m4a`), textures (`tex/`), and attribution (`CREDITS.txt`).
- **Landmark photo textures** — `app/src/main/assets/tex/landmark_atlas.png` (4×4 tile atlas built by `tools/build_landmark_atlas.py` from Wikimedia Commons photos of the Royal Palace, National Museum and Central Market plus CC0 PBR tiles). It textures landmark meshes: golden palace roof tiles, carved gold gables, carved sandstone, red terracotta roof tiles, Central Market art-deco facade, glass curtain walls and ashlar stone, with UVs tiled every 2.4 m by `MeshBuilder` and sampled in PBR albedo mode 4.
- **Location-aware trees** — `EnvironmentMeshLibrary.populateKhmerVegetation()` places five extra species (props 15–19) by real Phnom Penh context: Borassus sugar palms (ត្នោត) pair up along named avenues (Norodom, Sihanouk, Monivong, Russian Blvd, …) and the rural fringe, flame trees (Delonix regia) and frangipani (ចំប៉ី) fill pagoda grounds, parks, the Royal Palace and Independence Monument, banana clumps (ចេក) and coconut palms line residential yards, and bamboo groves (ឫស្សី) grow on the outskirts. All placements avoid roads, bridges, water and building footprints. A final spatial-hash pass keeps trees at least 2 m apart (no stacked trunks) and snaps every tree to the terrain height so none float above slopes or the beach.
- **Live view API** — `gl/LiveViewServer.kt` starts a small HTTP server on port 8099 inside the app (the address is shown in a toast when the game finishes loading): `GET /` is a live viewer page (MJPEG stream + telemetry), `GET /stream.mjpg` is the MJPEG stream, `GET /frame.jpg` a JPEG snapshot and `GET /api/status` returns JSON (`x`, `z`, `heading`, `speed`, `onFoot`, `timeOfDay`, `fps`, `frame`, `props`). Frames are only read back from the GPU while a viewer is connected.

- **Building facades** — `app/src/main/assets/tex/facade_atlas.pptex` is a 4096×1536 atlas built by `tools/build_facade_atlas.py` (numpy + Pillow, CC0): the top row holds the material tiles (concrete, trim, gold, stone, glass, metal, clay roof tile, corrugated zinc) and the two lower rows hold sixteen 512 px facade bays (Khmer shophouse, open shopfront, blue glass curtain wall, colonial heritage bay, modern townhouse, red brick, teal glass curtain wall, closed roller shutter, Khmer wooden stilt house, Khmer villa with blue shutters, modern tube house, terracotta villa, ochre heritage shophouse, green wooden house, grey concrete townhouse, blue shophouse). `WorldGeometryBuilder` gives every building a full-storey bay face per bay, picks a ground-floor shopfront (open or shuttered) for shop/commercial fronts, a villa, wooden, heritage or modern bay for houses, and a glass curtain wall for towers; the paint colour only adds a light cast so the facade art keeps its own colours. The real OpenStreetMap map bundles 11,793 Phnom Penh building footprints, and all 11,701 off-road buildings are built into the 3D world (checked by a temporary JVM chunk-build test). The alpha channel marks glazing, which the textured shader uses for sky reflection and night window glow. `HouseModelCatalog` defines **5,200 distinct 3D house models** whose shapes differ, not only their paint or facade tile: each model combines a roof form (hip, pyramid, gable, flat parapet, two-tier mansard, cross-gable, stepped Khmer tier, mono-pitch shed, dome), a wall form (plain, plinth + cornice, corner tower, bay windows, floor belt courses), a balcony style (none, concrete parapet, iron rail, parapet + planter), an entrance canopy style (none, flat canopy, gable porch, Khmer portico) and an ornament mask (corner quoins, Khmer roof finials, gold eave trim). That gives 9 × 5 × 4 × 4 × 8 = 5,760 unique 3D shapes, so all 5,200 model ids have a different geometry; facade bay, 16 wall paints, 10 roof colours/materials, 5 trim finishes and 8 awning colours add further variety. Building chunks are cut on a 32 m grid and each building has a bay budget, so giant footprints and dense cells stay inside the per-chunk geometry cap.
- **Roads, sky & bridges** — Roads are the real OpenStreetMap Phnom Penh street network (about 4,977 streets with Khmer names), with sidewalks, lane markings and zebra crossings. Elevated bridges (19 long bridge roads, e.g. Koh Norea Bridge) ramp up to a raised deck; `EnvironmentMeshLibrary` adds a dark asphalt deck, white edge lines, dashed lane lines, double yellow centre lines and concrete parapets under the steel rails. The sky shader draws the 360° panorama plus a drifting procedural cloud layer (fbm) that lights from the sun and wraps around the horizon.
- **Smooth graphics** — Shadow PCF uses two diagonal bilinear taps (8 depth reads) instead of a 3×3 grid (36 reads), default shadow map is 1024 px, GLB trees fall back to cheaper procedural LOD beyond 150 m instead of vanishing, props and GLB buildings outside the camera side frustum are culled, chunk builds are limited per frame, and an auto-smooth controller trims prop/grass draw distance by 35% when the frame rate drops below 27 fps (restores it above 46 fps).

## Godot 4 version (3D city game)

`godot/` contains a **Godot 4.8** project (GL Compatibility renderer) built from the same real OpenStreetMap Phnom Penh map (`godot/assets/map.ppmap`) with a 3D city, imported `.glb` models and PBR textures, touch controls, traffic AI and road navigation. See `godot/README.md` for details.

```bash
# Open the project in Godot 4.8: godot/godot/project.godot
# Headless logic/asset check (no GPU needed):
godot --headless --path godot -- --smoke-test   # -> SMOKE_TEST_PASS
```

Included: 4,977 real roads with lane markings, 11,793 OSM building footprints extruded with a 24-tile Khmer facade atlas and roof shapes, 23 river polygons with a water shader, 55 landmarks at verified coordinates, 8 `.glb` vehicle models, 5 `.glb` Khmer buildings, palms/trees/street props, sky-cloud-sun shader, day/night toggle, arcade car physics + building collisions, on-foot walking, touch joystick/pedals, 18 AI traffic cars, A* route planning to 41 destinations, 3D route line, beacon and minimap. Mobile optimisation: 118 merged city chunks, visibility ranges, GLB LODs, VRAM-compressed textures and an automatic low-FPS mode.

Note: this Godot project was built and checked headless (`SMOKE_TEST_PASS`); it has not been rendered on a phone in this environment. Export an Android APK from Godot's Project → Export after installing the Android SDK and export templates.

## Building & Testing

Build the debug APK with Gradle (JDK 21, Android SDK 36):

```bash
./gradlew assembleDebug
```

Run JVM simulation and asset-loading unit tests:

```bash
./gradlew :app:testDebugUnitTest
```

## Data & Credits

Map data © OpenStreetMap contributors (ODbL 1.0). Asset attributions and licenses are documented in `app/src/main/assets/CREDITS.txt`.
