#!/usr/bin/env bash
[ -n "${BASH_VERSION:-}" ] || exec bash "$0" "$@"
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
bash "$ROOT/scripts/ensure-tools.sh"
# shellcheck disable=SC1091
source "$ROOT/scripts/env.sh"
if ! command -v sqlite3 >/dev/null 2>&1; then
  echo "sqlite3 não encontrado. No Termux: pkg install sqlite. No Ubuntu: apt-get install sqlite3" >&2
  exit 1
fi
cd "$ROOT"
mkdir -p build/core-classes build/core-test-classes
rm -rf build/core-classes/* build/core-test-classes/*

echo "== compilando núcleo =="
kotlinc core/src/main/kotlin -classpath "$JSON_JAR" "${KOTLIN_OPTS[@]}" -d build/core-classes
echo "== compilando testes =="
kotlinc core/src/test/kotlin -classpath "build/core-classes:$JSON_JAR:$JUNIT_CP:$KSTD" "${KOTLIN_OPTS[@]}" -d build/core-test-classes

TEST_CLASSES=()
while IFS= read -r file; do
  name="$(basename "$file" .kt)"
  TEST_CLASSES+=("br.com.babaeletronica.monitor.$name")
done < <(grep -rl '@Test' core/src/test/kotlin | sort)
if [ "${#TEST_CLASSES[@]}" -eq 0 ]; then
  echo "nenhum teste encontrado" >&2
  exit 1
fi
echo "== rodando ${#TEST_CLASSES[@]} classes de teste =="
java -cp "build/core-classes:build/core-test-classes:$JSON_JAR:$JUNIT_CP:$KSTD" org.junit.runner.JUnitCore "${TEST_CLASSES[@]}"

if [ -f app/src/main/assets/web/app.js ]; then
  if command -v node >/dev/null 2>&1; then
    node --check app/src/main/assets/web/app.js
    echo "== app.js sintaxe ok =="
  fi
fi
