#!/usr/bin/env bash
# Builds a minimal local "Android SDK" with just platforms/android-<API>/android.jar, assembled from
# Robolectric's android-all jar on Maven Central (the real framework classes for that API level).
#
# What it is for: the :androidCheck compile check (docs/BUILD.md), which type-checks framework-only
# Android code (e.g. :capture's AccessibilityService / NotificationListenerService / TileService)
# where Google's SDK download (dl.google.com) is blocked.
#
# What it is NOT: an SDK that AGP can build APKs with. AGP itself, aapt2 and every androidx library
# live only on Google Maven, so assembleDebug needs a normal machine or CI (.github/workflows/ci.yml).
# For the same reason this script does not write local.properties (that would switch Android ON).
#
# android-all holds implementation classes, hidden APIs included, so a hidden-API call can compile
# here and still fail on CI against the public android.jar. CI is the source of truth.
#
# Usage: scripts/make-local-sdk.sh [dest]   (default: <repo>/build-local-sdk; ~230 MB download once)
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DEST="${1:-$ROOT/build-local-sdk}"
API="${API:-37}"
ALL_VERSION="${ALL_VERSION:-17-robolectric-16653203}"   # Android 17 = API 37
BASE="https://repo1.maven.org/maven2/org/robolectric/android-all/$ALL_VERSION"
JAR="android-all-$ALL_VERSION.jar"
CACHE="$DEST/.cache"
PLATFORM="$DEST/platforms/android-$API"

mkdir -p "$CACHE" "$PLATFORM"
if [ ! -s "$CACHE/$JAR" ] || [ ! -s "$CACHE/$JAR.sha1" ]; then
  curl -fsSL --retry 12 --retry-delay 30 --retry-max-time 900 -o "$CACHE/$JAR.sha1" "$BASE/$JAR.sha1"
  curl -fsSL --retry 12 --retry-delay 30 --retry-max-time 900 -o "$CACHE/$JAR.part" "$BASE/$JAR"
  mv "$CACHE/$JAR.part" "$CACHE/$JAR"
fi
echo "$(cut -c1-40 "$CACHE/$JAR.sha1")  $CACHE/$JAR" | sha1sum -c --quiet

if [ ! -s "$PLATFORM/android.jar" ] || [ "$CACHE/$JAR" -nt "$PLATFORM/android.jar" ]; then
  TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT
  # Keep the public framework namespaces only (android.*, plus the org.json/xml/apache bits apps see).
  ( cd "$TMP" && unzip -q "$CACHE/$JAR" 'android/*' 'org/json/*' 'org/xmlpull/*' 'org/w3c/*' 'org/xml/*' 'org/apache/http/*' 2>/dev/null || true )
  ( cd "$TMP" && rm -f "$PLATFORM/android.jar" && jar --create --file "$PLATFORM/android.jar" . )
fi
cat > "$PLATFORM/source.properties" <<PROPS
Pkg.Desc=Android SDK Platform $API (local compile-check stub from org.robolectric:android-all:$ALL_VERSION)
Pkg.Revision=1
AndroidVersion.ApiLevel=$API
PROPS
echo "Local SDK stub ready: $PLATFORM/android.jar ($(du -h "$PLATFORM/android.jar" | cut -f1))"
