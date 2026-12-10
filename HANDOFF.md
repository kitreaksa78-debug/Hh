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
