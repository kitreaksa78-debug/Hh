# Mint asset manifest

The workflow automatically reads `manifest.json` during each GitHub build. Start with `enabled: false`. Add exactly 100 real, licensed character GLBs and 100 real, licensed vehicle GLBs, then set `enabled: true`. Mint's free CC0 library is suitable for free downloads where the model page exposes a direct GLB URL. Do not use generated-model API calls here: those use account Credits and require a protected server-side key.

Each item requires `id`, `kind`, `url`, `license`, and `source_url`. Optional `sha256` pins the downloaded bytes.
