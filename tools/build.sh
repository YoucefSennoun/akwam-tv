#!/usr/bin/env bash
# Local / CI APK build without Gradle.
#
#   Kotlin -> D8 -> aapt (manifest + resources) -> zipalign -> apksigner
#
# The GitHub Actions workflow calls this same script. Keeping one build path
# means a green local build is a green release build, and the script also
# works on the aarch64 Termux host where the x86_64 Android SDK binaries
# cannot run.
#
# Usage: tools/build.sh [--debug] [--unsigned]
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
BUILD="$ROOT/build"
APK_NAME="akwam-tv.apk"

# ---------------------------------------------------------------- toolchain
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/tmp/opencode/sdk}}"
ANDROID_JAR=""
for candidate in \
  "$SDK/platforms/android-34/android.jar" \
  "$SDK/android-34/android.jar" \
  "$SDK/p29/android-10/android.jar"
do
  [ -f "$candidate" ] && ANDROID_JAR="$candidate" && break
done
[ -n "$ANDROID_JAR" ] || { echo "android.jar not found under $SDK" >&2; exit 1; }

LIBS="${AKWAM_LIBS:-$SDK/libs}"
if [ ! -f "$LIBS/kotlin-compiler-embeddable-2.0.21.jar" ] && [ -f "$ROOT/.deps/kotlin-compiler-embeddable-2.0.21.jar" ]; then
  LIBS="$ROOT/.deps"
fi
[ -f "$LIBS/kotlin-compiler-embeddable-2.0.21.jar" ] || {
  echo "Kotlin/coroutines/jsoup jars not found in $LIBS" >&2
  echo "run tools/fetch_deps.sh first, or set AKWAM_LIBS to the folder that contains them" >&2
  exit 1
}

D8_JAR="${AKWAM_D8:-}"
AAPT="${AAPT:-}"
ZIPALIGN="${ZIPALIGN:-}"
APKSIGNER="${APKSIGNER:-}"

# GitHub's Android SDK image keeps the tools in build-tools/<version>; this
# host has Debian wrappers in PATH plus a Termux bundle under bt/. Prefer a
# working PATH tool, then the newest SDK build-tools directory.
BT="$(ls -d "$SDK"/build-tools/* 2>/dev/null | sort -V | tail -1 || true)"
[ -n "$BT" ] || BT="$(ls -d "$SDK"/bt/* 2>/dev/null | sort -V | tail -1 || true)"

pick_tool() {
  local name="$1" override="$2"
  if [ -n "$override" ]; then echo "$override"; return; fi
  if command -v "$name" >/dev/null 2>&1; then command -v "$name"; return; fi
  [ -n "$BT" ] && [ -x "$BT/$name" ] && echo "$BT/$name"
}

AAPT="$(pick_tool aapt "$AAPT")"
ZIPALIGN="$(pick_tool zipalign "$ZIPALIGN")"
APKSIGNER="$(pick_tool apksigner "$APKSIGNER")"
if [ -z "$D8_JAR" ] && [ -n "$BT" ] && [ -f "$BT/lib/d8.jar" ]; then
  D8_JAR="$BT/lib/d8.jar"
fi

[ -n "$AAPT" ] || { echo "aapt not found" >&2; exit 1; }
[ -n "$ZIPALIGN" ] || { echo "zipalign not found" >&2; exit 1; }
[ -n "$APKSIGNER" ] || { echo "apksigner not found" >&2; exit 1; }
[ -n "$D8_JAR" ] && [ -f "$D8_JAR" ] || { echo "d8.jar not found (set AKWAM_D8)" >&2; exit 1; }

DEBUG=0
SIGN=1
for arg in "$@"; do
  case "$arg" in
    --debug) DEBUG=1 ;;
    --unsigned) SIGN=0 ;;
    *) echo "unknown argument: $arg" >&2; exit 2 ;;
  esac
done

KCP="$LIBS/kotlin-compiler-embeddable-2.0.21.jar:$LIBS/kotlin-stdlib-2.0.21.jar:$LIBS/kotlinx-coroutines-core-jvm-1.8.1.jar:$LIBS/trove4j-1.0.20200330.jar:$LIBS/kotlin-script-runtime-2.0.21.jar:$LIBS/kotlin-reflect-1.6.10.jar:$LIBS/annotations-24.1.0.jar"
DCP="$ANDROID_JAR:$LIBS/kotlin-stdlib-2.0.21.jar:$LIBS/kotlinx-coroutines-core-jvm-1.8.1.jar:$LIBS/kotlinx-coroutines-android-1.8.1.jar:$LIBS/jsoup-1.17.2.jar"
PROGRAM_JARS=(
  "$LIBS/kotlin-stdlib-2.0.21.jar"
  "$LIBS/kotlinx-coroutines-core-jvm-1.8.1.jar"
  "$LIBS/kotlinx-coroutines-android-1.8.1.jar"
  "$LIBS/jsoup-1.17.2.jar"
)

rm -rf "$BUILD"
mkdir -p "$BUILD/dex"

