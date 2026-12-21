#!/usr/bin/env bash
# .github/scripts/install-tools.sh — herramientas de verify-quality.sh en el runner (lab S47, paso 3).
# Las mismas versiones que en local; verify-quality.sh comprueba Semgrep 1.182.x y Gitleaks 8.30.x y falla si no.
# Spectral y oasdiff no se instalan aquí: verify-quality.sh los ejecuta con imágenes de Docker fijadas
# (stoplight/spectral:6.15.1, tufin/oasdiff:v1.12.2), igual que en local y en el homelab.
set -euo pipefail
SEMGREP_VERSION="1.182.0"
GITLEAKS_VERSION="8.30.0"
GITLEAKS_SHA256="79a3ab579b53f71efd634f3aaf7e04a0fa0cf206b7ed434638d1547a2470a66e"
OPENSPEC_VERSION="1.14.3"   # la misma que en local (generatedBy de los comandos)

pipx install "semgrep==${SEMGREP_VERSION}"

tmp=$(mktemp -d)
curl -sSfL -o "$tmp/gitleaks.tgz" \
  "https://github.com/gitleaks/gitleaks/releases/download/v${GITLEAKS_VERSION}/gitleaks_${GITLEAKS_VERSION}_linux_x64.tar.gz"
echo "${GITLEAKS_SHA256}  $tmp/gitleaks.tgz" | sha256sum -c -
tar -xzf "$tmp/gitleaks.tgz" -C "$tmp" gitleaks
sudo install "$tmp/gitleaks" /usr/local/bin/gitleaks

npm install -g "@fission-ai/openspec@${OPENSPEC_VERSION}"

# Parser XML endurecido de los comprobadores de mutantes (lab S21); en local, scripts/requirements.txt.
sudo apt-get update -q
sudo apt-get install -y -q --no-install-recommends python3-defusedxml

# La distribución de Maven que usa ./mvnw (la misma 3.10.0 en los cuatro servicios). Se descarga aquí, con
# reintentos, y no a mitad del script: una descarga fallida de repo.maven.apache.org dejaba la capa 1 en rojo
# sin que Maven llegara a arrancar (lab S47, paso 3). Con la cache de ~/.m2/wrapper suele ser instantáneo.
for attempt in 1 2 3 4; do
  ./mvnw -B -q --version && break
  (( attempt < 4 )) || { echo "No se pudo descargar la distribución de Maven tras $attempt intentos." >&2; exit 1; }
  echo "Descarga de Maven fallida (intento $attempt); reintento en $((attempt * 20)) s." >&2
  sleep $((attempt * 20))
done

SEMGREP_ENABLE_VERSION_CHECK=0 semgrep --version
gitleaks version
openspec --version
