#!/bin/sh
# Builds the test app without Gradle: aapt2, javac, d8, apksigner from the SDK.
# Output: build/test-launcher.apk (signed with a local debug key).
set -eu
cd "$(dirname "$0")"

SDK=${ANDROID_HOME:-$HOME/Android/Sdk}
BT=$SDK/build-tools/${BUILD_TOOLS:-36.1.0}
JAR=$SDK/platforms/${PLATFORM:-android-36}/android.jar
JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk}
OUT=build

rm -rf "$OUT"
mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/dex"

"$BT/aapt2" compile --dir res -o "$OUT/res/res.zip"
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml \
    --java "$OUT/gen" -o "$OUT/unsigned.apk" "$OUT/res/res.zip"

"$JAVA_HOME/bin/javac" --release 11 -classpath "$JAR" -d "$OUT/classes" \
    $(find src "$OUT/gen" -name '*.java')

"$BT/d8" --release --min-api 30 --lib "$JAR" --output "$OUT/dex" \
    $(find "$OUT/classes" -name '*.class')
(cd "$OUT/dex" && zip -q ../unsigned.apk classes.dex)

"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

KEY=$HOME/.android/debug.keystore
if [ ! -f "$KEY" ]; then
    mkdir -p "$(dirname "$KEY")"
    "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$KEY" -storepass android \
        -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 \
        -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
fi
# No v4 signature (.idsig): with one, `adb install` streams the app over
# Incremental FS, and this kernel panics mounting incfs at every boot
# (incfs_kill_sb) -> boot loop -> after 5 boots the factory restore.
rm -f "$OUT/test-launcher.apk.idsig"
"$BT/apksigner" sign --ks "$KEY" --ks-pass pass:android --key-pass pass:android \
    --v4-signing-enabled false \
    --out "$OUT/test-launcher.apk" "$OUT/aligned.apk"

echo "$OUT/test-launcher.apk"
