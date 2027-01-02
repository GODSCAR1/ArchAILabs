#!/usr/bin/env bash
# Lab S48 paso 4: ¿arranca ordering:aot con cada memoria, CPU y recolector? Con poca memoria o una CPU la JVM elige
# Serial; si no puede cargar los objetos archivados de la cache, no avisa: termina. En el homelab, sin reconstruir.
# El servicio falla después por falta de configuración: que aparezca el banner de Spring ya prueba que la JVM siguió.
set -uo pipefail
IMAGE=${1:-ordering:aot}
printf '%-7s %-4s %-38s %-9s %-9s %s\n' memoria cpus opciones gc arranca cache
for shape in "256m 1" "512m 1" "512m 6" "1g 1" "2g 6"; do
  read -r mem cpus <<< "$shape"
  for opts in "" "-XX:+UseG1GC" "-XX:+UseSerialGC -XX:InitialRAMPercentage=25"; do
    out=$(docker run --rm --memory="$mem" --cpus="$cpus" \
      -e JAVA_TOOL_OPTIONS="-Xlog:aot*,gc:stdout $opts" "$IMAGE" 2>&1 || true)
    gc=$(grep -oE "Using (G1|Serial|Parallel|The Z Garbage Collector)" <<< "$out" | head -1 | cut -d' ' -f2)
    boots=NO; grep -q ":: Spring Boot ::" <<< "$out" && boots=sí
    cache=no; grep -qE "Using AOT-linked classes: true" <<< "$out" && cache=sí
    [[ $boots == NO ]] && cache="$(grep -E "\[error" <<< "$out" | head -1 | sed 's/^.*\] //' | cut -c1-110)"
    printf '%-7s %-4s %-38s %-9s %-9s %s\n' "$mem" "$cpus" "${opts:-(por defecto)}" "${gc:-?}" "$boots" "$cache"
  done
done
