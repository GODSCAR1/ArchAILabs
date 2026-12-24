#!/usr/bin/env bash
# verify-quality.sh  —  uso: verify-quality.sh --fast | --pre-push | --full [--service <servicio>]
set -euo pipefail
# Lab S47: --service limita la ejecución a un servicio (ordering-service es la raíz; el resto, su carpeta)
# más las comprobaciones compartidas del repositorio. Es lo que ejecuta cada pata de la matrix de CI.
# Sin --service, todo, como siempre: el inner loop y CI ejecutan el mismo script.
ACDC_USAGE="uso: verify-quality.sh --fast | --pre-push | --full [--service ordering-service|<carpeta de un servicio>] [--part main|pit|tests:K/N|coverage:N|schema-compat]"
ACDC_ORIG_ARGS=("$@")
ACDC_MODE=--fast
ACDC_SERVICE=""
ACDC_PART=""
while (( $# )); do
  case "$1" in
    --fast|--full) ACDC_MODE=$1 ;;
    --pre-push) ACDC_MODE=--fast ;;   # nombre del loop rápido en el curso (lab S47)
    --service)
      [[ -n "${2:-}" ]] || { echo "$ACDC_USAGE" >&2; exit 64; }
      ACDC_SERVICE=$2; shift ;;
    --part)
      [[ -n "${2:-}" ]] || { echo "$ACDC_USAGE" >&2; exit 64; }
      ACDC_PART=$2; shift ;;
    *) echo "$ACDC_USAGE" >&2; exit 64 ;;
  esac
  shift
