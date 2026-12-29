#!/usr/bin/env bash
[ -n "${BASH_VERSION:-}" ] || exec bash "$0" "$@"
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
bash "$ROOT/scripts/ensure-tools.sh" build
# shellcheck disable=SC1091
source "$ROOT/scripts/env.sh"
if [ -n "${ANDROID_HOME:-}" ] && [ -d "$ANDROID_HOME/build-tools/35.0.0" ]; then
  export PATH="$ANDROID_HOME/build-tools/35.0.0:$PATH"
fi
cd "$ROOT"
rm -rf build/app-classes build/dex build/out build/res.zip
mkdir -p build/app-classes build/dex build/out

echo "== compilando Kotlin (núcleo + Android) =="
kotlinc core/src/main/kotlin app/src/main/kotlin -classpath "$ANDROID_JAR:$JSON_JAR" "${KOTLIN_OPTS[@]}" -d build/app-classes

echo "== recursos e assets (aapt2) =="
aapt2 compile --dir app/src/main/res -o build/res.zip
aapt2 link --manifest app/src/main/AndroidManifest.xml -I "$ANDROID_JAR" \
  -A app/src/main/assets -o build/out/base.apk build/res.zip

echo "== dex (d8) =="
jar --create --file build/app.jar -C build/app-classes .
d8 --lib "$ANDROID_JAR" --min-api 26 --output build/dex build/app.jar "$KSTD" >build/d8.log 2>&1 || { tail -60 build/d8.log >&2; exit 1; }

echo "== empacotando e assinando =="
cp build/out/base.apk build/out/unsigned.apk
(cd build/dex && zip -q ../out/unsigned.apk classes*.dex)
KEYSTORE="$ROOT/keystore/baba-debug.jks"
if [ ! -f "$KEYSTORE" ]; then
  KEYSTORE="$ROOT/build/debug.keystore"
  if [ ! -f "$KEYSTORE" ]; then
    keytool -genkeypair -keystore "$KEYSTORE" -storepass android -keypass android \
      -alias debug -keyalg RSA -keysize 2048 -validity 10000 -storetype PKCS12 \
      -dname "CN=Baba Eletronica" >/dev/null 2>&1
  fi
fi
apksigner sign --ks "$KEYSTORE" --ks-key-alias debug --ks-pass pass:android --key-pass pass:android \
  --out build/baba-eletronica.apk build/out/unsigned.apk
apksigner verify build/baba-eletronica.apk
echo "APK: build/baba-eletronica.apk ($(stat -c%s build/baba-eletronica.apk) bytes)"
