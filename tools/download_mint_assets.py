#!/usr/bin/env python3
"""Fetch licensed, direct-link GLB assets for the Android APK build."""
import argparse, hashlib, json, os, re, sys, tempfile, time
from pathlib import Path
from urllib.parse import urlparse
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parents[1]
ASSET_ROOT = ROOT / "app/src/main/assets/downloaded_models"
MAX_FILE = 100 * 1024 * 1024

def safe_id(value):
    value = re.sub(r"[^A-Za-z0-9_.-]+", "_", str(value)).strip("._")
    if not value:
        raise ValueError("invalid or empty asset id")
    return value[:80]

def fetch(item):
    aid = safe_id(item["id"])
    kind = str(item["kind"]).lower()
    if kind not in ("characters", "vehicles", "props"):
        raise ValueError(f"{aid}: kind must be characters, vehicles, or props")
    url = str(item["url"]).strip()
    parsed = urlparse(url)
    if parsed.scheme != "https" or not parsed.netloc:
        raise ValueError(f"{aid}: only direct HTTPS URLs are accepted")
    license_name = str(item.get("license", "")).strip()
    source_url = str(item.get("source_url", "")).strip()
    if not license_name or not source_url.startswith("https://"):
        raise ValueError(f"{aid}: license and HTTPS source_url are required")
    target_dir = ASSET_ROOT / kind
    target_dir.mkdir(parents=True, exist_ok=True)
    target = target_dir / f"{aid}.glb"
    if target.exists():
        raw = target.read_bytes()
        if len(raw) >= 12 and raw[:4] == b"glTF" and int.from_bytes(raw[8:12], "little") == len(raw):
            print(f"[skip] {kind}/{aid}.glb already valid")
            return
    req = Request(url, headers={"User-Agent": "PhnomPenhCity-GitHub-AssetBuild/1.0",
                                "Accept": "model/gltf-binary,application/octet-stream,*/*"})
    temp_path = None
    try:
        with urlopen(req, timeout=90) as response:
            length = response.headers.get("Content-Length")
            if length and int(length) > MAX_FILE:
                raise ValueError(f"{aid}: exceeds {MAX_FILE} byte limit")
            fd, temp_name = tempfile.mkstemp(prefix=aid, suffix=".part", dir=target_dir)
            temp_path = Path(temp_name)
            total = 0
            digest = hashlib.sha256()
            with os.fdopen(fd, "wb") as out:
                while True:
                    chunk = response.read(1024 * 1024)
                    if not chunk:
                        break
                    total += len(chunk)
                    if total > MAX_FILE:
                        raise ValueError(f"{aid}: exceeds {MAX_FILE} byte limit")
                    digest.update(chunk)
                    out.write(chunk)
        with temp_path.open("rb") as f:
            header = f.read(12)
        if len(header) != 12 or header[:4] != b"glTF":
            raise ValueError(f"{aid}: not a binary GLB file")
        declared = int.from_bytes(header[8:12], "little")
        if declared != total:
            raise ValueError(f"{aid}: GLB length mismatch")
        expected = str(item.get("sha256", "")).lower().strip()
        if expected and digest.hexdigest().lower() != expected:
            raise ValueError(f"{aid}: SHA-256 mismatch")
        temp_path.replace(target)
        print(f"[ok] {kind}/{aid}.glb ({total:,} bytes, sha256 {digest.hexdigest()[:16]}…)")
    finally:
        if temp_path and temp_path.exists():
            temp_path.unlink()

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--manifest", default="mint_assets/manifest.json")
    args = parser.parse_args()
    path = ROOT / args.manifest
    if not path.is_file():
        sys.exit(f"Asset manifest not found: {path}")
    config = json.loads(path.read_text(encoding="utf-8"))
    if not config.get("enabled", False):
        print("[info] Asset downloads are disabled. Set enabled=true after adding verified direct GLB URLs.")
        return 0
    assets = config.get("assets", [])
    if not isinstance(assets, list):
        sys.exit("manifest assets must be a list")
    counts = {"characters": 0, "vehicles": 0, "props": 0}
    ids = set()
    for item in assets:
        aid = safe_id(item.get("id", ""))
        if aid in ids:
            sys.exit(f"duplicate asset id: {aid}")
        ids.add(aid)
        kind = item.get("kind")
        if kind not in counts:
            sys.exit(f"{aid}: invalid kind")
        counts[kind] += 1
    expected = config.get("expected", {})
    for kind in ("characters", "vehicles"):
        want = int(expected.get(kind, 100))
        if counts[kind] != want:
            sys.exit(f"Expected {want} {kind}, manifest contains {counts[kind]}. Add real licensed GLB URLs.")
    failures = []
    for index, item in enumerate(assets, 1):
        try:
            print(f"[{index}/{len(assets)}] {item.get('id')}")
            fetch(item)
            time.sleep(0.1)
        except Exception as exc:
            failures.append((item.get("id", "?"), str(exc)))
            print(f"[error] {item.get('id', '?')}: {exc}", file=sys.stderr)
    print(f"Downloaded manifest totals: {counts}")
    if failures:
        for aid, err in failures:
            print(f" - {aid}: {err}", file=sys.stderr)
        return 2
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