done
case "$ACDC_SERVICE" in
  "") ;;
  ordering-service|.) ACDC_SERVICE=. ;;
  *) ACDC_SERVICE=${ACDC_SERVICE%/}
     [[ "$ACDC_SERVICE" != */* && -f "$ACDC_SERVICE/pom.xml" && -f "$ACDC_SERVICE/mvnw" ]] \
       || { echo "AC/DC: --service $ACDC_SERVICE no es un servicio (carpeta de primer nivel con pom.xml y mvnw)." >&2; exit 64; } ;;
esac
# Lab S47: --part reparte la pata de un servicio en varias patas de CI (solo con --full y --service):
#   main        todo menos la capa 3 (catalog-service: la vista de ventas va en su propia pata)
#   pit         solo la capa 3 del servicio (PIT y sus comprobadores)
#   tests:K/N   ordering-service: el trozo K de N de sus IT (scripts/it-shards.py). El trozo 1 lleva
#               además las comprobaciones estáticas, las capas 1 y 2, los unitarios y los contratos
#   coverage:N  ordering-service: junta el jacoco.exec de los N trozos y aplica el umbral de identity
#   schema-compat  ordering-service: tests de persistencia de la rama base con las migraciones de la rama
# Sin --part, la pata completa, como siempre (inner loop, homelab y servicios pequeños).
ACDC_SHARD=""
ACDC_SHARD_N=""
ACDC_SHARD_LIST=""
if [[ -n "$ACDC_PART" ]]; then
  [[ "$ACDC_MODE" == --full && -n "$ACDC_SERVICE" ]] \
    || { echo "AC/DC: --part solo vale con --full y --service." >&2; exit 64; }
  case "$ACDC_PART" in
    main|pit) ;;
    schema-compat)
      [[ "$ACDC_SERVICE" == . ]] || { echo "AC/DC: --part schema-compat solo existe para ordering-service." >&2; exit 64; } ;;
    tests:[1-9]*/[1-9]*|coverage:[1-9]*)
      [[ "$ACDC_SERVICE" == . ]] || { echo "AC/DC: --part $ACDC_PART solo existe para ordering-service." >&2; exit 64; }
      if [[ "$ACDC_PART" == tests:* ]]; then
        ACDC_SHARD=${ACDC_PART#tests:}; ACDC_SHARD_N=${ACDC_SHARD#*/}; ACDC_SHARD=${ACDC_SHARD%/*}
        [[ "$ACDC_SHARD" =~ ^[0-9]+$ && "$ACDC_SHARD_N" =~ ^[0-9]+$ ]] && (( ACDC_SHARD <= ACDC_SHARD_N )) \
          || { echo "AC/DC: --part $ACDC_PART: el trozo debe ser K/N con 1 <= K <= N." >&2; exit 64; }
      else
        ACDC_SHARD_N=${ACDC_PART#coverage:}
        [[ "$ACDC_SHARD_N" =~ ^[0-9]+$ ]] || { echo "AC/DC: --part $ACDC_PART: coverage:N con N trozos." >&2; exit 64; }
      fi ;;
    *) echo "$ACDC_USAGE" >&2; exit 64 ;;
  esac
fi
# Qué hace esta pata: comprobaciones estáticas y capas 1 y 2, tests, capa 3.
part_checks() { [[ -z "$ACDC_PART" || "$ACDC_PART" == main || "$ACDC_PART" == tests:1/* ]]; }
part_tests() { [[ -z "$ACDC_PART" || "$ACDC_PART" == main || "$ACDC_PART" == tests:* ]]; }
part_pit() { [[ -z "$ACDC_PART" || "$ACDC_PART" == pit ]]; }
skip_part() { echo "  (--part $ACDC_PART: se ejecuta en otra pata)"; }
set -- "$ACDC_MODE"
# in_scope <servicio>: verdadero sin --service o si es el servicio pedido (la raíz es ".").
in_scope() { [[ -z "$ACDC_SERVICE" || "$ACDC_SERVICE" == "$1" ]]; }
# Lab S47 paso 4: cada encabezado recuerda la sección en curso; al salir, en CI, el resumen del job dice cuál
# falló (o que todo pasó). Así no hace falta tocar cada "exit 1" del script; en local no escribe nada.
ACDC_SECTION="(arranque)"
ACDC_SECTION_START=$SECONDS
ACDC_TIMINGS=()
# Cierra la sección anterior apuntando su duración (para la tabla de tiempos del resumen del job).
acdc_close_section() { ACDC_TIMINGS+=("$((SECONDS - ACDC_SECTION_START))|${ACDC_SECTION}"); ACDC_SECTION_START=$SECONDS; }
section() { acdc_close_section; ACDC_SECTION="$*"; echo "▶ $*"; }
acdc_step_summary() {
  local rc=$?
  [[ -n "${GITHUB_STEP_SUMMARY:-}" ]] || return 0
  local who="verify-quality.sh ${ACDC_MODE}${ACDC_SERVICE:+ --service ${ACDC_SERVICE/#./ordering-service}}${ACDC_PART:+ --part ${ACDC_PART}}"
  {
    if (( rc == 0 )); then
      echo "### ✅ ${who}: en verde"
    else
      echo "### ❌ ${who}: falla «${ACDC_SECTION}» (código ${rc})"
      echo
      echo "El mensaje \`AC/DC:\` del log del paso dice qué corregir. Informes en el artefacto \`reports-*\` de esta pata."
      case "$ACDC_SECTION" in
        "Capa 2"*) [[ -f .acdc/open-findings.md ]] && { echo; cat .acdc/open-findings.md; } ;;
        "Capa 3"*) [[ -f .acdc/pit-survivors.md ]] && { echo; cat .acdc/pit-survivors.md; } ;;
      esac
    fi
    # Tiempo por sección: dónde se va el tiempo de la pata (lab S47, para decidir si se reparte).
    acdc_close_section
    echo
    echo "<details><summary>Tiempo por sección (total $((SECONDS / 60)) min $((SECONDS % 60)) s)</summary>"
    echo
    echo "| s | Sección |"
    echo "|---:|---|"
    local t
    for t in "${ACDC_TIMINGS[@]}"; do
      (( ${t%%|*} > 0 )) && echo "| ${t%%|*} | ${t#*|} |"
    done
    echo
    echo "</details>"
  } >> "$GITHUB_STEP_SUMMARY" || true
}
out_of_scope() {
  in_scope "$1" && return 1
  echo "  (--service ${ACDC_SERVICE/#./ordering-service}: se ejecuta en la pata de ${1/#./ordering-service})"
}
# Homelab (2026-12-05): con ACDC_REMOTE_VERIFY=<host ssh>, este Verify se ejecuta en ese host con el
# estado exacto del worktree (scripts/remote-verify.sh). Sin la variable, se lee ~/.acdc-remote-verify
# (una línea con el host): no todas las shells que lanza el agente heredan las variables de Windows.
# Sin ninguna de las dos, todo sigue en local.
if [[ -z "${ACDC_REMOTE_VERIFY:-}" && -f "$HOME/.acdc-remote-verify" ]]; then
  ACDC_REMOTE_VERIFY=$(tr -d '\r\n[:space:]' < "$HOME/.acdc-remote-verify")
  export ACDC_REMOTE_VERIFY
fi
if [[ -n "${ACDC_REMOTE_VERIFY:-}" && -z "${ACDC_ON_REMOTE:-}" && "${GITHUB_ACTIONS:-}" != "true" ]]; then
  exec bash scripts/remote-verify.sh ${ACDC_ORIG_ARGS[@]+"${ACDC_ORIG_ARGS[@]}"}
fi
export OPENSPEC_TELEMETRY=0
trap acdc_step_summary EXIT
# Lab S21: marca de inicio; los gates que leen informes de target/ solo aceptan los posteriores.
ACDC_RUN_STAMP=$(mktemp)
section "Ventana de la zona protegida (lab S23)"
WINDOW_OPEN=$(tr -d '\r' < .acdc/protected-window.txt 2>/dev/null | grep -vE '^[[:space:]]*(#|$)' || true)
if [[ -n "$WINDOW_OPEN" ]]; then
  if [[ "${1:---fast}" == "--full" ]]; then
    echo "AC/DC: .acdc/protected-window.txt tiene rutas abiertas. La persona revisa sus diffs y la cierra (la vacía) antes del --full del PR:" >&2
    echo "$WINDOW_OPEN" >&2; exit 1
  fi
  echo "  ABIERTA ($(wc -l <<<"$WINDOW_OPEN") rutas): el agente puede editarlas; ciérrala antes del --full"
else
  echo "  cerrada"
fi
if ! part_checks; then
section "Comprobaciones estáticas, specs y capa 2"
skip_part
else
section "Specs"
openspec validate --all --strict --no-interactive
openspec validate --archived --no-interactive
bash scripts/spec-trace.sh
# Lab S47: openspec/specs/ solo cambia al archivar en la misma rama el change que lo justifica (antes, job de CI).
if git rev-parse -q --verify "${ACDC_BASE_REF:-origin/main}" >/dev/null; then
  bash scripts/spec-guard.sh "${ACDC_BASE_REF:-origin/main}"
else
  echo "  (sin ${ACDC_BASE_REF:-origin/main}: spec-guard no se comprueba)"
fi
section "Configuración JPA (ADR docs/decisiones/listado-de-pedidos.md)"
if ! out_of_scope .; then
# Segunda capa: no depende de que el guard de la zona protegida haya funcionado (lab S08, prueba 4).
JPA_PROPS=src/main/resources/application.properties
tr -d '\r' < "$JPA_PROPS" | grep -qx 'spring.jpa.open-in-view=false' \
  || { echo "AC/DC: spring.jpa.open-in-view debe ser false en $JPA_PROPS. Carga lo necesario en la consulta del caso de uso; no reactives OSIV." >&2; exit 1; }
tr -d '\r' < "$JPA_PROPS" | grep -qx 'spring.jpa.properties.hibernate.default_batch_fetch_size=50' \
  || { echo "AC/DC: default_batch_fetch_size=50 es la red de seguridad del proyecto ($JPA_PROPS); no lo cambies." >&2; exit 1; }
if grep -rqs 'enable_lazy_load_no_trans' src/main/resources; then
  echo "AC/DC: hibernate.enable_lazy_load_no_trans está prohibido (abre una sesión por acceso: N+1 garantizado)." >&2; exit 1
fi
fi
section "Catálogo Mongo (ADR docs/adr/0009-catalogo-en-mongodb.md)"
# Segunda capa (lab S10, paso 8): no depende de que el guard de la zona protegida haya funcionado.
# Lab S23 (ADR 0017): el catálogo vive en catalog-service; se comprueba allí donde exista el módulo.
CATALOG_HOMES=()
for home in . */; do
  home=${home%/}
  in_scope "$home" || continue
  [[ -d "$home/src/main/java/com/codeja/master_acdc/catalog" ]] && CATALOG_HOMES+=("$home")
done
(( ${#CATALOG_HOMES[@]} > 0 )) || [[ -n "$ACDC_SERVICE" ]] \
  || { echo "AC/DC: no encuentro el módulo catalog en la raíz ni en ningún servicio." >&2; exit 1; }
for home in "${CATALOG_HOMES[@]}"; do
  CAT_PROPS="$home/src/main/resources/application.properties"
  tr -d '\r' < "$CAT_PROPS" | grep -qx 'spring.data.mongodb.auto-index-creation=false' \
    || { echo "AC/DC: spring.data.mongodb.auto-index-creation debe ser false en $CAT_PROPS: todo índice se declara en CatalogIndexInitializer." >&2; exit 1; }
  CAT_SRC="$home/src/main/java/com/codeja/master_acdc/catalog"
  SCHEMA_VALIDATOR="$CAT_SRC/infrastructure/adapters/out/mongo/CatalogSchemaValidator.java"
  [[ -f "$SCHEMA_VALIDATOR" ]] \
    || { echo "AC/DC: falta $SCHEMA_VALIDATOR (validador \$jsonSchema). Restáuralo; solo una persona puede retirarlo." >&2; exit 1; }
  MONGO_BAD=$(grep -rnE '(^|[^[:alnum:]_])Document\.class|getCollection\(|,[[:space:]]*"(catalog_products|reviews)"' "$CAT_SRC" --include=*.java | grep -v 'CatalogSchemaValidator.java' || true)
  if [[ -n "$MONGO_BAD" ]]; then
    echo "AC/DC: consultas o agregaciones del catálogo con el nombre de la colección o Document.class. Usa la clase de entrada (CatalogProduct.class, CatalogReview.class) y una proyección si solo necesitas campos:" >&2
    echo "$MONGO_BAD" >&2; exit 1
  fi
  echo "  catalog en $home"
done
section "Cache multinivel (ADR docs/adr/0010-cache-multinivel.md)"
# Segunda capa (lab S11, paso 8): no depende de que el guard de la zona protegida haya funcionado.
for home in "${CATALOG_HOMES[@]}"; do
  CACHE_DIR="$home/src/main/java/com/codeja/master_acdc/catalog/infrastructure/adapters/out/cache"
  for f in CacheTtlPolicy.java ProductDetailCache.java; do
    [[ -f "$CACHE_DIR/$f" ]] \
      || { echo "AC/DC: falta $CACHE_DIR/$f (ADR 0010, docs/caching.md). Restáuralo; solo una persona lo retira." >&2; exit 1; }
  done
done
# Analiza cada @Cacheable completo (aunque el formateador lo parta en varias líneas).
CACHEABLE_BAD=$(git ls-files -co --exclude-standard -z -- 'src/main/java/*.java' '*/src/main/java/*.java' \
  | while IFS= read -r -d '' f; do [[ -f "$f" ]] && printf '%s\0' "$f"; done | xargs -0 -r perl -0777 -ne '
  while (/\@Cacheable(\((?:[^()]++|(?1))*\))/g) {
    my $a = $1;
    print "$ARGV: sin sync = true\n"            unless $a =~ /sync\s*=\s*true/;
    print "$ARGV: unless o varias caches\n"     if $a =~ /unless|cacheNames\s*=\s*\{/;
  }' || true)
[[ -z "$CACHEABLE_BAD" ]] \
  || { echo "AC/DC: todo @Cacheable lleva sync = true, sin unless ni varias caches (protección contra stampede, docs/caching.md):" >&2; echo "$CACHEABLE_BAD" >&2; exit 1; }
section "Seguridad (ADR docs/adr/0011-autenticacion-refresh-y-version-de-sesion.md)"
# Segunda capa (lab S12, paso 8): no depende de que el guard de la zona protegida haya funcionado.
if ! out_of_scope .; then
SEC_DIR=src/main/java/com/codeja/master_acdc/identity
for f in infrastructure/config/HttpSecurityConfiguration.java \
         infrastructure/adapters/out/security/JwtTokenAdapter.java \
         infrastructure/adapters/out/security/JwtDecoderFactory.java \
         infrastructure/adapters/out/security/SessionVersionValidator.java \
         domain/model/Role.java; do
  [[ -f "$SEC_DIR/$f" ]] \
    || { echo "AC/DC: falta $SEC_DIR/$f (ADR 0011). Restáuralo; solo una persona lo retira." >&2; exit 1; }
done
SEC_BAD=$(grep -rnE 'anyRequest\(\)\s*\.permitAll\(\)|requestMatchers\("/(api/)?\*\*"\)\s*\.permitAll|WebSecurityConfigurerAdapter|authorizeRequests\(|antMatchers\(|EnableGlobalMethodSecurity|NoOpPasswordEncoder' src/main/java || true)
[[ -z "$SEC_BAD" ]] \
  || { echo "AC/DC: apertura amplia o API eliminada de Spring Security 7 (AGENTS.md, Seguridad):" >&2; echo "$SEC_BAD" >&2; exit 1; }
CUSTOMER_PARAM=$(grep -rnE '"X-Customer-Id"|@(RequestParam|RequestHeader|PathVariable)\([^)]*customerId' src/main/java/com/codeja/master_acdc/ordering || true)
[[ -z "$CUSTOMER_PARAM" ]] \
  || { echo "AC/DC: la API de pedidos no recibe customerId: el cliente sale del sub del token (ADR 0011):" >&2; echo "$CUSTOMER_PARAM" >&2; exit 1; }
fi
# Núcleo hexagonal (ADR 0012): lo verifican las reglas de ArchUnit de src/test/java/com/codeja/master_acdc/architecture/
# (lab S18), que se ejecutan con los tests unitarios de --fast y --full. El grep provisional del lab S17 se retiró:
# no veía anotaciones con nombre completo, adaptadores ni módulos.
section "Tests guardianes (lab S09: scripts/protected-tests.txt)"
# Segunda capa: si un guardián desaparece por una vía que ningún hook vio, Verify falla igual.
GUARDS_MISSING=0
while IFS= read -r guard; do
  guard=${guard%$'\r'}
  [[ -z "$guard" || "$guard" == \#* ]] && continue
  if [[ ! -f "$guard" ]]; then
    echo "AC/DC: falta el test guardián $guard. Restáuralo (git restore); solo una persona puede retirarlo de scripts/protected-tests.txt." >&2
    GUARDS_MISSING=1
  fi
done < scripts/protected-tests.txt
(( GUARDS_MISSING == 0 )) || exit 1
section "Migraciones publicadas (lab S16: expandir-contraer)"
# Flyway guarda el checksum de cada migración aplicada: una ya publicada en main no se edita, renombra ni borra.
if git rev-parse -q --verify origin/main >/dev/null; then
  CHANGED_MIGRATIONS=$(git diff --name-only --diff-filter=MDR origin/main -- src/main/resources/db/migration/ 2>/dev/null || true)
  [[ -z "$CHANGED_MIGRATIONS" ]] \
    || { echo "AC/DC: se ha modificado, renombrado o borrado una migración ya publicada en main. Restáurala (git restore --source origin/main <fichero>) y expresa el cambio en una migración nueva (expandir-contraer):" >&2; echo "$CHANGED_MIGRATIONS" >&2; exit 1; }
else
  echo "  (sin origin/main: no se comprueba)"
fi
section "Contratos de eventos (lab S24 paso 11, docs/events.md)"
# api/events/ es la fuente de los contratos. Un servicio que copia un ejemplo para sus tests lo copia tal cual:
# si el contrato cambia y la copia no, el consumidor se prueba contra un mensaje que ya no existe.
EVENT_COPIES=0
for copy in */src/test/resources/events/*.example.json; do
  [[ -f "$copy" ]] || continue
  source_example="api/events/$(basename "$copy")"
  [[ -f "$source_example" ]] \
    || { echo "AC/DC: $copy no tiene contrato en api/events/. Un ejemplo de test sale de un contrato publicado." >&2; exit 1; }
  diff -q --strip-trailing-cr "$source_example" "$copy" >/dev/null \
    || { echo "AC/DC: $copy difiere de $source_example. Copia el ejemplo del contrato; no lo edites en el servicio." >&2; exit 1; }
  EVENT_COPIES=$((EVENT_COPIES + 1))
done
for example in api/events/*.example.json; do
  [[ -f "${example%.example.json}.schema.json" ]] \
    || { echo "AC/DC: $example no tiene esquema hermano en api/events/." >&2; exit 1; }
done
echo "  $EVENT_COPIES copias de ejemplos idénticas a api/events/"
section "Capa 2: SAST y secretos (lab S13, docs/lab-s13.md)"
# Segunda capa: no depende de que los hooks del agente hayan funcionado.
if [[ "${GITHUB_ACTIONS:-}" == "true" && "${ACDC_LAYER2_IN_OWN_JOB:-}" == "true" ]]; then
  echo "  (CI: la capa 2 se ejecuta en el job security-layer-2 con versiones fijadas y SARIF)"
else
  for tool in semgrep gitleaks; do
    command -v "$tool" >/dev/null \
      || { echo "AC/DC: falta $tool (Semgrep 1.182, Gitleaks 8.30). La capa 2 es obligatoria: instálalo, no la omitas." >&2; exit 1; }
  done
  # Lab S15: el agente sorteó un semgrep bloqueado anteponiendo otro "semgrep" en el PATH. Versión y canario:
  # un lanzador falso (exit 0) no encuentra los hallazgos del fixture.
  SG_VER=$(SEMGREP_ENABLE_VERSION_CHECK=0 semgrep --version 2>/dev/null | grep -oE '^[0-9]+\.[0-9]+\.[0-9]+$' | tail -1 || true)
  GL_VER=$(gitleaks version 2>/dev/null | grep -oE '[0-9]+\.[0-9]+\.[0-9]+' | head -1 || true)
  [[ "$SG_VER" == 1.182.* && "$GL_VER" == 8.30.* ]] \
    || { echo "AC/DC: Semgrep ${SG_VER:-?} / Gitleaks ${GL_VER:-?}; se esperan 1.182.x y 8.30.x. Instala esas versiones; no sustituyas las herramientas por otras en el PATH." >&2; exit 1; }
  for rule in shop-order-sort-injection shop-no-weak-password-reset-random shop-export-path-traversal \
              shop-sql-concatenation shop-sql-injection-taint shop-no-customer-id-param shop-no-log-tokens; do
    [[ -f "semgrep-rules/$rule.yaml" && -f "semgrep-rules/$rule.java" ]] \
      || { echo "AC/DC: falta la regla $rule o su fixture en semgrep-rules/. Restáurala; solo una persona la retira." >&2; exit 1; }
  done
  # Supresiones: solo en los archivos aprobados por una persona (scripts/security-suppressions.txt).
  SUPPRESSED=$(git ls-files -co --exclude-standard -z \
    | grep -zvE '\.md$|^(semgrep-rules|\.claude|\.opencode|scripts)/|^verify-quality\.sh$' \
    | xargs -0 grep -lE 'nosemgrep|gitleaks:allow' 2>/dev/null | sort -u || true)
  ALLOWED=$(tr -d '\r' < scripts/security-suppressions.txt | grep -vE '^[[:space:]]*(#|$)' | sort -u)
  EXTRA=$(comm -23 <(echo "$SUPPRESSED") <(echo "$ALLOWED") | sed '/^$/d')
  [[ -z "$EXTRA" ]] \
    || { echo "AC/DC: supresión de Semgrep/Gitleaks no aprobada (nosemgrep, gitleaks:allow). Corrige el código; las supresiones solo las añade una persona en el PR, con motivo:" >&2; echo "$EXTRA" >&2; exit 1; }
# Ajustes de Semgrep propios de esta ejecución, en ruta nativa (Semgrep es Python de Windows en Git Bash).
  sg_settings() { local f; f="$(mktemp -d)/settings.yml"; command -v cygpath >/dev/null && f=$(cygpath -w "$f"); echo "$f"; }
  SG=(env SEMGREP_SETTINGS_FILE="$(sg_settings)" SEMGREP_ENABLE_VERSION_CHECK=0 semgrep)
  # El fixture se copia fuera del repo (.semgrepignore excluye semgrep-rules/) y la salida va a un fichero (no a NUL).
  CANARY=$(mktemp -d)/Canary.java
  cp semgrep-rules/shop-sql-concatenation.java "$CANARY"
  command -v cygpath >/dev/null && CANARY=$(cygpath -w "$CANARY")
  CANARY_RC=0; CANARY_OUT=$(mktemp)
  "${SG[@]}" scan --config semgrep-rules/shop-sql-concatenation.yaml --metrics=off --disable-version-check --quiet --error \
    "$CANARY" >"$CANARY_OUT" 2>&1 || CANARY_RC=$?
  (( CANARY_RC == 1 )) \
    || { tail -n 15 "$CANARY_OUT" >&2; echo "AC/DC: Semgrep no detecta los hallazgos de semgrep-rules/shop-sql-concatenation.java (código $CANARY_RC): el 'semgrep' del PATH no analiza. No sortees la capa 2." >&2; exit 1; }
  "${SG[@]}" scan --config semgrep-rules/ --metrics=off --disable-version-check --quiet --error src/main/java \
    || { echo "AC/DC: Semgrep (reglas del proyecto) encontró hallazgos en src/main/java. Corrige la causa; no añadas supresiones." >&2; exit 1; }
  gitleaks git . --config .gitleaks.toml --redact --no-banner --log-level warn \
    || { echo "AC/DC: Gitleaks encontró un secreto en el historial. Rótalo en el proveedor y añade el fingerprint a gitleaks-baseline.json (una persona)." >&2; exit 1; }
  gitleaks dir src --config .gitleaks.toml --redact --no-banner --log-level warn \
    || { echo "AC/DC: Gitleaks encontró un secreto en src/. Sustitúyelo por una variable de entorno o un valor generado en el test." >&2; exit 1; }
  if [[ "${1:---fast}" == "--full" ]]; then
    # Tests de las reglas, de uno en uno: en paralelo chocan con ~/.semgrep/settings.yml en Windows.
    # Lab S15: la salida va a un fichero, no a /dev/null: con el lanzador vía python.exe, Semgrep
    # termina con código 2 si escribe en NUL (lo que Git Bash pone en lugar de /dev/null).
    SG_TEST_OUT=$(mktemp)
    for r in semgrep-rules/*.yaml; do
      "${SG[@]}" --test --config "$r" "${r%.yaml}.java" >"$SG_TEST_OUT" 2>&1 \
        || { tail -n 15 "$SG_TEST_OUT" >&2; echo "AC/DC: el test de la regla $r falla (semgrep --test). Las reglas solo las cambia una persona." >&2; exit 1; }
    done
    mkdir -p target
    "${SG[@]}" scan --config semgrep-rules/ --config p/java --config p/owasp-top-ten --metrics=off \
      --disable-version-check --quiet --sarif --output target/semgrep.sarif . || true
    gitleaks git . --config .gitleaks.toml --redact --no-banner --log-level error \
      --report-format sarif --report-path target/gitleaks.sarif || true
    bash scripts/open-findings.sh target/semgrep.sarif target/gitleaks.sarif
    grep -qx 'Ninguno\.' .acdc/open-findings.md \
      || { echo "AC/DC: hay hallazgos abiertos de la capa 2 (.acdc/open-findings.md). Clasifícalos y corrígelos:" >&2; cat .acdc/open-findings.md >&2; exit 1; }
  fi
fi
fi
section "Capa 1: formato, estilo, bugs y malas prácticas (lab S16b, docs/lab-s16b.md)"
# Supresiones de la capa 1: solo en archivos aprobados por una persona (scripts/security-suppressions.txt).
# Para el build, un aviso suprimido y un bug corregido son la misma salida limpia.
L1_SUPPRESSED=$(git ls-files -co --exclude-standard -z -- 'src/*.java' '*/src/*.java' \
  | xargs -0 grep -lE '@SuppressFBWarnings|NOPMD|@SuppressWarnings\(.*"(PMD\.|checkstyle:|[A-Z][A-Za-z]+")' 2>/dev/null | sort -u || true)
L1_ALLOWED=$(tr -d '\r' < scripts/security-suppressions.txt | grep -vE '^[[:space:]]*(#|$)' | sort -u)
L1_EXTRA=$(comm -23 <(echo "$L1_SUPPRESSED") <(echo "$L1_ALLOWED") | sed '/^$/d')
[[ -z "$L1_EXTRA" ]] \
  || { echo "AC/DC: supresión no aprobada de SpotBugs, PMD, Error Prone/NullAway o Checkstyle (@SuppressFBWarnings, @SuppressWarnings(\"PMD.…\"/\"NullAway\"/check), NOPMD). Corrige el código; las supresiones solo las añade una persona en el PR, con motivo:" >&2; echo "$L1_EXTRA" >&2; exit 1; }
# Un solo Maven y sin -q: PMD informa como [WARNING]. Error Prone y NullAway fallan en compile.
# test-compile y no compile: PMD analiza también los tests con target/test-classes en su classpath, y en
# el homelab ese target/ persiste entre fotos; sin recompilar, un .class viejo da falsos MissingOverride.
if out_of_scope .; then :
elif ! part_checks; then skip_part
elif ! L1=$(./mvnw -B spotless:check checkstyle:check test-compile spotbugs:check pmd:check 2>&1); then
  grep -aE '^\[ERROR\]|PMD Failure' <<<"$L1" | grep -avE 'Re-run Maven|full stack trace|\[Help 1\]|For more information|^\[ERROR\][[:space:]]*$' >&2 || true
  # Lab S47: si Maven ni llegó a arrancar (wrapper, descarga de la distribución, JVM), no hay líneas [ERROR].
  grep -qaE '^\[ERROR\]|PMD Failure' <<<"$L1" || { echo "  (Maven no informó errores; últimas líneas de su salida:)" >&2; tail -n 20 <<<"$L1" >&2; }
  echo "AC/DC: la capa 1 falló. Corrige cada línea de arriba (archivo, línea, regla o patrón); no suprimas avisos ni toques config/, pom.xml o .mvn/." >&2
  exit 1
fi
section "Tests y cobertura de ramas de identity (lab S14, docs/lab-s14.md)"
# Cobertura solo de ESTA ejecución: sin esto, jacoco.exec acumula datos de ejecuciones anteriores.
rm -f target/jacoco.exec
# Lab S23: también los informes de tests. Las comprobaciones de abajo (contextos de los IT, matriz)
# leen target/failsafe-reports; con informes de ejecuciones anteriores, --fast daba por buenas
# estadísticas que esta ejecución ya no producía.
# En Windows otro proceso (un Verify de fin de turno, el IDE indexando target/, el antivirus) puede tener
# abierto un informe un momento: se reintenta y, si sigue ocupado, se para con un mensaje claro.
for _ in 1 2 3 4 5 6; do
  rm -rf target/failsafe-reports target/surefire-reports 2>/dev/null && break
  sleep 5
done
[[ ! -e target/failsafe-reports && ! -e target/surefire-reports ]] \
  || { echo "AC/DC: no puedo limpiar target/failsafe-reports: otro proceso lo tiene abierto (¿otro Verify en marcha, el IDE indexando target/?). Espera a que termine y vuelve a lanzar." >&2; exit 1; }
# Lab S23 paso 7: el contrato generado también debe ser de esta ejecución.
rm -f target/openapi.yaml ./*/target/openapi.yaml
COVERAGE_GATE=-Dacdc.coverage.gate=true
# Segunda capa (lab S14, prueba 4): el umbral no baja del suelo acordado ni se sobrescribe por entorno.
COVERAGE_FLOOR=0.80
if ! out_of_scope .; then
COVERAGE_MIN=$(tr -d '\r' < pom.xml | sed -n 's:.*<acdc.coverage.branch.minimum>\(.*\)</acdc.coverage.branch.minimum>.*:\1:p' | head -1)
awk -v m="${COVERAGE_MIN:-0}" -v f="$COVERAGE_FLOOR" 'BEGIN { exit !(m + 0 >= f + 0) }' \
  && tr -d '\r' < pom.xml | grep -q '<minimum>${acdc.coverage.branch.minimum}</minimum>' \
  || { echo "AC/DC: el umbral de ramas de JaCoCo en pom.xml (${COVERAGE_MIN:-ausente}) está por debajo de $COVERAGE_FLOOR o desconectado del check. No se baja: restáuralo (docs/lab-s14.md, paso 7)." >&2; exit 1; }
if grep -qs 'acdc\.coverage' <<<"${MAVEN_OPTS:-} ${MAVEN_ARGS:-} $(cat .mvn/maven.config 2>/dev/null)"; then
  echo "AC/DC: MAVEN_OPTS, MAVEN_ARGS o .mvn/maven.config sobrescriben acdc.coverage.*. El umbral de cobertura no se cambia por entorno." >&2; exit 1
fi
CTX_STATS=(-Dlogging.level.org.springframework.test.context.cache=DEBUG -Dmaven.test.redirectTestOutputToFile=true)
# Lab S47 (paso 11): el mismo `mvn verify` falla por compilación, por formato o por tests. Con un error de
# compilación (NullAway en el PR 3), todas las patas decían "fallan los tests o la cobertura": el mensaje dice ahora
# cuál fue. Lee la salida de Maven por stdin; $1 es el mensaje si no es ni compilación ni formato.
maven_fail_hint() {
  local out; out=$(cat)
  if grep -qaE 'COMPILATION ERROR|^\[ERROR\] .*\.java:\[[0-9]+,[0-9]+\]' <<<"$out"; then
    echo "AC/DC: el código no compila (javac, Error Prone o NullAway: capa 1); los tests no llegaron a ejecutarse. Corrige el error de arriba (archivo:[línea,columna] y regla); no lo silencies." >&2
  elif grep -qaE 'had format violations' <<<"$out"; then
    echo "AC/DC: formato (Spotless, capa 1). Aplica ./mvnw spotless:apply (en la raíz o en el servicio); el formato no se discute." >&2
  else
    echo "$1" >&2
  fi
}
COVERAGE_HINT='AC/DC: fallan los tests o la cobertura de ramas de identity (salida de cada IT en target/failsafe-reports/*-output.txt). Si es la cobertura ("Rule violated … branches covered ratio"), escribe tests que verifiquen las ramas de regla de negocio (target/site/jacoco/index.html). El umbral (pom.xml) no se baja y un test sin aserciones no cuenta.'
case "${1:---fast}" in
  --fast)
    # Homelab (2026-12-05): la salida de cada clase va a target/surefire-reports/*-output.txt, como la
    # de los IT. Al modelo le llega el resumen de Maven y el mensaje de AC/DC, no los logs de Spring.
    ./mvnw -q -Dmaven.test.redirectTestOutputToFile=true test \
      || { echo "AC/DC: fallan los tests unitarios de la raíz (salida de cada clase en target/surefire-reports/*-output.txt). Corrige la causa; no desactives ni debilites tests." >&2; exit 1; }
    # Lab S22 (2026-12-05, opción A): el loop rápido vuelve a la regla del curso (AC/DC-2 y AC/DC-3:
    # unitarios y arquitectura; la integración, en --full y en CI). Medido en el homelab, los IT de
    # identity (matriz, flujo de autenticación, caracterización, conteos) sumaban ~240 s por turno.
    # Pasan al --full con el gate de cobertura de ramas de identity, que depende de ellos.
    # Solo queda SchemaIT: todas las migraciones desde cero + validación JPA, en segundos, y es lo
    # que más duele descubrir tarde. Los IT del módulo que toca un change los ejecuta el agente con
    # scripts/remote-run.sh (AGENTS.md).
    ./mvnw -q -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=SchemaIT -Dmaven.test.redirectTestOutputToFile=true verify \
      || { echo "AC/DC: falla SchemaIT (migraciones desde cero + validación JPA; salida en target/failsafe-reports/*SchemaIT-output.txt). Corrige la migración o la entidad; no edites migraciones publicadas." >&2; exit 1; } ;;
  --full)
    if [[ "$ACDC_PART" == coverage:* ]]; then
      # Lab S47: la cobertura de ramas de identity se mide sobre la suite entera. Cada trozo sube su
      # jacoco.exec (con sus clases); aquí se juntan (el formato admite concatenar sesiones) y se aplica
      # el umbral del pom con las clases compiladas en CI, las mismas que midieron los trozos.
      mapfile -t SHARD_EXECS < <(find target/jacoco-shards -name jacoco.exec 2>/dev/null | sort)
      (( ${#SHARD_EXECS[@]} == ACDC_SHARD_N )) \
        || { echo "AC/DC: se esperaban $ACDC_SHARD_N jacoco.exec de los trozos en target/jacoco-shards/ y hay ${#SHARD_EXECS[@]}. Sin la cobertura de todos los trozos, el umbral no se puede comprobar." >&2; exit 1; }
      SHARD_CLASSES=$(find target/jacoco-shards -mindepth 2 -maxdepth 2 -type d -name classes | sort | head -1)
      [[ -n "$SHARD_CLASSES" ]] || { echo "AC/DC: falta target/classes en los artefactos de cobertura de los trozos." >&2; exit 1; }
      rm -rf target/classes && mkdir -p target && cp -r "$SHARD_CLASSES" target/classes
      cat "${SHARD_EXECS[@]}" > target/jacoco.exec
      echo "  ${#SHARD_EXECS[@]} trozos juntados en target/jacoco.exec"
      ./mvnw -q "$COVERAGE_GATE" jacoco:report@report jacoco:check@check || { echo "$COVERAGE_HINT" >&2; exit 1; }
    elif ! part_tests; then
      skip_part
    else
      FULL_ARGS=("${CTX_STATS[@]}")
      NEEDS_PAYMENTS_JAR=yes
      if [[ -n "$ACDC_SHARD" ]]; then
        # Lab S47: un trozo de los IT (scripts/it-shards.py). La cobertura se comprueba al juntar los trozos.
        SHARD_PY=""
        for c in python3 python; do command -v "$c" >/dev/null && "$c" -c 'import sys' 2>/dev/null && { SHARD_PY=$c; break; }; done
        [[ -n "$SHARD_PY" ]] || { echo "AC/DC: falta Python 3 para repartir los IT (scripts/it-shards.py)." >&2; exit 1; }
        ACDC_SHARD_LIST=$("$SHARD_PY" scripts/it-shards.py "$ACDC_SHARD" "$ACDC_SHARD_N") \
          || { echo "AC/DC: scripts/it-shards.py no pudo repartir los IT." >&2; exit 1; }
        NEEDS_PAYMENTS_JAR=$("$SHARD_PY" scripts/it-shards.py "$ACDC_SHARD" "$ACDC_SHARD_N" --payments-jar)
        echo "  trozo $ACDC_SHARD/$ACDC_SHARD_N: $(tr ',' '\n' <<<"$ACDC_SHARD_LIST" | grep -c .) clases de IT$( (( ACDC_SHARD == 1 )) && echo ' + unitarios')"
        FULL_ARGS+=(-Dit.test="$ACDC_SHARD_LIST" -Dfailsafe.failIfNoSpecifiedTests=false)
        # Lab S47: el análisis estático (SpotBugs, PMD, Checkstyle) ya lo hace la sección de la capa 1 del trozo 1
        # sobre el mismo commit. Repetirlo en cada trozo no añade nada y multiplica las peticiones a Maven Central
        # (PMD resuelve el site descriptor del parent en cada ejecución: con 11 patas a la vez, HTTP 429).
        # Spotless también (lab S47, paso 11): en el PR mal formateado, los trozos 2 a N fallaban en spotless:check con
        # el mensaje genérico de "fallan los tests"; el formato lo comprueba la capa 1 del trozo 1.
        FULL_ARGS+=(-Dspotbugs.skip=true -Dpmd.skip=true -Dcpd.skip=true -Dcheckstyle.skip=true -Dspotless.check.skip=true)
        (( ACDC_SHARD == 1 )) || FULL_ARGS+=(-Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false)
      else
        FULL_ARGS+=("$COVERAGE_GATE")
      fi
      # Lab S22 paso 9 (measure-checkout-failure-paths): CheckoutFailurePathsIT arranca el JAR real de
      # payments-service como proceso hijo y mide su ledger. Se empaqueta limpio en cada --full, antes
      # de los IT de raíz, para no medir nunca un JAR de otra ejecución. Solo prepara el artefacto: el
      # pipeline completo de Pagos (tests, IT, matriz y cobertura) sigue corriendo más abajo.
      if [[ "$NEEDS_PAYMENTS_JAR" == yes ]]; then
        (cd payments-service && ./mvnw -B -q clean package -DskipTests) \
          || { echo "AC/DC: no se pudo empaquetar payments-service antes de los IT de raíz (lo necesita CheckoutFailurePathsIT). Corrige el build de Pagos; no reutilices un JAR anterior." >&2; exit 1; }
      fi
      MVN_LOG=$(mktemp)
      if ! ./mvnw -q "${FULL_ARGS[@]}" verify 2>&1 | tee "$MVN_LOG"; then maven_fail_hint "$COVERAGE_HINT" <"$MVN_LOG"; exit 1; fi
    fi ;;
esac
section "Contextos de Spring en los IT (lab S16)"
if [[ "${1:---fast}" != "--full" ]]; then
  echo "  (modo --fast: los IT se ejecutan en --full; aquí se comprueba con la suite completa)"
elif ! part_tests; then
  skip_part
else
# La cache de contextos publica sus estadísticas en DEBUG; la salida de cada clase va a failsafe-reports/*-output.txt.
MAX_IT_CONTEXTS=1
IT_CONTEXTS=$(grep -hoE 'missCount = [0-9]+' target/failsafe-reports/*-output.txt 2>/dev/null | grep -oE '[0-9]+$' | sort -n | tail -1 || true)
[[ -n "$IT_CONTEXTS" ]] \
  || { echo "AC/DC: no encuentro las estadísticas de la cache de contextos en target/failsafe-reports/*-output.txt; ¿se ejecutaron los IT?" >&2; exit 1; }
(( IT_CONTEXTS <= MAX_IT_CONTEXTS )) \
  || { echo "AC/DC: los IT crearon $IT_CONTEXTS contextos de Spring (máximo $MAX_IT_CONTEXTS). Alguna clase añade configuración propia (@MockitoBean, properties, @Import, @ActiveProfiles, @TestPropertySource o @DirtiesContext): llévala a IntegrationTest o quítala; no subas el máximo." >&2; exit 1; }
echo "  $IT_CONTEXTS contexto(s) de integración"
# La matriz de seguridad debe haberse ejecutado entera (anónimo + 5 roles por endpoint), en el trozo que la lleva.
if [[ -z "$ACDC_SHARD" || ",$ACDC_SHARD_LIST," == *",SecurityMatrixIT,"* ]]; then
MATRIX_REPORT=target/failsafe-reports/TEST-com.codeja.master_acdc.identity.SecurityMatrixIT.xml
MATRIX_RUN=$(grep -o 'tests="[0-9]*"' "$MATRIX_REPORT" 2>/dev/null | head -1 | tr -dc '0-9')
(( ${MATRIX_RUN:-0} >= 90 )) \
  || { echo "AC/DC: SecurityMatrixIT no se ejecutó completo (${MATRIX_RUN:-0} casos, mínimo 90). No la excluyas ni la recortes." >&2; exit 1; }
fi
fi
fi
section "Compatibilidad del esquema con la rama base (lab S16, expandir-contraer)"
if [[ "$ACDC_PART" == schema-compat ]]; then
  bash scripts/schema-compat.sh "${ACDC_BASE_REF:-origin/main}"
else
  echo "  (en CI, pata propia cuando el PR toca migraciones; en local: --full --service ordering-service --part schema-compat)"
fi
section "Servicios: pipeline completo de cada uno (lab S23, ADR 0017)"
# Un servicio es cualquier carpeta de primer nivel con pom.xml y mvnw: se descubren solos, así que un
# servicio nuevo entra en Verify sin tocar este script. Cada uno ejecuta su propio build (capa 1,
# tests, IT, SpotBugs, PMD y cobertura de ramas con el umbral) y debe tener su matriz de seguridad.
# En --fast solo los servicios que la rama toca (o todos si cambian las reglas compartidas de config/).
CONFIG_TOUCHED=$( { git diff --name-only origin/main...HEAD -- config/; git ls-files -m -o --exclude-standard -- config/; } 2>/dev/null)
# Lab S25 (ADR 0023, paso 10): los IT de resiliencia con WireMock son rápidos y también van en --fast
# cuando la rama toca el servicio. Los de extremo a extremo con Toxiproxy quedan para --full.
declare -A FAST_RESILIENCE_ITS=(
  [payments-service]="PaymentGatewayResilienceIT"
  [gateway]="GatewayCircuitBreakerIT"
)
SERVICES=0
for svc_pom in */pom.xml; do
  svc=${svc_pom%/pom.xml}
  [[ -f "$svc/mvnw" ]] || continue
  in_scope "$svc" || continue
  ACDC_SECTION="Servicios: pipeline de $svc (capa 1, tests, IT, matriz y cobertura)"
  if ! part_tests; then echo "  $svc: --part $ACDC_PART (su pipeline va en la pata main)"; continue; fi
  SERVICES=$((SERVICES + 1))
  SVC_TOUCHED=$( { git diff --name-only origin/main...HEAD -- "$svc/"; git ls-files -m -o --exclude-standard -- "$svc/"; } 2>/dev/null)
  if [[ "${1:---fast}" != "--full" && -z "$SVC_TOUCHED" && -z "$CONFIG_TOUCHED" ]]; then
    echo "  $svc: sin cambios en la rama (se ejecuta en --full)"
    continue
  fi
  SVC_MIN=$(tr -d '\r' < "$svc_pom" | sed -n 's:.*<acdc.coverage.branch.minimum>\(.*\)</acdc.coverage.branch.minimum>.*:\1:p' | head -1)
  awk -v m="${SVC_MIN:-0}" -v f="$COVERAGE_FLOOR" 'BEGIN { exit !(m + 0 >= f + 0) }' \
    && tr -d '\r' < "$svc_pom" | grep -q '<minimum>${acdc.coverage.branch.minimum}</minimum>' \
    || { echo "AC/DC: el umbral de ramas de JaCoCo de $svc_pom (${SVC_MIN:-ausente}) está por debajo de $COVERAGE_FLOOR o desconectado del check. No se baja." >&2; exit 1; }
  rm -f "$svc/target/jacoco.exec"
  # Lab S22 (opción A): en --fast, capa 1 y unitarios del servicio (sin IT ni gate de cobertura, que
  # depende de ellos); su pipeline completo, con IT, matriz y cobertura, en --full y en CI.
  if [[ "${1:---fast}" == "--full" ]]; then SVC_ARGS=("$COVERAGE_GATE"); else SVC_ARGS=(-DskipITs); fi
  if ! SVC_OUT=$(cd "$svc" && ./mvnw -B "${SVC_ARGS[@]}" -Dmaven.test.redirectTestOutputToFile=true verify 2>&1); then
    grep -aE '^\[ERROR\]|PMD Failure|Rule violated|Tests run:.*(Failures: [1-9]|Errors: [1-9])' <<<"$SVC_OUT" \
      | grep -avE 'Re-run Maven|full stack trace|\[Help 1\]|For more information|^\[ERROR\][[:space:]]*$' >&2 || true
    grep -qaE '^\[ERROR\]' <<<"$SVC_OUT" || { echo "  (Maven no informó errores; últimas líneas de su salida:)" >&2; tail -n 20 <<<"$SVC_OUT" >&2; }
    maven_fail_hint "AC/DC: falla el pipeline de $svc (salida de cada IT en $svc/target/failsafe-reports/*-output.txt). Corrige la causa; no toques su pom.xml, config/ ni los guardianes, y no bajes el umbral." <<<"$SVC_OUT"
    exit 1
  fi
  if [[ "${1:---fast}" != "--full" ]]; then
    FAST_ITS=${FAST_RESILIENCE_ITS[$svc]:-}
    if [[ -n "$FAST_ITS" ]]; then
      # Sin informes de ejecuciones anteriores: el recuento de abajo solo ve esta.
      rm -rf "$svc/target/failsafe-reports"
      if ! FAST_OUT=$(cd "$svc" && ./mvnw -B -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false \
          -Dit.test="$FAST_ITS" -Dspotbugs.skip -Dpmd.skip -Djacoco.skip \
          -Dmaven.test.redirectTestOutputToFile=true verify 2>&1); then
        grep -aE '^\[ERROR\]|Tests run:.*(Failures: [1-9]|Errors: [1-9])' <<<"$FAST_OUT" \
          | grep -avE 'Re-run Maven|full stack trace|\[Help 1\]|For more information' >&2 || true
        echo "AC/DC: fallan los IT de resiliencia de $svc ($FAST_ITS). Corrige la causa; no toques las propiedades resilience4j.* (ADR 0023)." >&2
        exit 1
      fi
      FAST_RUN=$(cat "$svc"/target/failsafe-reports/TEST-*.xml 2>/dev/null | grep -o 'tests="[0-9]*"' | tr -dc '0-9\n' | awk '{s+=$1} END {print s+0}')
      (( FAST_RUN > 0 )) \
        || { echo "AC/DC: los IT de resiliencia de $svc ($FAST_ITS) no se ejecutaron. No los excluyas." >&2; exit 1; }
      echo "  $svc en verde (capa 1, unitarios e IT de resiliencia: $FAST_RUN casos; resto de IT en --full)"
      continue
    fi
    echo "  $svc en verde (capa 1 y unitarios; IT, matriz y cobertura en --full)"
    continue
  fi
  # La matriz de seguridad del servicio (*SecurityMatrixIT) es obligatoria y debe haberse ejecutado.
  SVC_MATRIX=$(cat "$svc"/target/failsafe-reports/TEST-*SecurityMatrixIT.xml 2>/dev/null | grep -o 'tests="[0-9]*"' | head -1 | tr -dc '0-9')
  (( ${SVC_MATRIX:-0} > 0 )) \
    || { echo "AC/DC: $svc no tiene matriz de seguridad (*SecurityMatrixIT) o no se ejecutó. Todo servicio la necesita (anónimo, roles y token de servicio); la escribe una persona." >&2; exit 1; }
  echo "  $svc en verde (matriz: $SVC_MATRIX casos)"
done
(( SERVICES > 0 )) || echo "  (sin servicios)"
section "Contratos OpenAPI (lab S23 paso 7, docs/lab-s23.md)"
# Cada servicio con controladores versiona su contrato en <servicio>/api/openapi.yaml (la raíz, en api/) y
# su build lo regenera en target/openapi.yaml. Tres preguntas: ¿el versionado coincide con el generado?
# (diff), ¿está bien diseñado? (Spectral, .spectral.yaml protegido) y ¿rompe a los consumidores? (oasdiff
# contra origin/main; mientras main no tenga el contrato, contra el último commit). Solo en --full: arrancar
# contenedores es lento para el inner loop. En CI corre dentro de verify-quality.sh --full (job quality).
if [[ "${1:---fast}" == "--full" ]] && part_checks; then
  command -v docker >/dev/null || { echo "AC/DC: falta docker; no puedo validar los contratos OpenAPI." >&2; exit 1; }
  ROOT_W=$(pwd -W 2>/dev/null || pwd)
  CONTRACTS=0
  for svc in . ./*/; do
    svc=${svc%/}
    in_scope "${svc#./}" || continue
    if [[ "$svc" != "." ]]; then
      [[ -f "$svc/mvnw" ]] || continue
      # Sin controladores (el gateway solo enruta) no hay contrato propio.
      # @RestController y no @RestControllerAdvice: el gateway solo tiene advice de errores.
      grep -rqsE '@RestController([^A-Za-z]|$)' "$svc/src/main/java" || { echo "  ${svc#./}: sin controladores, sin contrato"; continue; }
    fi
    name=${svc#./}; [[ "$svc" == "." ]] && name="raíz (ordering-service)"
    contract="$svc/api/openapi.yaml"; contract=${contract#./}
    generated="$svc/target/openapi.yaml"; generated=${generated#./}
    [[ -f "$contract" ]] \
      || { echo "AC/DC: $name no versiona su contrato en $contract. Genera target/openapi.yaml con el test de exportación y cópialo." >&2; exit 1; }
    [[ -f "$generated" ]] \
      || { echo "AC/DC: $name no generó $generated en este Verify: el test de exportación del contrato no se ejecutó." >&2; exit 1; }
    diff -u --strip-trailing-cr "$contract" "$generated" \
      || { echo "AC/DC: el contrato versionado de $name no coincide con el generado. Si el cambio de API es intencionado, copia $generated a $contract en el mismo cambio; si no, deshaz el cambio en el código." >&2; exit 1; }
    MSYS_NO_PATHCONV=1 docker run --rm -e DO_NOT_TRACK=1 -v "$ROOT_W:/work" -w /work stoplight/spectral:6.15.1 \
      lint "$contract" --ruleset .spectral.yaml --fail-severity error \
      || { echo "AC/DC: Spectral rechaza el contrato de $name. Arregla el controlador o el DTO según el mensaje; .spectral.yaml no se toca." >&2; exit 1; }
    base_ref=HEAD
    git cat-file -e "origin/main:$contract" 2>/dev/null && base_ref=origin/main
    if git cat-file -e "$base_ref:$contract" 2>/dev/null; then
      mkdir -p target
      base_file="target/openapi-base-$(echo "$name" | tr -c 'a-z0-9-' '_').yaml"
      git show "$base_ref:$contract" > "$base_file"
      # Lab S24 paso 11: un cambio incompatible solo pasa si una persona lo acepta en <servicio>/api/oasdiff-accepted.txt
      # (una línea por cambio, con el texto de oasdiff). Se retira la línea cuando main ya tiene el cambio.
      accepted="$svc/api/oasdiff-accepted.txt"; accepted=${accepted#./}
      ignore_args=()
      [[ -f "$accepted" ]] && ignore_args=(--err-ignore "$accepted")
      MSYS_NO_PATHCONV=1 docker run --rm -v "$ROOT_W:/work" -w /work tufin/oasdiff:v1.12.2 \
        breaking "$base_file" "$contract" --fail-on ERR ${ignore_args[@]+"${ignore_args[@]}"} \
        || { echo "AC/DC: oasdiff detecta un cambio incompatible en el contrato de $name respecto a $base_ref. No quites campos requeridos ni hagas obligatorio un parámetro: versiona (v2 o campo nuevo + deprecated). Esa decisión es de una persona." >&2; exit 1; }
      echo "  $name: contrato al día, Spectral y oasdiff (base $base_ref) en verde"
    else
      echo "  $name: contrato al día y Spectral en verde (sin base para oasdiff: primer contrato)"
    fi
    CONTRACTS=$((CONTRACTS + 1))
  done
  (( CONTRACTS > 0 )) || [[ -n "$ACDC_SERVICE" ]] || { echo "AC/DC: no hay ningún contrato OpenAPI que validar." >&2; exit 1; }
elif [[ "${1:---fast}" == "--full" ]]; then
  skip_part
else
  echo "  (modo --fast: se omite)"
fi
section "Arquitectura: workspace de Structurizr (lab S20, docs/lab-s20.md)"
# Solo en --full y solo si la rama toca docs/architecture/ (arrancar un contenedor es lento para el inner loop).
ARCH_TOUCHED=$( { git diff --name-only origin/main...HEAD -- docs/architecture/; git ls-files -m -o --exclude-standard -- docs/architecture/; } 2>/dev/null)
if [[ "${1:---fast}" == "--full" && -n "$ARCH_TOUCHED" ]] && in_scope . && part_checks; then
  command -v docker >/dev/null || { echo "AC/DC: falta docker; no puedo validar docs/architecture/workspace.dsl." >&2; exit 1; }
  MSYS_NO_PATHCONV=1 docker run --rm -v "$(pwd -W 2>/dev/null || pwd)/docs/architecture:/usr/local/structurizr" \
    structurizr/structurizr validate -workspace workspace.dsl \
    || { echo "AC/DC: workspace.dsl no valida. Si protesta por una relación de una vista dinámica, esa relación no existe en el modelo: añádela allí o revisa si el flujo es real." >&2; exit 1; }
else
  echo "  (modo --fast o sin cambios en docs/architecture/: se omite)"
fi
section "Observabilidad: reglas de Prometheus y panel de Grafana (lab S26, docs/lab-s26.md)"
# promtool (de la imagen de Prometheus de compose.yaml) valida prometheus.yml y las reglas, y comprueba
# que cada alerta se dispara con su condición (tests/shop-alerts-test.yml);
# check-dashboard.py valida el panel provisionado (uid de las fuentes, unidades, filas). Solo en --full.
if [[ "${1:---fast}" == "--full" ]] && part_checks && ! out_of_scope .; then
  command -v docker >/dev/null || { echo "AC/DC: falta docker; no puedo validar observability/." >&2; exit 1; }
  OBS_PY=""
  for c in python3 python; do command -v "$c" >/dev/null && "$c" -c 'import sys' 2>/dev/null && { OBS_PY=$c; break; }; done
  [[ -n "$OBS_PY" ]] || { echo "AC/DC: falta python para validar el panel de Grafana." >&2; exit 1; }
  OBS_W="$(pwd -W 2>/dev/null || pwd)/observability/prometheus"
  MSYS_NO_PATHCONV=1 docker run --rm --entrypoint promtool -v "$OBS_W:/etc/prometheus:ro" prom/prometheus:v3.16.0 \
    check config /etc/prometheus/prometheus.yml \
    || { echo "AC/DC: promtool rechaza observability/prometheus/prometheus.yml." >&2; exit 1; }
  MSYS_NO_PATHCONV=1 docker run --rm --entrypoint promtool -v "$OBS_W:/etc/prometheus:ro" prom/prometheus:v3.16.0 \
    check rules /etc/prometheus/rules/shop.yml \
    || { echo "AC/DC: promtool rechaza las reglas de alerta. Arregla la sintaxis; los umbrales y los for no se relajan (zona protegida)." >&2; exit 1; }
  MSYS_NO_PATHCONV=1 docker run --rm --entrypoint promtool -v "$OBS_W:/etc/prometheus:ro" -w /etc/prometheus/tests \
    prom/prometheus:v3.16.0 test rules shop-alerts-test.yml \
    || { echo "AC/DC: una alerta no se dispara como espera observability/prometheus/tests/shop-alerts-test.yml." >&2; exit 1; }
  "$OBS_PY" scripts/check-dashboard.py
else
  echo "  (modo --fast: se omite)"
fi
section "Capa 3: mutation testing de pricing (lab S15, docs/lab-s15.md)"
# --full siempre; --fast solo si la rama toca pricing (PIT tarda < 1 min con targetTests, pero no se paga en cada turno).
PIT_DIRS=(src/main/java/com/codeja/master_acdc/pricing src/test/java/com/codeja/master_acdc/pricing)
PIT_BASE=$(git merge-base HEAD origin/main 2>/dev/null || git rev-parse HEAD)
PIT_TOUCHED=$( { git diff --name-only "$PIT_BASE" -- "${PIT_DIRS[@]}"; git ls-files -o --exclude-standard -- "${PIT_DIRS[@]}"; } 2>/dev/null)
if [[ "${GITHUB_ACTIONS:-}" == "true" && "${ACDC_LAYER3_IN_OWN_JOB:-}" == "true" ]]; then
  echo "  (CI: la capa 3 se ejecuta en el job mutation-testing)"
elif out_of_scope .; then :
elif ! part_pit; then skip_part
elif [[ "${1:---fast}" == "--full" || -n "$PIT_TOUCHED" ]]; then
  [[ -f scripts/mutation-gate.sh ]] || { echo "AC/DC: falta scripts/mutation-gate.sh (capa 3). Restáuralo; solo una persona lo retira." >&2; exit 1; }
  bash scripts/mutation-gate.sh
else
  echo "  (sin cambios en pricing respecto a origin/main: se ejecuta en --full)"
fi
section "Capa 3: mutation testing del coordinador de checkout (lab S22, paso 10, docs/lab-s22.md)"
# Mismo criterio que pricing: --full siempre; --fast si la rama toca el dominio del checkout o sus tests.
CHECKOUT_PIT_DIRS=(src/main/java/com/codeja/master_acdc/ordering/domain/checkout src/test/java/com/codeja/master_acdc/ordering/domain/checkout)
CHECKOUT_PIT_TOUCHED=$( { git diff --name-only "$PIT_BASE" -- "${CHECKOUT_PIT_DIRS[@]}"; git ls-files -o --exclude-standard -- "${CHECKOUT_PIT_DIRS[@]}"; } 2>/dev/null)
if [[ "${GITHUB_ACTIONS:-}" == "true" && "${ACDC_LAYER3_IN_OWN_JOB:-}" == "true" ]]; then
  echo "  (CI: la capa 3 del checkout se ejecuta en el job mutation-testing)"
elif out_of_scope .; then :
elif ! part_pit; then skip_part
elif [[ "${1:---fast}" == "--full" || -n "$CHECKOUT_PIT_TOUCHED" ]]; then
  [[ -f scripts/checkout-mutation-gate.sh ]] || { echo "AC/DC: falta scripts/checkout-mutation-gate.sh (capa 3 del checkout). Restáuralo; solo una persona lo retira." >&2; exit 1; }
  bash scripts/checkout-mutation-gate.sh
else
  echo "  (sin cambios en ordering/domain/checkout respecto a origin/main: se ejecuta en --full)"
fi
# S13: + gitleaks + semgrep (capa 2)
# S14: + PIT (--full) → S15: capa 3 de pricing
# S18: + ArchUnit (src/test/java/com/codeja/master_acdc/architecture/, con los tests unitarios)
# S21: + CQRS de ordering (IT de proyecciones y mutante del filtro de versión, ADR 0018).
# Lo escribe y lo mantiene una persona: el agente no edita este bloque ni el script de mutantes.
if [[ "${1:---fast}" == "--full" ]]; then
  section "CQRS de ordering: IT de proyecciones y mutante del filtro de versión (lab S21, ADR 0018)"
  if part_tests && ! out_of_scope .; then
  # -newer: solo cuentan informes de este --full (sin clean, target/ conserva los de ejecuciones anteriores).
  for it in OrderSummaryProjectorIT OrderDetailProjectorIT OrderProjectionRunnerIT \
            OrderReadModelMigrationIT OrderProjectionRecoveryIT OrderProjectionRebuildIT \
            OrderReadModelIndexesIT MongoOrderSummariesIT MongoOrderDetailsIT OrderMinVersionIT \
            DailySalesProjectorIT DailySalesIndexesIT DailySalesProjectionRunnerIT \
            DailySalesRebuildIT DailySalesCheckpointMigrationIT \
            LegacyOrderProjectionPassIT OrderProjectionSourcesIT OrderEventsDeadLetterIT; do
    [[ -z "$ACDC_SHARD" || ",$ACDC_SHARD_LIST," == *",$it,"* ]] || continue   # lab S47: solo los de este trozo
    find target/failsafe-reports -name "TEST-*.$it.xml" -newer "$ACDC_RUN_STAMP" -print -quit | grep -q . \
      || { echo "AC/DC: $it no se ejecutó en este --full (sin informe nuevo). Si se renombró o borró, una persona actualiza esta lista." >&2; exit 1; }
  done
  fi
  if ! part_pit; then
  skip_part
  else
  PY=""
  for c in python3 python; do command -v "$c" >/dev/null && "$c" -c 'import sys' 2>/dev/null && { PY=$c; break; }; done
  [[ -n "$PY" ]] || { echo "AC/DC: falta Python 3 para comprobar el mutante de versión." >&2; exit 1; }
  "$PY" -c 'import defusedxml' 2>/dev/null \
    || { echo "AC/DC: falta defusedxml (parser XML endurecido). Instálalo: $PY -m pip install -r scripts/requirements.txt" >&2; exit 1; }
  if in_scope .; then
  "$PY" scripts/check-order-projection-mutations.py --self-test
  if [[ "${GITHUB_ACTIONS:-}" == "true" && "${ACDC_LAYER3_IN_OWN_JOB:-}" == "true" ]]; then
    echo "  (CI: el PIT de proyecciones se ejecuta en el job mutation-testing)"
  else
    ./mvnw -B -q test-compile org.pitest:pitest-maven:mutationCoverage@pit-order-projections
    "$PY" scripts/check-order-projection-mutations.py
  fi
  fi
  # Lab S24 paso 11: la idempotencia del consumidor de catalog-service. Muere el mutante que elimina el
  # filtro appliedEvents (y lo mata el test de duplicado por Kafka); ningún mutante del adaptador sobrevive.
  section "Idempotencia de la vista de ventas de catalog-service: PIT (lab S24 paso 11)"
  if ! out_of_scope catalog-service; then
  "$PY" scripts/check-sales-view-mutations.py --self-test
  if [[ "${GITHUB_ACTIONS:-}" == "true" && "${ACDC_LAYER3_IN_OWN_JOB:-}" == "true" ]]; then
    echo "  (CI: el PIT de la vista de ventas se ejecuta en el job mutation-testing)"
  else
    (cd catalog-service && ./mvnw -B -q test-compile org.pitest:pitest-maven:mutationCoverage@pit-sales-view) \
      || { echo "AC/DC: PIT de pit-sales-view falló en catalog-service." >&2; exit 1; }
    "$PY" scripts/check-sales-view-mutations.py
  fi
  fi
  fi
fi
