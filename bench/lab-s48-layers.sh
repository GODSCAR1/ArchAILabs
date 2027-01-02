#!/usr/bin/env bash
# Lab S48 paso 2: cambiar una clase solo debe cambiar la última capa de la imagen.
# Reconstruye ordering con una clase tocada y compara las capas con ordering:jvm. En el homelab.
set -euo pipefail
cd "$(dirname "$0")/.."
CLASS=src/main/java/com/codeja/master_acdc/MasterAcdcApplication.java
BACKUP=$(mktemp)
cp "$CLASS" "$BACKUP"
COMPILED=target/classes/com/codeja/master_acdc/MasterAcdcApplication.class
# Al salir se restaura el fuente y se borra la clase compilada, para que el siguiente package no la reutilice.
trap 'cp "$BACKUP" "$CLASS"; rm -f "$BACKUP" "$COMPILED"' EXIT
layers() { docker image inspect "$1" --format '{{range .RootFS.Layers}}{{println .}}{{end}}' | sed '/^$/d'; }

JAR=target/master-acdc-0.0.1-SNAPSHOT.jar
hashes() { printf '%-8s clase %s  jar %s\n' "$1" "$(sha256sum "$COMPILED" | cut -c1-12)" "$(sha256sum "$JAR" | cut -c1-12)"; }

hashes antes
# Un cambio real en el bytecode. Se borra la clase compilada para no depender de la detección de cambios de Maven.
sed -i 's|^    SpringApplication.run|    System.setProperty("lab.s48", "capas");\n&|' "$CLASS"
cmp -s "$CLASS" "$BACKUP" && { echo "El fuente no cambió"; exit 1; }
rm -f "$COMPILED"
./mvnw -B -q -DskipTests package
hashes después
docker build -q -t ordering:layers . > /dev/null

paste <(layers ordering:jvm) <(layers ordering:layers) \
  | awk '{ same = ($1 == $2); printf "capa %2d  %s\n", NR, same ? "igual" : "CAMBIA"; if (!same) { n++; last = NR } }
         END { ok = (n == 1 && last == NR); print ok ? "OK: solo cambia la última capa" : "FALLA: cambian " n+0 " capas"; exit !ok }'
echo
docker history ordering:layers --format '{{.Size}}\t{{.CreatedBy}}' | cut -c1-130 | head -9
docker image rm ordering:layers > /dev/null
