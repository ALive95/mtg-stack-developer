#!/usr/bin/env bash
# Builds and tests the JVM modules with plain javac, without Gradle or network access.
# Needs the library jars in ./libs-offline (see libs-offline.txt) and JDK 17+.
#
#   scripts/offline-build.sh            compile everything and run the TestNG tests
#   scripts/offline-build.sh compile    compile only
set -euo pipefail
cd "$(dirname "$0")/.."

OUT=build/offline
LIBS=$(ls libs-offline/*.jar | tr '\n' ':')
FORGE_RES="$PWD/forge/forge-gui/res"
mkdir -p "$OUT"

# 1. Forge engine (only when the submodule commit or our overlay changed, or nothing is built yet).
#    Files in forge-engine/overlay/java replace Forge's file with the same path (see forge-engine/OVERLAY.md).
OVERLAY=forge-engine/overlay/java
while read -r sha path; do
  # line endings are ignored: Git on Windows checks files out with CRLF
  [ "$(tr -d '\r' < "forge/$path" | sha256sum | cut -d' ' -f1)" = "$sha" ] \
    || { echo "Forge's $path changed since the overlay was made: re-apply the patch (forge-engine/OVERLAY.md)"; exit 1; }
done < forge-engine/overlay/upstream.sha256
FORGE_REV="$(git -C forge rev-parse HEAD)-$(find "$OVERLAY" -name '*.java' -exec sha256sum {} + | sha256sum | cut -c1-12)"
if [ ! -f "$OUT/forge-engine.rev" ] || [ "$(cat "$OUT/forge-engine.rev")" != "$FORGE_REV" ]; then
  echo "== compiling Forge engine @ ${FORGE_REV:0:8} (+ overlay)"
  rm -rf "$OUT/forge-engine"; mkdir -p "$OUT/forge-engine"
  OVERLAID=$(cd "$OVERLAY" && find . -name '*.java' | sed 's|^\./||')
  { find forge/forge-core/src/main/java forge/forge-game/src/main/java forge/forge-ai/src/main/java -name '*.java' \
      | grep -v -F -f <(echo "$OVERLAID" | sed 's|^|/src/main/java/|'); find "$OVERLAY" -name '*.java'; } \
    > "$OUT/forge-sources.txt"
  javac --release 17 -encoding UTF-8 -nowarn -Xlint:none -XDsuppressNotes -J-Xmx3g \
        -proc:none -cp "$LIBS" -d "$OUT/forge-engine" @"$OUT/forge-sources.txt" 2>&1 | grep -v '^Note:' || true
  test -f "$OUT/forge-engine/forge/game/Game.class"
  echo "$FORGE_REV" > "$OUT/forge-engine.rev"
fi

CP="$OUT/forge-engine:$LIBS"

echo "== compiling resolver-core"
rm -rf "$OUT/resolver-core" "$OUT/resolver-core-test"
find resolver-core/src/main/java -name '*.java' > "$OUT/core-sources.txt"
javac --release 17 -encoding UTF-8 -proc:none -cp "$CP" -d "$OUT/resolver-core" @"$OUT/core-sources.txt"
find resolver-core/src/test/java -name '*.java' > "$OUT/core-test-sources.txt"
javac --release 17 -encoding UTF-8 -proc:none -cp "$CP:$OUT/resolver-core" -d "$OUT/resolver-core-test" @"$OUT/core-test-sources.txt"

echo "== compiling resolver-cli"
rm -rf "$OUT/resolver-cli"
find resolver-cli/src/main/java -name '*.java' > "$OUT/cli-sources.txt"
javac --release 17 -encoding UTF-8 -proc:none -cp "$CP:$OUT/resolver-core" -d "$OUT/resolver-cli" @"$OUT/cli-sources.txt"

if [ "${1:-}" = "compile" ]; then exit 0; fi

echo "== running tests"
TEST_CLASSES=$(cd "$OUT/resolver-core-test" && find . -name '*Test.class' | sed 's|^\./||; s|\.class$||; s|/|.|g' | paste -sd, -)
java -Xmx3g -Dforge.res="$FORGE_RES" -cp "$CP:$OUT/resolver-core:$OUT/resolver-core-test" \
     org.testng.TestNG -usedefaultlisteners false -verbose 1 -d "$OUT/test-output" -testclass "$TEST_CLASSES"
