#!/usr/bin/env bash
# Package only project source; exclude credentials and generated artifacts.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEST="${1:-$ROOT/download}"
mkdir -p "$DEST"
python3 - "$ROOT" "$DEST/librefiles-source.zip" <<'PY'
from pathlib import Path
import sys
import zipfile

root = Path(sys.argv[1])
output = Path(sys.argv[2])
top = ("AGENTS.md", "AUTHORS", "CHANGELOG.md", "LICENSE", "README.md",
       "THIRD_PARTY_NOTICES.md", "TESTING.md", ".gitignore")
sources = [root / name for name in top]
for folder in ("engine", "app-project", "scripts"):
    sources.extend((root / folder).rglob("*"))
allowed = {".rs", ".toml", ".lock", ".java", ".xml", ".gradle", ".sh", ".py",
           ".png", ".webp", ".jpg", ".md"}
blocked = {".git", ".gradle", "target", "build", "jniLibs", "__pycache__", "toolchain"}
with zipfile.ZipFile(output, "w", zipfile.ZIP_DEFLATED) as archive:
    for file in sorted(sources):
        relative = file.relative_to(root)
        if not file.is_file() or file.is_symlink() or blocked.intersection(relative.parts):
            continue
        if relative.as_posix() not in (*top, "app-project/gradle.properties") and file.suffix not in allowed:
            continue
        if file.name in ("dev-env.sh", "local.properties", "gradle-release.properties"):
            continue
        archive.write(file, "librefiles/" + relative.as_posix())
print(output)
PY
