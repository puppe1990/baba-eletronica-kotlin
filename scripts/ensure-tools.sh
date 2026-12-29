#!/usr/bin/env bash
[ -n "${BASH_VERSION:-}" ] || exec bash "$0" "$@"
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TOOLS="$ROOT/.tools"
mkdir -p "$TOOLS"
fetch() {
  local name="$1" url="$2"
  if [ ! -s "$TOOLS/$name" ]; then
    echo "baixando $name..." >&2
    local tmp="$TOOLS/$name.tmp"
    curl --retry 3 -fsSL -o "$tmp" "$url"
    mv "$tmp" "$TOOLS/$name"
  fi
}
fetch junit-4.13.2.jar https://repo.maven.apache.org/maven2/junit/junit/4.13.2/junit-4.13.2.jar
fetch hamcrest-core-1.3.jar https://repo.maven.apache.org/maven2/org/hamcrest/hamcrest-core/1.3/hamcrest-core-1.3.jar
fetch json-20240303.jar https://repo.maven.apache.org/maven2/org/json/json/20240303/json-20240303.jar
if [ "${1:-}" = build ]; then
  if [ -n "${ANDROID_HOME:-}" ] && [ -f "$ANDROID_HOME/platforms/android-34/android.jar" ]; then
    cp "$ANDROID_HOME/platforms/android-34/android.jar" "$TOOLS/android-34.jar"
  else
    fetch android-34.jar https://raw.githubusercontent.com/Sable/android-platforms/master/android-34/android.jar
  fi
fi
