#!/usr/bin/env python3
"""Fail the build if the APK does not contain the checked-in PNG texture assets."""
import sys
import zipfile
from pathlib import Path

apk = Path(sys.argv[1])
if not apk.is_file() or apk.stat().st_size == 0:
    raise SystemExit(f"APK missing or empty: {apk}")

with zipfile.ZipFile(apk) as z:
    names = set(z.namelist())
    pngs = sorted(n for n in names if n.startswith("assets/") and n.lower().endswith(".png"))
    if not pngs:
        raise SystemExit("APK contains no PNG files under assets/. Check Android sourceSets and asset paths.")
    bad = []
    for name in pngs:
        data = z.read(name)
        if len(data) < 33 or data[:8] != b"\x89PNG\r\n\x1a\n" or data[-8:-4] != b"IEND":
            bad.append(name)
    if bad:
        raise SystemExit("Invalid/truncated PNG(s) packaged in APK: " + ", ".join(bad))
    print(f"APK PNG verification passed: {len(pngs)} PNG asset(s) packaged.")
    for name in pngs:
        print(" - " + name)
