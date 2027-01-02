#!/usr/bin/env bash
# Lab S48 paso 4: construye ordering:jvm y ordering:aot y comprueba que la JVM usa la cache. En el homelab.
# La imagen arranca sin configuración y el servicio falla después: aquí solo interesa lo que dice la JVM al empezar.
set -euo pipefail
cd "$(dirname "$0")/.."
./mvnw -B -q -DskipTests package
docker build -q --target jvm -t ordering:jvm . > /dev/null
docker build --progress=plain -t ordering:aot . > /tmp/s48-aot-build.log 2>&1 \
  || { echo "FALLA docker build:"; grep -vE "^\s*$" /tmp/s48-aot-build.log | tail -60 | cut -c1-400; exit 1; }
echo "▶ Entrenamiento"
grep "AOTCache creation is complete" /tmp/s48-aot-build.log || true
docker run --rm --entrypoint ls ordering:aot -l /application/app.aot
for v in jvm aot; do echo "ordering:$v $(docker image inspect "ordering:$v" --format '{{.Size}}')"; done

FAILS=0
# Los tamaños en los que la JVM elegiría Serial, y uno grande. Que salga el banner de Spring prueba que siguió.
for shape in "256m 1" "512m 1" "512m 6" "2g 6"; do
  read -r mem cpus <<< "$shape"
  docker run --rm --memory="$mem" --cpus="$cpus" -e JAVA_TOOL_OPTIONS='-Xlog:aot' ordering:aot \
    > /tmp/s48-aot-run.log 2>&1 || true
  if grep -q "Using AOT-linked classes: true" /tmp/s48-aot-run.log && grep -q ":: Spring Boot ::" /tmp/s48-aot-run.log; then
    echo "  OK    $mem, $cpus CPU: arranca y usa app.aot"
  else
    echo "  FALLA $mem, $cpus CPU"; grep -E "\[(error|warning)" /tmp/s48-aot-run.log | head -4 | cut -c1-200 || true
    FAILS=$((FAILS + 1))
  fi
done
[[ $FAILS == 0 ]] && echo "RESULTADO: todo OK" || { echo "RESULTADO: $FAILS fallos"; exit 1; }
