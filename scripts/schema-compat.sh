#!/usr/bin/env bash
# scripts/schema-compat.sh <base-ref> — expandir-contraer (lab S16, paso 4): el código de la rama base debe seguir
# funcionando con el esquema de esta rama. Se ejecutan los tests de persistencia de la base con las migraciones de
# la rama; si fallan, la migración no es solo "expandir" y el despliegue rompería la versión anterior mientras
# conviven. Lo llama verify-quality.sh (--part schema-compat). Zona protegida: solo lo edita una persona.
set -euo pipefail
BASE=${1:-origin/main}
MIGRATIONS=src/main/resources/db/migration
git rev-parse -q --verify "$BASE" >/dev/null \
  || { echo "AC/DC: no encuentro $BASE para comparar el esquema (¿clon superficial? En CI hace falta fetch-depth: 0)." >&2; exit 1; }
if git diff --quiet "$BASE"...HEAD -- "$MIGRATIONS"; then
  echo "  sin migraciones nuevas respecto a $BASE: nada que comprobar"
  exit 0
fi
WORK=$(mktemp -d)
trap 'git worktree remove --force "$WORK/base-code" >/dev/null 2>&1 || true; rm -rf "$WORK"' EXIT
git worktree add -q --detach "$WORK/base-code" "$BASE"
rm -rf "$WORK/base-code/$MIGRATIONS"
cp -r "$MIGRATIONS" "$WORK/base-code/$MIGRATIONS"
echo "  código de $BASE con las migraciones de esta rama"
(cd "$WORK/base-code" && ./mvnw -B -q test-compile failsafe:integration-test failsafe:verify \
  -Dit.test='*RepositoryAdapterIT,*QueryAdapterIT,*PersistenceIT,CustomerRegistrationFacadeIT' \
  -Dfailsafe.failIfNoSpecifiedTests=false -Dmaven.test.redirectTestOutputToFile=true) \
  || { echo "AC/DC: los tests de persistencia de $BASE fallan con el esquema de esta rama: la migración no es compatible hacia atrás. Divídela en expandir (este PR) y contraer (un PR posterior, cuando ningún código use lo antiguo)." >&2; exit 1; }
echo "  los tests de persistencia de $BASE pasan con el esquema nuevo"
