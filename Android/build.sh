#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_SDK_ROOT:?Set ANDROID_SDK_ROOT to the Android SDK}"
: "${JAVA_HOME:?Set JAVA_HOME to JDK 17 or later}"

tools="$ANDROID_SDK_ROOT/build-tools/36.0.0"
platform="$ANDROID_SDK_ROOT/platforms/android-36/android.jar"
build="${ANDROID_BUILD_DIR:-$PWD/build}"
mkdir -p "$build"/{generated,classes,dex}
build="$(cd "$build" && pwd)"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"

"$tools/aapt2" compile --dir res -o "$build/resources.zip"
mkdir -p "$build/language/res/raw"
cp ../Shared/island_strings.json ../Shared/us_listings.deflate ../public/stock.html "$build/language/res/raw/"
cp ../Shared/market_logo_index.json ../Shared/market_logo_atlas.png "$build/language/res/raw/"
"$tools/aapt2" compile --dir "$build/language/res" -o "$build/language.zip"
"$tools/aapt2" link -I "$platform" -A ../Shared/IssuerLogos --manifest AndroidManifest.xml --java "$build/generated" \
    -o "$build/resources.apk" "$build/resources.zip" "$build/language.zip"
find src "$build/generated" -name '*.java' -print > "$build/java-sources"
javac --release 8 -encoding UTF-8 -classpath "$platform" -d "$build/classes" @"$build/java-sources"
jar cf "$build/classes.jar" -C "$build/classes" .
"$tools/d8" --min-api 26 --lib "$platform" --output "$build/dex" "$build/classes.jar"

cp "$build/resources.apk" "$build/unaligned.apk"
zip -q -j "$build/unaligned.apk" "$build/dex/classes.dex"
"$tools/zipalign" -f 4 "$build/unaligned.apk" "$build/unsigned.apk"
if [[ -n "${ANDROID_KEYSTORE:-}" ]]; then
    : "${ANDROID_KEY_ALIAS:?Set Android release key alias}"
    : "${ANDROID_KEY_PASSWORD_FILE:?Set release key password file}"
    "$tools/apksigner" sign --ks "$ANDROID_KEYSTORE" --ks-key-alias "$ANDROID_KEY_ALIAS" \
        --ks-pass "file:$ANDROID_KEY_PASSWORD_FILE" --out "$build/Nosce-Island.apk" "$build/unsigned.apk"
    "$tools/apksigner" verify --verbose "$build/Nosce-Island.apk"
    "$tools/zipalign" -c 4 "$build/Nosce-Island.apk"
    printf 'Signed APK: %s\n' "$build/Nosce-Island.apk"
else
    printf 'Unsigned APK: %s\n' "$build/unsigned.apk"
fi
