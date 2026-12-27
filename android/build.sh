#!/usr/bin/env bash
# Compila la APK. En Ubuntu 24.04: sudo apt install aapt apksigner zipalign dalvik-exchange android-sdk-platform-23 openjdk-21-jdk-headless
# Uso: KEYSTORE=/ruta/surco.jks KEYPASS=clave ./build.sh   (la firma nunca va en el repositorio)
set -euo pipefail
cd "$(dirname "$0")"
J=/usr/lib/android-sdk/platforms/android-23/android.jar
CODE=${VERSION_CODE:-5}; NAME=${VERSION_NAME:-1.4}
rm -rf build; mkdir -p build/{gen,cls,assets,dex}
cp ../docs/{index.html,peerjs.min.js,manifest.webmanifest,icon-180.png,icon-192.png} build/assets/
A=(-f -M AndroidManifest.xml -S res -I "$J" --min-sdk-version 26 --target-sdk-version 33 --version-code "$CODE" --version-name "$NAME")
aapt package "${A[@]}" -J build/gen -m
javac -nowarn -Xlint:-options -encoding UTF-8 -source 8 -target 8 -bootclasspath "$J" -d build/cls $(find src build/gen -name '*.java')
dalvik-exchange --dex --min-sdk-version=26 --output=build/dex/classes.dex build/cls
aapt package "${A[@]}" -0 arsc -A build/assets -F build/raw.apk
(cd build/dex && zip -q ../raw.apk classes.dex)
zipalign -f 4 build/raw.apk build/aligned.apk
apksigner sign --ks "$KEYSTORE" --ks-pass env:KEYPASS --out build/Auren.apk build/aligned.apk
apksigner verify --verbose build/Auren.apk | head -5
