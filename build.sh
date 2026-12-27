#!/usr/bin/env bash
# Builds the signed APK with the Android SDK's own tools; no Gradle, no libraries.
# Needs ANDROID_HOME (or ANDROID_SDK_ROOT), Java 17+, KEYSTORE, KS_PASS, KS_ALIAS; VERSION_CODE and VERSION_NAME.
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$ANDROID_SDK_ROOT}"
TOOLS="$SDK/build-tools/$(ls "$SDK/build-tools" | sort -V | tail -1)"
PLATFORM="$SDK/platforms/$(ls "$SDK/platforms" | grep -E '^android-[0-9]+$' | sort -V | tail -1)/android.jar"
J="${JAVA_HOME:+$JAVA_HOME/bin/}"
X=""; [ -f "$TOOLS/aapt2.exe" ] && X=".exe"
rm -rf out && mkdir -p out/classes out/dex
"$TOOLS/aapt2$X" compile --dir res -o out/res.zip
"$TOOLS/aapt2$X" link -o out/raw.apk -I "$PLATFORM" --manifest AndroidManifest.xml --java out/gen --auto-add-overlay \
  --min-sdk-version 29 --target-sdk-version 35 --version-code "${VERSION_CODE:-1}" --version-name "${VERSION_NAME:-0.1.1}" out/res.zip
"${J}javac" -Xlint:all,-options,-deprecation -Werror --release 17 -cp "$PLATFORM" -d out/classes $(find src out/gen -name '*.java')
"${J}java" -cp "$TOOLS/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 29 --lib "$PLATFORM" --output out/dex $(find out/classes -name '*.class')
"${J}jar" uf out/raw.apk -C out/dex classes.dex
"$TOOLS/zipalign$X" -f -p 4 out/raw.apk out/aligned.apk
"${J}java" -jar "$TOOLS/lib/apksigner.jar" sign --ks "$KEYSTORE" --ks-key-alias "$KS_ALIAS" --ks-pass env:KS_PASS --out out/jd-listen-latest.apk out/aligned.apk
"${J}java" -jar "$TOOLS/lib/apksigner.jar" verify --print-certs out/jd-listen-latest.apk | head -2
ls -l out/jd-listen-latest.apk
