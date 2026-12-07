#!/usr/bin/env bash
set -euo pipefail

app_dir=$(cd -- "$(dirname -- "$0")" && pwd)
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}
tools="$sdk/build-tools/36.0.0"
platform="$sdk/platforms/android-37.0/android.jar"
output=${1:-"$app_dir/../../outputs/E01-Mic-Test.apk"}
debug_key="$HOME/.android/debug.keystore"

if [[ -n ${JAVA_HOME:-} ]]; then
    export PATH="$JAVA_HOME/bin:$PATH"
fi
if [[ ! -f "$debug_key" ]]; then
    mkdir -p "$(dirname -- "$debug_key")"
    keytool -genkeypair -keystore "$debug_key" -storepass android -keypass android \
        -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
        -dname 'CN=Android Debug,O=Android,C=US'
fi

work=$(mktemp -d "${TMPDIR:-/tmp}/e01-mic-build.XXXXXX")
trap 'rm -rf -- "$work"' EXIT
mkdir -p "$work/generated" "$work/classes" "$work/dex"

"$tools/aapt2" compile --dir "$app_dir/res" -o "$work/res.zip"
"$tools/aapt2" link -I "$platform" --manifest "$app_dir/AndroidManifest.xml" \
    --java "$work/generated" -o "$work/base.apk" "$work/res.zip"
javac --release 8 -Xlint:-options -encoding UTF-8 -classpath "$platform" -d "$work/classes" \
    "$work/generated/com/miauto/e01/mictest/R.java" "$app_dir/src/com/miauto/e01/mictest/"*.java
javac --release 8 -Xlint:-options -classpath "$platform:$work/classes" -d "$work/test" \
    "$app_dir/tests/com/miauto/e01/mictest/MicLevelSelfTest.java"
java -ea -classpath "$platform:$work/classes:$work/test" com.miauto.e01.mictest.MicLevelSelfTest
jar cf "$work/classes.jar" -C "$work/classes" .
"$tools/d8" --min-api 21 --lib "$platform" --output "$work/dex" "$work/classes.jar"
zip -q -j "$work/base.apk" "$work/dex/classes.dex"
"$tools/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"
"$tools/apksigner" sign --ks "$debug_key" --ks-key-alias androiddebugkey \
    --ks-pass pass:android --key-pass pass:android --v1-signing-enabled true \
    --v4-signing-enabled false --out "$work/signed.apk" "$work/aligned.apk"
"$tools/apksigner" verify --min-sdk-version 21 "$work/signed.apk"
mkdir -p "$(dirname -- "$output")"
mv -- "$work/signed.apk" "$output"
printf 'Built %s\n' "$output"