echo "== 1/6 compile Kotlin =="
find "$ROOT/app/src/main/java" -name '*.kt' | sort > "$BUILD/sources.txt"
mapfile -t SOURCES < "$BUILD/sources.txt"
echo "   ${#SOURCES[@]} source files"
java -Xmx640m -Xss2m -XX:+UseSerialGC -XX:MaxMetaspaceSize=160m \
  -XX:ReservedCodeCacheSize=48m -Djava.awt.headless=true \
  -cp "$KCP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 11 \
  -classpath "$DCP" \
  -d "$BUILD/classes.jar" \
  "${SOURCES[@]}" 2> "$BUILD/kotlinc.log"
echo "   warnings: $(grep -c 'warning:' "$BUILD/kotlinc.log" || true)"
if grep -q 'error:' "$BUILD/kotlinc.log"; then
  echo "compile failed:" >&2
  grep 'error:' "$BUILD/kotlinc.log" >&2
  exit 1
fi

echo "== 2/6 dex (D8, min-api 29) =="
java -Xmx640m -cp "$D8_JAR" com.android.tools.r8.D8 \
  --release --min-api 29 --lib "$ANDROID_JAR" \
  --output "$BUILD/dex" \
  "$BUILD/classes.jar" "${PROGRAM_JARS[@]}" 2> "$BUILD/d8.log"
if grep -q '^Error\|Compilation failed\|Fatal' "$BUILD/d8.log"; then
  tail -40 "$BUILD/d8.log" >&2
  exit 1
fi
ls -l "$BUILD/dex" | sed 's/^/   /'

echo "== 3/6 resources + manifest (aapt) =="
AAPT_ARGS=(-f -m -M "$ROOT/app/src/main/AndroidManifest.xml" -S "$ROOT/app/src/main/res" -I "$ANDROID_JAR" -F "$BUILD/base.apk")
# --replace-version is required: without it aapt silently keeps the
# versionCode/versionName already present in the manifest.
[ -n "${AKWAM_VERSION_CODE:-}" ] && AAPT_ARGS+=(--version-code "$AKWAM_VERSION_CODE" --replace-version)
[ -n "${AKWAM_VERSION_NAME:-}" ] && AAPT_ARGS+=(--version-name "$AKWAM_VERSION_NAME" --replace-version)
[ "$DEBUG" -eq 1 ] && AAPT_ARGS+=(--debug-mode)
"$AAPT" package "${AAPT_ARGS[@]}"
echo "   $(du -h "$BUILD/base.apk" | cut -f1) base APK"

echo "== 4/6 add dex =="
python3 "$HERE/add_dex.py" "$BUILD/base.apk" "$BUILD/dex" "$BUILD/unsigned.apk"
"$ZIPALIGN" -f -p 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"
echo "   $(du -h "$BUILD/aligned.apk" | cut -f1) aligned APK"

if [ "$SIGN" -eq 0 ]; then
  echo "== 5/6 skipped signing (--unsigned) =="
  cp "$BUILD/aligned.apk" "$BUILD/$APK_NAME"
  echo "APK: $BUILD/$APK_NAME"
  exit 0
fi

echo "== 5/6 sign =="
KEYSTORE="${AKWAM_KEYSTORE:-$ROOT/keystore/akwam-release.jks}"
STOREPASS="${AKWAM_STOREPASS:-akwam-tv-2026}"
KEYPASS="${AKWAM_KEYPASS:-$STOREPASS}"
ALIAS="${AKWAM_ALIAS:-akwam}"
if [ ! -f "$KEYSTORE" ]; then
  mkdir -p "$(dirname "$KEYSTORE")"
  echo "   generating release keystore (keep it: updates need this exact key)"
  keytool -genkeypair -v \
    -keystore "$KEYSTORE" -alias "$ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$STOREPASS" -keypass "$KEYPASS" \
    -dname "CN=Akwam TV, OU=Client, O=Akwam, L=Algiers, C=DZ" >/dev/null 2>&1
fi

"$APKSIGNER" sign \
  --ks "$KEYSTORE" --ks-key-alias "$ALIAS" \
  --ks-pass "pass:$STOREPASS" --key-pass "pass:$KEYPASS" \
  --min-sdk-version 29 \
  --v1-signing-enabled true --v2-signing-enabled true \
  --out "$BUILD/$APK_NAME" "$BUILD/aligned.apk"

echo "== 6/6 verify =="
"$APKSIGNER" verify --min-sdk-version 29 --verbose "$BUILD/$APK_NAME" | sed 's/^/   /'
"$AAPT" dump badging "$BUILD/$APK_NAME" | grep -E '^(package|application-label|launchable-activity|leanback-launchable-activity|sdkVersion|targetSdkVersion)' | sed 's/^/   /'

echo
echo "APK: $BUILD/$APK_NAME"
ls -l "$BUILD/$APK_NAME" | sed 's/^/   /'
sha256sum "$BUILD/$APK_NAME" | sed 's/^/   /'
