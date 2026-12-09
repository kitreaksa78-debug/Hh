# High-poly vehicle asset pipeline

The renderer already reads `vehicle_pack.pppack` using its `PPPK0001` format.
This change adds a build-time GLB-to-PPPK converter and a GitHub Actions download step.

## Required GitHub configuration

Add a repository **Actions variable** named `VEHICLE_GLB_URL` containing a direct HTTPS download URL to a GLB vehicle model that you have permission to use in this game. The workflow intentionally fails if the variable is missing; it will not silently build an APK without the new asset.

The model should be a single vehicle, triangulated, with fewer than 65,535 vertices after conversion. The converter generates three mesh LODs. The runtime recolors the vehicle through the existing paint shader. The current pipeline imports geometry, normals and UV coordinates; it does not yet import all glTF PBR textures/materials or separate animated wheel nodes.

Use only assets whose license permits redistribution inside an APK. Record the model source and license in `app/src/main/assets/CREDITS.txt`.
