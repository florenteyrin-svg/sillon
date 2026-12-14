#!/bin/bash
# Construit Films.apk (Android SDK attendu dans /root/android-sdk)
set -e
cd "$(dirname "$0")"
SDK=${ANDROID_HOME:-/root/android-sdk}; BT=$SDK/build-tools/35.0.0; AJ=$SDK/platforms/android-34/android.jar
VC=${1:-1}; VN=${2:-1.0}
rm -rf build && mkdir -p build/gen build/classes
$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -o build/base.apk -I $AJ --manifest AndroidManifest.xml --java build/gen \
  --min-sdk-version 26 --target-sdk-version 34 --version-code $VC --version-name $VN build/res.zip
javac -nowarn --release 11 -cp $AJ -d build/classes $(find src build/gen -name '*.java') 2>&1 | grep -v "Picked up" || true
$BT/d8 --release --min-api 26 --lib $AJ --output build $(find build/classes -name '*.class') 2>&1 | grep -v "Picked up" || true
cp build/base.apk build/unsigned.apk && (cd build && zip -q unsigned.apk classes.dex)
$BT/zipalign -f 4 build/unsigned.apk build/aligned.apk
[ -f films.keystore ] || keytool -genkeypair -keystore films.keystore -alias films -keyalg RSA -keysize 2048 \
  -validity 10000 -storepass filmsapp -keypass filmsapp -dname "CN=Films" 2>&1 | grep -v "Picked up"
$BT/apksigner sign --ks films.keystore --ks-pass pass:filmsapp --out Films.apk build/aligned.apk 2>&1 | grep -v "Picked up" || true
