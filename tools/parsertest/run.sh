#!/usr/bin/env bash
# Runs the JVM parser harness against a folder of saved akwam.ss pages.
#
#   FIXTURES=/path/to/html tools/parsertest/run.sh
#
# Expected files: home_one, movies, series, shows, recent, search, movie,
# series_detail, show_detail, episode, watch_movie (all .html).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
FIX="${1:-${FIXTURES:-}}"
if [ -z "$FIX" ] || [ ! -d "$FIX" ]; then
  echo "usage: FIXTURES=/path/to/html $0" >&2
  echo "the folder must contain the saved pages listed in tools/parsertest/ParserTest.kt" >&2
  exit 2
fi

DEPS="${AKWAM_LIBS:-$ROOT/.deps}"
if [ ! -f "$DEPS/jsoup-1.17.2.jar" ]; then
  echo "run tools/fetch_deps.sh first" >&2
  exit 1
fi

OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT

KCP="$DEPS/kotlin-compiler-embeddable-2.0.21.jar:$DEPS/kotlin-stdlib-2.0.21.jar:$DEPS/kotlinx-coroutines-core-jvm-1.8.1.jar:$DEPS/trove4j-1.0.20200330.jar:$DEPS/kotlin-script-runtime-2.0.21.jar:$DEPS/kotlin-reflect-1.6.10.jar:$DEPS/annotations-24.1.0.jar"
DCP="$DEPS/kotlin-stdlib-2.0.21.jar:$DEPS/jsoup-1.17.2.jar"

java -Xmx384m -cp "$KCP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 11 -classpath "$DCP" \
  -d "$OUT/classes.jar" \
  "$ROOT/app/src/main/java/tv/akwam/client/data/Parsers.kt" \
  "$ROOT/app/src/main/java/tv/akwam/client/data/Models.kt" \
  "$ROOT/app/src/main/java/tv/akwam/client/util/Arabic.kt" \
  "$ROOT/tools/parsertest/ParserTest.kt"

FIXTURES="$FIX" java -Dfile.encoding=UTF-8 \
  -cp "$OUT/classes.jar:$DCP" tv.akwam.client.data.ParserTest
