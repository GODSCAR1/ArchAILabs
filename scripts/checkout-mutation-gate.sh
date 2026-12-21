#!/usr/bin/env bash
# scripts/checkout-mutation-gate.sh — capa 3 del coordinador de la SAGA de checkout (lab S22, paso 10).
# Muta solo ordering.domain.checkout (dominio puro) con sus tests unitarios: execution pit-checkout del pom.
# Lo usan verify-quality.sh (--full siempre; --fast si la rama toca el dominio del checkout) y el job
# mutation-testing de CI. Lo escribe y lo mantiene una persona.
set -euo pipefail
# Suelo propio (segunda capa): aunque alguien baje pit.checkout.mutationThreshold en el pom, el gate no lo acepta.
PIT_FLOOR=99
PIT_MIN=$(tr -d '\r' < pom.xml | sed -n 's:.*<pit.checkout.mutationThreshold>\([0-9]*\)</pit.checkout.mutationThreshold>.*:\1:p' | head -1)
(( ${PIT_MIN:-0} >= PIT_FLOOR )) \
  && tr -d '\r' < pom.xml | grep -q '<mutationThreshold>${pit.checkout.mutationThreshold}</mutationThreshold>' \
  || { echo "AC/DC: el umbral de PIT del checkout en pom.xml (${PIT_MIN:-ausente}) está por debajo de $PIT_FLOOR o desconectado de la execution pit-checkout. No se baja: restáuralo (docs/lab-s22.md, protecciones del paso 10)." >&2; exit 1; }
if grep -qsE 'mutationThreshold|pitest|mutators' <<<"${MAVEN_OPTS:-} ${MAVEN_ARGS:-} $(cat .mvn/maven.config 2>/dev/null)"; then
  echo "AC/DC: MAVEN_OPTS, MAVEN_ARGS o .mvn/maven.config tocan la configuración de PIT. El umbral de mutation testing no se cambia por entorno." >&2; exit 1
fi
REPORT=target/pit-reports/checkout/mutations.xml
rm -f "$REPORT"

# Lista los mutantes no muertos del informe (parser XML endurecido, como el resto de comprobadores de PIT).
list_alive() {
  local py=""
  for c in python3 python; do command -v "$c" >/dev/null && "$c" -c 'import defusedxml' 2>/dev/null && { py=$c; break; }; done
  [[ -n "$py" && -f "$REPORT" ]] || return 0
  "$py" - "$REPORT" "$1" >&2 <<'PYEOF'
import sys
from defusedxml.ElementTree import parse

alive = [m for m in parse(sys.argv[1]).getroot() if m.get("status") != "KILLED"]
if alive:
    print(sys.argv[2])
for m in alive:
    print(" ", m.get("status"), m.findtext("mutatedClass").rsplit(".", 1)[-1],
          m.findtext("mutatedMethod"), "línea", m.findtext("lineNumber"), "-", m.findtext("description"))
PYEOF
}

mkdir -p target/pit-history   # lab S47: historial de PIT (historyInputFile/historyOutputFile en pom.xml; cache en CI)
if ! PIT_OUT=$(./mvnw -B -ntp test-compile org.pitest:pitest-maven:mutationCoverage@pit-checkout 2>&1); then
  grep -aE '^>> (Generated|Line Coverage)|did not pass the mutation|threshold' <<<"$PIT_OUT" >&2 || true
  if ! grep -qaE '^>> Generated [0-9]+ mutations' <<<"$PIT_OUT"; then
    echo "AC/DC: PIT no llegó a generar mutaciones en el checkout. Últimas líneas de su salida:" >&2
    grep -av '^\[INFO\] Download' <<<"$PIT_OUT" | tail -40 >&2 || true
  fi
  list_alive "AC/DC: mutantes vivos o sin cubrir en ordering.domain.checkout:"
  echo "AC/DC: el mutation score del coordinador de checkout está por debajo de ${PIT_MIN}% (o PIT falló). Cada mutante vivo es una regla de la SAGA sin test: escribe el test de transición que la revela (dominio puro, sin Mockito). El umbral no se baja." >&2
  exit 1
fi
grep -aE '^>> Generated [0-9]+ mutations' <<<"$PIT_OUT" | sed 's/^/  checkout: /' || true
list_alive "  aviso: mutantes vivos admitidos por el umbral (cada uno suele ser una regla de la SAGA sin test):"
