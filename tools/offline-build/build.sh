#!/usr/bin/env bash
# Builds a debug APK without the Android SDK or Android Gradle Plugin.
# Used where Google's Maven (dl.google.com) is unreachable. With Android Studio, use ./gradlew assembleDebug instead.
#
# Needs: Java 17+, aapt2, zipalign, apksigner, dx (Debian/Ubuntu: apt install aapt zipalign apksigner dalvik-exchange)
# and these jars (Maven Central), paths given as env vars:
#   ANDROID_ALL  org.robolectric:android-all:14-robolectric-10818077 (framework classes + resources.arsc)
#   KOTLIN_DIR   kotlin-compiler-embeddable 2.1.0 + kotlin-stdlib 2.1.0, kotlin-script-runtime 2.1.0,
#                kotlin-reflect 1.6.10, kotlin-daemon-embeddable 2.1.0, trove4j 1.0.20200330,
#                annotations 13.0, kotlinx-coroutines-core-jvm 1.6.4
# Note: android-all also contains hidden framework APIs, so this build would not catch a call to one.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
SRC="$ROOT/app/src/main"
B="${BUILD_DIR:-/tmp/phoneagent-build}"
AJ="${ANDROID_ALL:?set ANDROID_ALL}"
K="${KOTLIN_DIR:?set KOTLIN_DIR}"
KSTD="$K/kotlin-stdlib-2.1.0.jar"
KCP="$K/kotlin-compiler-embeddable-2.1.0.jar:$KSTD:$K/kotlin-script-runtime-2.1.0.jar:$K/kotlin-reflect-1.6.10.jar:$K/kotlin-daemon-embeddable-2.1.0.jar:$K/trove4j-1.0.20200330.jar:$K/annotations-13.0.jar:$K/kotlinx-coroutines-core-jvm-1.6.4.jar"
DX="$(command -v dx || command -v dalvik-exchange)"
# ASM (Maven Central org.ow2.asm:asm + asm-tree 9.x) for Desugar.java, which turns Java 8 lambdas into classes
ASM_CP="${ASM_CP:-$HOME/.m2/repository/org/ow2/asm/asm/9.7.1/asm-9.7.1.jar:$HOME/.m2/repository/org/ow2/asm/asm-tree/9.7.1/asm-tree-9.7.1.jar}"
VERSION_NAME="${VERSION_NAME:-0.5.5}"
VERSION_CODE="${VERSION_CODE:-10}"
OUT="$ROOT/dist/PhoneAgent-$VERSION_NAME-debug.apk"

rm -rf "$B"; mkdir -p "$B"/{res,gen,classes,dex,std,test}

echo "1/6 resources"
sed 's#<manifest xmlns:android="http://schemas.android.com/apk/res/android">#<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.dev129.phoneagent">#' \
  "$SRC/AndroidManifest.xml" > "$B/AndroidManifest.xml"
aapt2 compile --dir "$SRC/res" -o "$B/res/res.zip"
aapt2 link -I "$AJ" --manifest "$B/AndroidManifest.xml" -o "$B/base.apk" --java "$B/gen" \
  --min-sdk-version 26 --target-sdk-version 34 --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" "$B/res/res.zip"

# Permissions the code needs at run time; a missing one is a crash on the phone, not a build error.
for perm in INTERNET ACCESS_NETWORK_STATE POST_NOTIFICATIONS FOREGROUND_SERVICE FOREGROUND_SERVICE_DATA_SYNC WAKE_LOCK; do
  grep -q "android.permission.$perm\"" "$SRC/AndroidManifest.xml" || { echo "manifest is missing $perm" >&2; exit 1; }
done
grep -q 'android:name=".DownloadService"' "$SRC/AndroidManifest.xml" && grep -q 'foregroundServiceType="dataSync"' "$SRC/AndroidManifest.xml" \
  || { echo "manifest is missing the DownloadService with foregroundServiceType=dataSync" >&2; exit 1; }
grep -q 'android:networkSecurityConfig="@xml/network_security_config"' "$SRC/AndroidManifest.xml" \
  && grep -q 'cleartextTrafficPermitted="true"' "$SRC/res/xml/network_security_config.xml" \
  && grep -q '>127.0.0.1<' "$SRC/res/xml/network_security_config.xml" \
  || { echo "plain http to the engine on 127.0.0.1 is not allowed by the network security config" >&2; exit 1; }
echo "manifest permissions ok"

echo "2/6 kotlin"
java -Xmx3g -cp "$KCP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
  -classpath "$AJ:$KSTD" -jvm-target 1.8 -Xlambdas=class -Xsam-conversions=class -Xstring-concat=inline \
  -Xno-param-assertions -Xno-call-assertions -d "$B/classes" "$SRC/java" "$B/gen"
javac --release 8 -nowarn -cp "$AJ" -d "$B/classes" "$B"/gen/com/dev129/phoneagent/R.java

echo "3/6 safety gate checks"
java -cp "$KCP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect \
  -classpath "$AJ:$KSTD:$B/classes" -jvm-target 1.8 -d "$B/test" "$ROOT/tools/offline-build/SafetyGateCheck.kt"
java -cp "$B/test:$B/classes:$KSTD:$AJ" com.dev129.phoneagent.SafetyGateCheckKt

echo "4/6 dex"
(cd "$B/std" && unzip -qo "$KSTD" && rm -rf META-INF/versions)
# dx has no lambda desugaring: with min API 26 it turns invokedynamic into invoke-custom, and Android
# has no LambdaMetafactory.metafactory, so that code crashes with NoSuchMethodError (0.5.2 Download).
# The Kotlin 2.x stdlib uses such lambdas, so rewrite them into plain classes first.
java -cp "$ASM_CP" "$ROOT/tools/offline-build/Desugar.java" "$B/classes" "$B/std"
"$DX" --dex --min-sdk-version=26 --output="$B/dex/classes.dex" "$B/classes" "$B/std"
if LC_ALL=C grep -aq -e 'LambdaMetafactory' -e 'StringConcatFactory' -e 'java/lang/invoke/CallSite' "$B/dex/classes.dex"; then
  echo "classes.dex still has invokedynamic bootstraps Android can't run" >&2; exit 1
fi
echo "dex has no LambdaMetafactory or StringConcatFactory"

echo "5/6 package"
cp "$B/base.apk" "$B/unsigned.apk"; (cd "$B/dex" && zip -q "$B/unsigned.apk" classes.dex)
# On-device engine (llama.cpp llama-server, static arm64; see tools/offline-build/build-llama.sh)
if [ -f "$SRC/jniLibs/arm64-v8a/libllamaserver.so" ]; then
  rm -rf "$B/lib" && mkdir -p "$B/lib" && cp -r "$SRC/jniLibs/arm64-v8a" "$B/lib/"
  (cd "$B" && zip -q unsigned.apk lib/arm64-v8a/libllamaserver.so)
else
  echo "warning: no on-device engine binary; the 'On this phone' provider will say it isn't supported" >&2
fi
zipalign -f -p 4 "$B/unsigned.apk" "$B/aligned.apk"

echo "6/6 sign (throwaway debug key, kept next to this script)"
KS="$ROOT/tools/offline-build/debug.keystore"
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias phoneagentdebug \
  -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=PhoneAgent Debug"
mkdir -p "$ROOT/dist"
apksigner sign --ks "$KS" --ks-pass pass:android --key-pass pass:android --ks-key-alias phoneagentdebug \
  --min-sdk-version 26 --v4-signing-enabled false --out "$OUT" "$B/aligned.apk"
apksigner verify "$OUT" && sha256sum "$OUT"
