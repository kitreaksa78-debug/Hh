# Phnom Penh City — GitHub build package

## Build in your own GitHub repository
1. Extract this ZIP.
2. Upload the extracted project files to the `main` branch of your GitHub repository.
3. Open **Actions** and run **Phnom Penh City Android APK** (or push a commit).
4. The workflow runs unit tests, then builds `assembleRelease` only if tests pass.
5. On success, download `PhnomPenhCity-Android-APK` from the workflow's **Artifacts** section.

## Clear Gradle / unit-test errors
The workflow captures the full test log with `--stacktrace --info`. If tests fail:
- Open the run's **Summary** for the first failing test name and its assertion/error text.
- Download `PhnomPenhCity-Gradle-Test-Diagnostics` from **Artifacts**.
- The diagnostics artifact includes the raw Gradle log and JUnit XML/HTML reports when generated.
- APK build is intentionally stopped after a failed test; this avoids presenting an unverified APK as successful.

## Automatic Mint GLB downloads
The downloader is `tools/download_mint_assets.py`. The workflow calls it on every build.

The included manifest is intentionally disabled and empty. To enable it, set `enabled` to `true` and add 100 real character entries and 100 real vehicle entries. Each entry must contain:
- `id`: unique file-safe name
- `kind`: `characters` or `vehicles`
- `url`: direct HTTPS URL to a binary `.glb`
- `license`: exact licence name
- `source_url`: HTTPS page proving the asset and licence
- `sha256`: optional expected SHA-256 digest

The script rejects non-HTTPS links, non-GLB responses, oversized files, invalid GLB lengths, duplicate IDs and checksum mismatches. It stores downloads under `app/src/main/assets/downloaded_models/`, which is packaged into the APK.

Mint free library downloads and Mint's generation API are separate. Generation uses account Credits. Do not place a Mint API key in the APK or commit it to GitHub. The workflow does not spend Credits or invent 200 model URLs.

## Login screen
The game opens with a local player-name/guest profile screen. This is not an online account system; real online authentication requires a backend and secure identity provider.

## Renderer limitation
The project currently uses its existing `.ppmesh` character and procedural vehicle meshes. Downloading GLB files only packages them as assets; a complete glTF 2.0 runtime renderer, material/texture pipeline, skeletal skinning and character animation are still required before downloaded models appear as playable characters/vehicles. Existing assets are retained to avoid breaking the game.

## Build settings
- JDK 21
- Gradle wrapper included
- Android SDK / compile SDK 36
- `MAPS_API_KEY` is optional for compilation; configure it in repository Settings → Secrets and variables → Actions to enable Google Maps services that require it.
- The workflow creates a CI-only debug signing keystore. Configure a protected production signing key before publishing a production release.

## Fix log (2026-12-10)
- DriveScreen.kt: removed duplicated `@Composable` on `DriveScreen` (error "This annotation is not repeatable").
- DriveScreen.kt: added missing `@Composable` on `DriveGameContent` (fixed ~14 "@Composable invocations" errors).
- Login screen: gradient background + Khmer labels.

## Dependency security (lockfile)

AppJet's dependency scanner can only audit this project when a resolved Gradle
lockfile exists. Dependency locking is enabled in `app/build.gradle.kts`
(LENIENT mode, so normal builds never fail without it). Generate the lockfile on
a machine or CI job that has the Android SDK, then commit it:

```bash
./gradlew :app:assembleRelease --write-locks   # creates app/gradle.lockfile
git add app/gradle.lockfile && git commit -m "chore: add Gradle dependency lockfile"
```

After `app/gradle.lockfile` is committed, run the AppJet dependency security
check again to audit the full resolved dependency graph (including transitive
artifacts).
