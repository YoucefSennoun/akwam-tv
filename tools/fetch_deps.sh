#!/usr/bin/env bash
# Downloads the exact jars tools/build.sh compiles against.
#
#   tools/fetch_deps.sh [destination]
#
# Default destination: $ROOT/.deps (git-ignored). GitHub Actions uses this too.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DEST="${1:-${AKWAM_LIBS:-$ROOT/.deps}}"
mkdir -p "$DEST"

MAVEN="https://repo1.maven.org/maven2"
declare -A JARS=(
  ["kotlin-compiler-embeddable-2.0.21.jar"]="$MAVEN/org/jetbrains/kotlin/kotlin-compiler-embeddable/2.0.21/kotlin-compiler-embeddable-2.0.21.jar"
  ["kotlin-stdlib-2.0.21.jar"]="$MAVEN/org/jetbrains/kotlin/kotlin-stdlib/2.0.21/kotlin-stdlib-2.0.21.jar"
  ["kotlin-reflect-1.6.10.jar"]="$MAVEN/org/jetbrains/kotlin/kotlin-reflect/1.6.10/kotlin-reflect-1.6.10.jar"
  ["kotlin-script-runtime-2.0.21.jar"]="$MAVEN/org/jetbrains/kotlin/kotlin-script-runtime/2.0.21/kotlin-script-runtime-2.0.21.jar"
  ["trove4j-1.0.20200330.jar"]="$MAVEN/org/jetbrains/intellij/deps/trove4j/1.0.20200330/trove4j-1.0.20200330.jar"
  ["annotations-24.1.0.jar"]="$MAVEN/org/jetbrains/annotations/24.1.0/annotations-24.1.0.jar"
  ["kotlinx-coroutines-core-jvm-1.8.1.jar"]="$MAVEN/org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.8.1/kotlinx-coroutines-core-jvm-1.8.1.jar"
  ["kotlinx-coroutines-android-1.8.1.jar"]="$MAVEN/org/jetbrains/kotlinx/kotlinx-coroutines-android/1.8.1/kotlinx-coroutines-android-1.8.1.jar"
  ["jsoup-1.17.2.jar"]="$MAVEN/org/jsoup/jsoup/1.17.2/jsoup-1.17.2.jar"
)

for file in "${!JARS[@]}"; do
  if [ -s "$DEST/$file" ]; then
    echo "ok      $file"
  else
    echo "fetch   $file"
    curl -fsSL --retry 4 --retry-delay 2 -o "$DEST/$file.part" "${JARS[$file]}"
    mv "$DEST/$file.part" "$DEST/$file"
  fi
done

echo
echo "dependencies ready in $DEST"
