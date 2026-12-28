#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JAVA="$ROOT/app-project/app/src/main/java/io/librefiles/app"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
if command -v javac >/dev/null; then
    compiler=(javac --release 11)
else
    compiler=(java -m jdk.compiler/com.sun.tools.javac.Main -source 11 -target 11 -Xlint:-options)
fi
"${compiler[@]}" -d "$OUT" "$JAVA"/engine/*.java \
    "$JAVA/FolderFilter.java" "$JAVA/FolderPath.java" "$JAVA/SortOrder.java" \
    "$ROOT"/scripts/tests/*.java
java -cp "$OUT" io.librefiles.app.FolderFilterTest
java -cp "$OUT" io.librefiles.app.NavigationTest
