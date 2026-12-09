# Mint GLB auto-download status (Hh)

Workflow behavior:
- On every push to `main`/`master` and on manual dispatch, GitHub Actions runs `tools/fetch_mint_glb.py` before Gradle.
- It reads Mint's public CC0 catalog, selects up to 8 people and 8 vehicle models, downloads GLB binaries, checks the `glTF` file signature, and stores them under `app/src/main/assets/models/mint/`.
- Android's normal assets packaging includes those files in the APK. The workflow verifies the APK archive contains the manifest and at least one person and one vehicle GLB.

Important limitation:
- This ZIP does NOT yet replace the live procedural character/vehicle meshes. The Hh renderer currently reads its own binary `PPPK0001` / `PPMESH01` formats (`human_pack.pppack`, `vehicle_pack.pppack`) and does not load `.glb` directly.
- Therefore the downloaded GLBs are bundled in the APK, but will not appear in the 3D scene until a tested GLB-to-PPPK converter or runtime GLB loader is implemented and connected to `CharacterRig` / `VehicleMeshLibrary`.
- Existing procedural meshes are intentionally retained as fallback so the game does not lose its current working actors/vehicles.
- The downloaded models are static unless the source GLB includes animation and the game implements its animation tracks. No animation is claimed here.
- Mint's catalog advertises CC0 1.0 models; the script records each source URL and source name in the manifest for traceability.

Build checks:
- The GitHub Actions job fails if catalog fetch, GLB download, GLB validation, Gradle build, or APK asset verification fails.
