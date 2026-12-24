#!/usr/bin/env bash
# .github/scripts/ci-legs.sh — de los servicios que toca el cambio a las patas de la matrix (lab S47).
# Entrada: CHANGES (salida "changes" de paths-filter) y ORDERING_SHARDS (trozos de los IT de ordering).
# Salida en $GITHUB_OUTPUT: legs (JSON para matrix.include), services (JSON, para el job image),
# ordering (true/false) y shards.
# Cada pata ejecuta ./verify-quality.sh --full --service <service> [--part <part>]:
#   ordering-service  N trozos de IT (tests:K/N) + una pata de capa 3 (pit); el job coverage junta la cobertura
#   catalog-service   main (todo menos la capa 3) + pit (vista de ventas)
#   resto             la pata completa
# En un pull_request que toca migraciones (filtro ordering-migrations), además ordering-service-schema-compat:
# los tests de persistencia de la rama base con las migraciones del PR (expandir-contraer).
# jar: la pata que publica el jar del servicio (paso 5). coverage: sube su jacoco.exec para el job coverage.
set -euo pipefail
: "${CHANGES:?}" "${ORDERING_SHARDS:?}"
SCHEMA=false
[[ "${GITHUB_EVENT_NAME:-}" == pull_request ]] && jq -e 'index("ordering-migrations") != null' <<<"$CHANGES" >/dev/null && SCHEMA=true
legs=$(jq -c --argjson n "$ORDERING_SHARDS" --argjson schema "$SCHEMA" '
  [ .[] | select(. != "shared" and . != "ordering-migrations") as $s
    | if $s == "ordering-service" then
        [range(1; $n + 1) | {service: $s, part: "tests:\(.)/\($n)", leg: "\($s)-tests-\(.)", jar: (. == 1), coverage: true}]
        + [{service: $s, part: "pit", leg: "\($s)-pit", jar: false, coverage: false}]
      elif $s == "catalog-service" then
        [{service: $s, part: "main", leg: $s, jar: true, coverage: false},
         {service: $s, part: "pit", leg: "\($s)-pit", jar: false, coverage: false}]
      else
        [{service: $s, part: "", leg: $s, jar: true, coverage: false}]
      end
  ] | flatten
  + (if $schema then [{service: "ordering-service", part: "schema-compat", leg: "ordering-service-schema-compat", jar: false, coverage: false}] else [] end)' <<<"$CHANGES")
ordering=$(jq -r 'index("ordering-service") != null' <<<"$CHANGES")
{
  echo "legs=$legs"
  echo "services=$(jq -c '[.[] | select(. != "shared" and . != "ordering-migrations")]' <<<"$CHANGES")"
  echo "ordering=$ordering"
  echo "shards=$ORDERING_SHARDS"
} >> "$GITHUB_OUTPUT"
{
  echo "Servicios: $(jq -c '[.[] | select(. != "shared" and . != "ordering-migrations")]' <<<"$CHANGES")"
  echo
  echo "Patas: $(jq -r 'map(.leg) | join(", ")' <<<"$legs")"
} >> "$GITHUB_STEP_SUMMARY"
