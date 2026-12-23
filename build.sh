#!/bin/bash
# Builds BYD Toolkit without Gradle: aapt -> javac -> dx -> aapt add -> zipalign -> apksigner.
# Needs (Ubuntu): aapt apksigner zipalign dalvik-exchange android-sdk-platform-23, and a JDK.
set -euo pipefail
cd "$(dirname "$0")"
ANDROID_JAR=${ANDROID_JAR:-/usr/lib/android-sdk/platforms/android-23/android.jar}
OUT=build
rm -rf "$OUT" && mkdir -p "$OUT/gen" "$OUT/classes"

aapt package -f -m -J "$OUT/gen" -M AndroidManifest.xml -S res -I "$ANDROID_JAR" \
    -F "$OUT/app.unsigned.apk"

javac -Xlint:-options -source 8 -target 8 -encoding UTF-8 -nowarn \
    -bootclasspath "$ANDROID_JAR" -classpath "$ANDROID_JAR:libs/core-3.5.3.jar" -d "$OUT/classes" \
    $(find src "$OUT/gen" -name '*.java')

dalvik-exchange --dex --min-sdk-version=24 --output="$OUT/classes.dex" "$OUT/classes" libs/core-3.5.3.jar
(cd "$OUT" && aapt add app.unsigned.apk classes.dex >/dev/null)

zipalign -f -p 4 "$OUT/app.unsigned.apk" "$OUT/app.aligned.apk"

KS=${KEYSTORE:-keystore/bydtoolkit.jks}
# The key and its password live only in keystore/ (ignored by git), never in the repo.
PWF="$(dirname "$KS")/password.txt"
if [ ! -f "$KS" ]; then
  mkdir -p "$(dirname "$KS")"
  head -c 24 /dev/urandom | base64 | tr -d '/+=' > "$PWF"
  PW=$(cat "$PWF")
  keytool -genkeypair -keystore "$KS" -storepass "$PW" -keypass "$PW" -alias bydtoolkit \
      -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=BYD Toolkit" >/dev/null 2>&1
fi
PW=${KEYSTORE_PASS:-$(cat "$PWF")}
apksigner sign --ks "$KS" --ks-pass "pass:$PW" --key-pass "pass:$PW" --ks-key-alias bydtoolkit \
    --out "$OUT/BydToolkit.apk" "$OUT/app.aligned.apk"
apksigner verify --print-certs "$OUT/BydToolkit.apk" | head -3
ls -l "$OUT/BydToolkit.apk"
