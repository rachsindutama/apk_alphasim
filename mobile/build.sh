#!/bin/bash
# Builds AlphaSimReceiver companion app for Android phones (API 26..34).
set -e
cd "$(dirname "$0")"

SDK=${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}
BT=$SDK/build-tools/36.0.0
ANDROID_JAR=$SDK/platforms/android-36/android.jar
NAME=AlphaSimReceiver
KEYSTORE=debug.keystore

rm -rf build && mkdir -p build/gen build/classes build/dex

if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -alias debug -keyalg RSA -keysize 2048 -validity 10000 \
    -keystore "$KEYSTORE" -storepass android -keypass android -dname "CN=AlphaSim Receiver"
fi

"$BT/aapt" package -f -m -J build/gen -M AndroidManifest.xml -S res -I "$ANDROID_JAR"
find build/gen src -name '*.java' > build/sources.txt
javac -source 8 -target 8 -Xlint:-options -encoding UTF-8 \
  -cp "$ANDROID_JAR" -d build/classes @build/sources.txt
"$BT/d8" --min-api 26 --release --lib "$ANDROID_JAR" \
  --output build/dex $(find build/classes -name '*.class')
"$BT/aapt" package -f -M AndroidManifest.xml -S res -I "$ANDROID_JAR" -F build/unsigned.apk
(cd build/dex && zip -q ../unsigned.apk classes.dex)
"$BT/zipalign" -f 4 build/unsigned.apk build/aligned.apk
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --min-sdk-version 26 --out "$NAME.apk" build/aligned.apk
echo "built $NAME.apk ($(stat -c %s "$NAME.apk" 2>/dev/null || stat -f %z "$NAME.apk") bytes)"
