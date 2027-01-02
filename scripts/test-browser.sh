#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
JAVA="$ROOT/app-project/app/src/main/java/io/librefiles/app"
TESTS="$ROOT/scripts/tests"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
cd "$OUT"

if command -v javac >/dev/null; then
    compiler=(javac --release 11)
else
    compiler=(java -m jdk.compiler/com.sun.tools.javac.Main -source 11 -target 11 -Xlint:-options)
fi

# Util's size formatter delegates to Android Ops. Date tests do not call it.
cat > Ops.java <<'JAVA'
package io.librefiles.app;

final class Ops {
    static String human(long bytes) {
        throw new AssertionError("Android size formatter is not available in host tests");
    }
}
JAVA

"${compiler[@]}" -d "$OUT" "$JAVA"/engine/*.java "$JAVA"/{AndroidXml,XmlSyntax,EditorHistory,EditorSearch,LineIndex}.java \
    "$JAVA"/{DeletePlan,SourceAction,CssSyntax,EditorScroll,PreviewPage,VideoPlayback}.java \
    "$JAVA"/{FileFormat,FileSafety,SafeWrite,TextDocument,SafeArchive,HexPage,ArchiveFolder}.java \
    "$JAVA"/{SortOrder,PaneTransfer,FolderFilter,FolderPath,FileChecksum,FolderComparison}.java \
    "$JAVA"/{TrashStore,NamePattern,SearchOptions,ListingExport,LineDiff,PreviewText,FileCipher}.java \
    "$JAVA"/{BinaryEdit,CodeFormat,CopyQueue,Lyrics,SqlQuery,ZipEdit,ZipExtract,Util}.java \
    Ops.java "$TESTS"/*.java

python3 "$TESTS/make-fixtures.py"
for suite in FolderFilterTest NavigationTest CompactTest TransferTest FlowTests SafeTests \
        EditorTests PlayTests PhaseTests WorkspaceTests ZipExtractTests DirectExtractTests ViewerTests; do
    java -cp "$OUT" "io.librefiles.app.$suite"
done
