#!/usr/bin/env python3
"""Mobile optimisation of Godot texture import settings (run after first --import).

- 3D textures: VRAM compressed (ETC2/ASTC on Android) + mipmaps to avoid shimmer & save RAM
- GLB scenes: auto LOD generation stays enabled (meshes/generate_lods=true)
"""
import re
from pathlib import Path

GODOT = Path(__file__).resolve().parents[1]
TEX = GODOT / "assets/textures"


def patch(path: Path) -> bool:
    txt = path.read_text(encoding="utf-8")
    new = re.sub(r"^compress/mode=\d+", "compress/mode=2", txt, flags=re.M)
    new = re.sub(r"^mipmaps/generate=\w+", "mipmaps/generate=true", new, flags=re.M)
    if new != txt:
        path.write_text(new, encoding="utf-8")
        return True
    return False


def main() -> None:
    count = 0
    for p in sorted(TEX.glob("*.import")):
        if patch(p):
            count += 1
            print(f"[opt] {p.name}: VRAM compressed + mipmaps")
    glb = 0
    for p in sorted((GODOT / "assets/models").rglob("*.import")):
        txt = p.read_text(encoding="utf-8")
        new = re.sub(r"^meshes/generate_lods=\w+", "meshes/generate_lods=true", txt, flags=re.M)
        if new != txt:
            p.write_text(new, encoding="utf-8")
            glb += 1
    print(f"[opt] updated {count} textures, {glb} model import files")


if __name__ == "__main__":
    main()
