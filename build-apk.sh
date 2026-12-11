#!/usr/bin/env bash
#
# Build the PowerTV WebView APK without Gradle.
# Requires the Android SDK build-tools + platform jar and a JDK.
#
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"

# Android SDK: explicit env first, then the usual Linux, Windows and macOS installs.
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
if [ -z "$SDK" ]; then
  for candidate in "$HOME/Android/Sdk" "${LOCALAPPDATA:-}/Android/Sdk" "$HOME/Library/Android/sdk"; do
    if [ -d "$candidate" ]; then
      SDK="$candidate"
      break
    fi
  done
fi
SDK="${SDK:-$HOME/Android/Sdk}"
BT="${BUILD_TOOLS:-$SDK/build-tools/36.0.0}"

# Platform jar: android-36 when installed, otherwise the newest platform available.
PLATFORM="${PLATFORM_JAR:-}"
if [ -z "$PLATFORM" ]; then
  for candidate in "$SDK/platforms/android-36/android.jar" "$SDK"/platforms/android-*/android.jar; do
    if [ -f "$candidate" ]; then
      PLATFORM="$candidate"
      break
    fi
  done
fi
PLATFORM="${PLATFORM:-$SDK/platforms/android-36/android.jar}"

# JDK 17+: explicit env first, then Android Studio's bundled runtime.
if [ -z "${JAVA_HOME:-}" ]; then
  for candidate in "/opt/android-studio/jbr" \
                   "/c/Program Files/Android/Android Studio/jbr" \
                   "$HOME/Android Studio/jbr" \
                   "/Applications/Android Studio.app/Contents/jbr/Contents/Home"; do
    if [ -f "$candidate/bin/java" ] || [ -f "$candidate/bin/java.exe" ]; then
      JAVA_HOME="$candidate"
      break
    fi
  done
fi
JAVA_HOME="${JAVA_HOME:-/opt/android-studio/jbr}"
KEYSTORE="${KEYSTORE:-$HOME/.android/debug.keystore}"
KS_PASS="${KS_PASS:-android}"
KEY_ALIAS="${KEY_ALIAS:-androiddebugkey}"
KEY_PASS="${KEY_PASS:-android}"
PKG="com.powerplayx.powertv"
VERSION_FILE="$ROOT/build-number.txt"
LAST_BUILD="$(cat "$VERSION_FILE" 2>/dev/null || echo 11)"
BUILD_NUMBER=$((LAST_BUILD + 1))
VERSION_NAME="$(python3 - "$BUILD_NUMBER" <<'PYV'
import sys
b = int(sys.argv[1])
if b < 100:
    v = "2.0.%d" % b
elif b < 1000:
    v = "2.1.%d" % (b - 100)
elif b < 10000:
    v = "2.2.%d" % (b - 1000)
elif b < 100000:
    v = "2.3.%d" % (b - 10000)
else:
    v = "2.4.%d" % (b - 100000)
print(v)
PYV
)"
echo "==> build $BUILD_NUMBER, version $VERSION_NAME"
OUT="${OUT:-$ROOT/PowerTV-WebView-$VERSION_NAME.apk}"

export PATH="$JAVA_HOME/bin:$PATH"
BUILD="$ROOT/build"
SRC_RES="$ROOT/app/src/main/res"
SRC_JAVA="$ROOT/app/src/main/java"
SRC_MANIFEST="$ROOT/app/src/main/AndroidManifest.xml"

for f in "$BT/aapt2" "$BT/d8" "$BT/zipalign" "$BT/apksigner" "$PLATFORM"; do
  [ -f "$f" ] || [ -f "$f.exe" ] || [ -x "$f" ] || { echo "Missing build tool: $f" >&2; exit 1; }
done
[ -f "$KEYSTORE" ] || { echo "Missing keystore: $KEYSTORE" >&2; exit 1; }

rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"

# aapt2 wants a package= attribute in the manifest; Gradle supplies it from namespace.
python3 - "$SRC_MANIFEST" "$BUILD/AndroidManifest.xml" "$PKG" <<'PY'
import re, sys
src, dst, pkg = sys.argv[1], sys.argv[2], sys.argv[3]
text = open(src, encoding="utf-8").read()
if not re.search(r"<manifest[^>]*\bpackage\s*=", text):
    text = re.sub(r"<manifest\b", '<manifest package="%s"' % pkg, text, count=1)
open(dst, "w", encoding="utf-8").write(text)
PY

echo "==> compiling resources"
"$BT/aapt2" compile --dir "$SRC_RES" -o "$BUILD/res.zip"

echo "==> linking resources"
"$BT/aapt2" link \
  -o "$BUILD/app-unsigned.apk" \
  -I "$PLATFORM" \
  --manifest "$BUILD/AndroidManifest.xml" \
  --java "$BUILD/gen" \
  --min-sdk-version 23 \
  --target-sdk-version 35 \
  --version-code "$BUILD_NUMBER" \
  --version-name "$VERSION_NAME" \
  "$BUILD/res.zip"

echo "==> compiling Java"
find "$SRC_JAVA" -name '*.java' > "$BUILD/sources.txt"
find "$BUILD/gen" -name '*.java' >> "$BUILD/sources.txt"
"$JAVA_HOME/bin/javac" -encoding UTF-8 \
  -source 17 -target 17 -nowarn \
  -classpath "$PLATFORM" \
  -d "$BUILD/classes" \
  @"$BUILD/sources.txt"

echo "==> dexing"
find "$BUILD/classes" -name '*.class' -print0 \
  | xargs -0 "$BT/d8" --lib "$PLATFORM" --min-api 23 --output "$BUILD/dex"

echo "==> packaging"
python3 - "$BUILD/app-unsigned.apk" "$BUILD/dex/classes.dex" "$BUILD/app-with-dex.apk" <<'PY'
import shutil, sys, zipfile
src, dex, dst = sys.argv[1:4]
shutil.copyfile(src, dst)
with zipfile.ZipFile(dst, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, "classes.dex")
PY

echo "==> aligning"
"$BT/zipalign" -f -p 4 "$BUILD/app-with-dex.apk" "$BUILD/app-aligned.apk"

echo "==> signing"
"$BT/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-key-alias "$KEY_ALIAS" \
  --ks-pass "pass:$KS_PASS" \
  --key-pass "pass:$KEY_PASS" \
  --v4-signing-enabled false \
  --out "$OUT" \
  "$BUILD/app-aligned.apk"
rm -f "$OUT.idsig"

echo "==> verifying"
"$BT/apksigner" verify --verbose --print-certs "$OUT" | sed -n '1,12p'

echo "==> updating release metadata"
python3 "$ROOT/update-release.py" "$BUILD_NUMBER" "$VERSION_NAME" "$OUT"
python3 - "$ROOT/app/build.gradle.kts" "$BUILD_NUMBER" "$VERSION_NAME" <<'PYG'
import re, sys
path, build, version = sys.argv[1], sys.argv[2], sys.argv[3]
text = open(path, encoding="utf-8").read()
text = re.sub(r"versionCode = \d+", "versionCode = " + build, text, count=1)
text = re.sub(r'versionName = "[^"]+"', 'versionName = "' + version + '"', text, count=1)
open(path, "w", encoding="utf-8").write(text)
PYG
printf '%s\n' "$BUILD_NUMBER" > "$VERSION_FILE"

echo
ls -lh "$OUT"
echo "Built $OUT ($VERSION_NAME, versionCode $BUILD_NUMBER)"
