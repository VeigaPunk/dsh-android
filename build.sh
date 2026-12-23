#!/bin/sh
# Packs the APK with nothing but the Android SDK tools: aapt2, javac, d8, zipalign, apksigner.
# Usage: build.sh <abi> <dir with the native programs and dsh.tar> <out.apk>
# Env: ANDROID_HOME, KEYSTORE, KEYSTORE_PASSWORD_FILE, VERSION_NAME, VERSION_CODE
set -eu
abi=$1 bins=$2 out=$3
cd "$(dirname "$0")"
tools=$ANDROID_HOME/build-tools/36.1.0 platform=$ANDROID_HOME/platforms/android-36/android.jar
work=$(mktemp -d)
trap 'rm -r "$work"' EXIT
mkdir -p "$work/lib/$abi" "$work/classes" "$work/assets"

"$tools/aapt2" compile --dir res -o "$work/res.zip"
"$tools/aapt2" link -o "$work/base.apk" -I "$platform" --manifest AndroidManifest.xml -A assets \
  --min-sdk-version 28 --target-sdk-version 28 --version-name "$VERSION_NAME" --version-code "$VERSION_CODE" \
  --java "$work/gen" "$work/res.zip"
javac -nowarn -Xlint:-options --release 11 -classpath "$platform" -d "$work/classes" \
  $(find src "$work/gen" -name '*.java')
"$tools/d8" --release --min-api 28 --lib "$platform" --output "$work" $(find "$work/classes" -name '*.class')
for name in node bash git rg compat; do cp "$bins/$name" "$work/lib/$abi/lib$name.so"; done
cp "$bins/dsh.tar" "$work/assets/"
cp -r licenses "$work/assets/licenses"
(cd "$work" && zip -q -9 -X -r base.apk classes.dex lib assets)
"$tools/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"
"$tools/apksigner" sign --ks "$KEYSTORE" --ks-pass "file:$KEYSTORE_PASSWORD_FILE" --out "$out" "$work/aligned.apk"
"$tools/apksigner" verify --min-sdk-version 28 "$out"
ls -l "$out"
