# HANDOFF — GLB models in the game

## State
GLB models (people, vehicles, trees) are now parsed at startup and drawn by the renderer. The built-in procedural
people/cars are only a fallback that shows if GLB loading fails (so a broken load is visible, not an empty city).

## Files written / changed
- NEW `engine/GlbModel.kt` — GLB parser (JSON+BIN, accessors, node transforms, materials, embedded textures). No skinning/animation, no Draco/meshopt.
- NEW `engine/GlbAssets.kt` — manifest reader, vehicle classification, scale/orient/ground normalisation, `GlbConfig` (all tunable numbers).
- CHANGED `gl/PhnomPenhRenderer.kt` — load + upload GLBs, draw vehicles/people/trees (+ shadow pass), water sun uniform.
- CHANGED `gl/Shaders.kt` — albedo modes 4/5 (sRGB texture / alpha cutout), no asphalt detail-normal on GLB, water uses real sun + turbidity.
- CHANGED `gl/TextureLoader.kt` — optional `maxDim` subsampling.
- CHANGED `tools/fetch_mint_glb.py` — up to 2 models per vehicle class (sedan, suv, pickup, tuktuk, moto, bus, truck), `class` in manifest, optional `trees`.
- CHANGED `.github/workflows/main.yml` — verifies trees if present; runs `GlbModelTest` (informational, `continue-on-error`).
- NEW `app/src/test/.../GlbModelTest.kt`.

## Unknowns to check in-game (not verified)
- Vehicle front direction: assumed glTF +Z. If a car drives backwards, add its file name to `GlbConfig.FLIP_FRONT_FILES` (e.g. "vehicle_03.glb").
- Real GLB contents (textures, triangle counts, rigging) are unknown until CI downloads them. See logcat tag `PPDriveRenderer`, lines starting `GLB:` (one line per model with size and triangle count).
- Performance with GLB trees (draw distance `GLB_TREE_DRAW_DISTANCE` = 260 m in the renderer) and up to 40 pedestrians.
- Water look was tuned blind (shader only).

## Known limits
- People are static meshes with a bob/sway while moving; real walking needs skinning + animation (next step if the GLBs have a skeleton).
- No riders on motorbikes / tuk-tuks.
- If the catalog has no model for a vehicle class, the closest class is scaled to the simulated size.
- Build and unit tests were NOT run here (no Kotlin/Android toolchain in the sandbox).

## Sky + props update
- Sky: `tex/skybox_panorama.jpg` is now the equirect texture of "SkyBox Rooftops Futuristic City" (CC BY 4.0, see CREDITS.txt), upright, 4096x1152 (zenith to about -11 deg). `Shaders.SKY_FS` maps u = 0.5 - yaw/2pi (derived from the GLB mesh UVs), samples with `textureGrad` so there is no seam line, fades into the scene fog near the horizon (`uFogColor`) and draws procedural drifting clouds on top. The panorama no longer rotates.
- Fences/barriers and market stalls: no longer downloaded (`tools/fetch_mint_glb.py` section 3a removed), the shipped `construction-fence/barrier` GLBs are deleted, and the renderer ignores any FENCE/STALL GLB. Procedural `PropKind.FENCE/BARRIER/KHMER_STALL` meshes are always drawn.
- Not built, not run in-game. Check in-game: skyline orientation, horizon blend, cloud coverage, fence/stall look.

## Sentinel-2 ground (v159)
- NEW `tools/fetch_sentinel2.py` (CI step, non-blocking): STAC search on Earth Search, cloud-free median of the best scenes (SCL mask), writes `tex/sentinel_landcover.png` (R vegetation, G built-up, B brightness, 1024x1024 over the OSM bounds) + `.json` (bounds in game metres). Uses the same LAT0/LON0/BBOX/m-per-degree as `build_osm_map.py`. `--selftest` checks orientation offline.
- `Shaders.GROUND_FS` uses it for grass/urban masks and a mild brightness variation; `PhnomPenhRenderer.loadSentinelLandCover()` binds it on texture unit 7. No asset = unchanged procedural ground.
- Limits: 10 m pixels give land cover, not building outlines. Buildings/roads/props stay OSM. Thresholds in `compute_indices` (script) and the shader are unverified against real data; check the CI artifact `sentinel2-preview` and the printed percentiles first.
- Not run against the live STAC API, not built, not tested in-game.
