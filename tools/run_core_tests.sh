#!/usr/bin/env bash
# Compila o "núcleo" do app (VISCA, conexão, motor do joystick, detecção automática) e roda os testes contra a
# câmera de mentira (tools/mock_camera.py). Não precisa de Android nem de internet: usa o compilador Kotlin que
# já vem dentro do Gradle (pasta "lib" dele). Se o Gradle estiver em outro lugar:  GRADLE_LIB=/caminho/lib ./run_core_tests.sh
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
OUT="${TMPDIR:-/tmp}/tfptz-core-test"

GLIB="${GRADLE_LIB:-}"
if [ -z "$GLIB" ]; then
  for d in /opt/gradle/lib "$(dirname "$(dirname "$(readlink -f "$(command -v gradle 2>/dev/null || echo /nonexistent/x)")")")/lib"; do
    if ls "$d"/kotlin-compiler-embeddable-*.jar >/dev/null 2>&1; then GLIB="$d"; break; fi
  done
fi
if [ -z "$GLIB" ]; then
  echo "Não achei o compilador Kotlin do Gradle. Defina GRADLE_LIB=<pasta lib do Gradle>." >&2
  exit 2
fi

pick() { ls "$GLIB"/$1 2>/dev/null | head -n1; }
STD="$(pick 'kotlin-stdlib-[0-9]*.jar')"
COMPILER_CP="$(pick 'kotlin-compiler-embeddable-*.jar'):$STD:$(pick 'kotlin-script-runtime-*.jar'):$(pick 'kotlin-reflect-*.jar'):$(pick 'kotlin-daemon-embeddable-*.jar'):$(pick 'trove4j-*.jar'):$(pick 'kotlinx-coroutines-core-jvm-*.jar'):$(pick 'annotations-*.jar')"

rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/run"

echo "==> Compilando o núcleo + testes"
java -cp "$COMPILER_CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -cp "$STD" -d "$OUT/classes" \
  $(find "$ROOT/app/src/main/java/br/com/tfeventos/ptz/core" -name '*.kt' | sort) \
  "$HERE/test/CoreTests.kt"

echo "==> Rodando os testes"
java -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$OUT/classes:$STD" CoreTestsKt "$HERE/mock_camera.py" "$OUT/run"
