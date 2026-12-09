#!/usr/bin/env python3
"""Download optional PNGs and validate PNG files committed in app/src/main/assets."""
import json
import os
import struct
import sys
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ASSET_ROOT = ROOT / "app" / "src" / "main" / "assets"
PNG_SIGNATURE = b"\x89PNG\r\n\x1a\n"

def validate_png(path: Path) -> None:
    data = path.read_bytes()
    if len(data) < 33 or data[:8] != PNG_SIGNATURE:
        raise RuntimeError(f"{path}: not a valid PNG (bad signature or truncated file)")
    if data[12:16] != b"IHDR":
        raise RuntimeError(f"{path}: missing PNG IHDR header")
    width, height = struct.unpack(">II", data[16:24])
    if width < 1 or height < 1:
        raise RuntimeError(f"{path}: invalid dimensions {width}x{height}")
    if data[-8:-4] != b"IEND":
        raise RuntimeError(f"{path}: missing PNG IEND chunk; download may be incomplete")
    print(f"OK PNG: {path.relative_to(ROOT)} ({width}x{height}, {len(data)} bytes)")

def download_png(relative_path: str, url: str) -> None:
    rel = Path(relative_path)
    if rel.is_absolute() or ".." in rel.parts or rel.suffix.lower() != ".png":
        raise RuntimeError(f"Unsafe or non-PNG asset path: {relative_path!r}")
    dest = ASSET_ROOT / rel
    dest.parent.mkdir(parents=True, exist_ok=True)
    request = urllib.request.Request(url, headers={"User-Agent": "PhnomPenhDrive-GitHubActions/1.0"})
    tmp = dest.with_suffix(dest.suffix + ".download")
    try:
        with urllib.request.urlopen(request, timeout=60) as response, tmp.open("wb") as out:
            if response.status != 200:
                raise RuntimeError(f"HTTP {response.status} downloading {url}")
            while True:
                chunk = response.read(1024 * 1024)
                if not chunk:
                    break
                out.write(chunk)
        validate_png(tmp)
        tmp.replace(dest)
    finally:
        if tmp.exists():
            tmp.unlink()

def main() -> int:
    raw = os.environ.get("PNG_ASSET_URLS", "").strip()
    if raw:
        try:
            mapping = json.loads(raw)
        except json.JSONDecodeError as exc:
            raise RuntimeError(f"PNG_ASSET_URLS must be valid JSON: {exc}")
        if not isinstance(mapping, dict):
            raise RuntimeError("PNG_ASSET_URLS must be a JSON object: relative/path.png -> direct URL")
        for path, url in mapping.items():
            if not isinstance(path, str) or not isinstance(url, str) or not url.startswith("https://"):
                raise RuntimeError(f"Each PNG mapping must have a path and HTTPS direct-download URL: {path!r}")
            download_png(path, url)

    pngs = sorted(ASSET_ROOT.rglob("*.png"))
    if not pngs:
        raise RuntimeError(f"No PNG assets found under {ASSET_ROOT}")
    for path in pngs:
        validate_png(path)
    print(f"Validated {len(pngs)} PNG asset(s).")
    return 0

if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as exc:
        print(f"PNG ASSET ERROR: {exc}", file=sys.stderr)
        raise SystemExit(1)
