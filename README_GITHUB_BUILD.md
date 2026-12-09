# Phnom Penh City — GitHub build package

## Build in your own GitHub repository
1. Extract this ZIP.
2. Create a GitHub repository and upload the extracted project files to its `main` branch.
3. Open **Actions** and run **Phnom Penh City Android APK** (or push a commit).
4. Wait for the workflow to finish.
5. Open the successful workflow run, then download the artifact named `PhnomPenhCity-Android-APK`.

The workflow runs unit tests, downloads any enabled licensed GLB files from `mint_assets/manifest.json`, and builds `assembleRelease`.

## Automatic Mint GLB downloads
The downloader is `tools/download_mint_assets.py`. The workflow calls it on every build.

The included manifest is intentionally disabled and empty. To enable it, set `"enabled": true` and add 100 real character entries and 100 real vehicle entries. Each entry must contain:
- `id`: unique file-safe name
- `kind`: `characters` or `vehicles`
- `url`: direct HTTPS URL to a binary `.glb`
- `license`: exact licence name (for example `CC0 1.0`)
- `source_url`: HTTPS page proving the asset and licence
- `sha256`: optional expected SHA-256 digest

The script rejects non-HTTPS links, non-GLB responses, oversized files, invalid GLB lengths, duplicate IDs and checksum mismatches. It stores downloads under `app/src/main/assets/downloaded_models/`, which is packaged into the APK.

Mint free CC0 library models can be downloaded without a Mint API key where Mint exposes a direct download link. Mint's *generation API* is different: it requires a Mint API key and uses Credits. Do not put a Mint API key in the APK or commit it to GitHub. The workflow deliberately does not generate 200 models automatically or spend Credits without your approval.

Mint references:
- Free CC0 game models: https://mint.gg/free-3d-game-models
- API and Credits: https://mint.gg/3d-model-api
- API playground: https://mint.gg/3d-model-api-playground

## Login screen
The game now opens with a local player-name/guest profile screen. This is not an online account system: no password is collected, no account is created on a server, and no cloud save is configured. Real online authentication requires a backend and secure identity provider.

## Important renderer limitation
This source project currently renders its own `.ppmesh` character and procedural vehicle meshes through the existing OpenGL ES renderer. The GitHub workflow can download and package GLB files, but this change does **not** add a complete glTF 2.0 runtime renderer, skeletal skinning, PBR material pipeline or character animation. Therefore the downloaded GLBs are packaged as assets but are not yet shown as playable characters/vehicles. The old meshes are kept so the existing game does not lose its current player/traffic visuals or fail to start.

Do not delete `human_real.ppmesh`, existing texture atlases or procedural vehicle code until a tested GLB runtime replaces them.

## Build settings
- JDK 21
- Gradle wrapper included
- Android SDK / compile SDK 36
- GitHub Actions secret `MAPS_API_KEY` is optional for compilation; set it in repository Settings → Secrets and variables → Actions to enable Google Maps services that require the key.
- The workflow creates a CI-only debug signing keystore. For a public production release, configure your own protected signing key and do not use the CI debug key.
