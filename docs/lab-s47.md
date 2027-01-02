# Lab S47 — Outer loop con GitHub Actions

Registro del laboratorio "un PR que no se puede fusionar si algo falla" (sección 47). Workflow:
`.github/workflows/acdc.yml`; herramientas del runner: `.github/scripts/install-tools.sh`.

## Diseño

- CI ejecuta `./verify-quality.sh --full --service <servicio>`, el mismo script que el inner loop. Sin
  `--service` el script lo ejecuta todo, como siempre; con él, las comprobaciones compartidas (specs,
  guardianes, migraciones publicadas, contratos de eventos, capa 2) más las del servicio. `--pre-push` es
  alias de `--fast`.
- Cuatro patas: `ordering-service` (la raíz del repo), `catalog-service`, `payments-service` y `gateway`.
- Detección de cambios con `dorny/paths-filter` (fijado por SHA). Los ficheros compartidos (`&shared`)
  están en todos los filtros. Dependencias cruzadas en el filtro de ordering: `payments-service/**`
  (`CheckoutFailurePathsIT` arranca su JAR real) y `catalog-service/src/test/resources/events/**`
  (`CheckoutProgress*ContractTest` lee sus copias de los ejemplos).

## Desviaciones del enunciado

- **Aprobaciones: 0.** El repositorio es personal y GODSCAR1 es su único usuario: GitHub no permite
  aprobar el PR propio, así que con una aprobación obligatoria y sin bypass main no aceptaría ningún
  merge. El ruleset exige PR y checks, sin excepciones para administradores; la revisión la hace la
  persona antes de fusionar.
- **Merge queue: no disponible** en repositorios personales. Se usa *Require branches to be up to date
  before merging* (paso 7).
- **CodeRabbit sin revisión automática.** Su plan gratuito para open source no revisa solo los repositorios
  públicos con menos de 10 estrellas ("manual review required for this OSS repository"). Cada PR se revisa
  marcando *Trigger review* o con `@coderabbitai review`. `auto_review` queda configurado como pide el lab, y el
  agente del paso 10 reacciona igual a los comentarios.
- **CODEOWNERS sin aprobación obligatoria.** Con un único usuario, exigir la revisión de CODEOWNERS en el ruleset
  bloquearía todos los merges (GitHub no deja aprobar el PR propio). CODEOWNERS documenta quién responde de cada
  parte del loop; la barrera efectiva para un agente es la zona protegida (hook, plugin y `AGENT_FORBIDDEN`) y una app
  sin permiso de workflows.

## Paso 1 — Línea base

| Ejecución | Tiempo |
|---|---|
| `verify (catalog-service)`, una sola pata, sin caches (PR #49, primer commit) | 7 min 59 s |

## Paso 2 — Detección de cambios

Las cuatro patas en el PR #49 (cambia `verify-quality.sh`, compartido): changes 7 s, gateway 2 min,
payments-service 5 min, catalog-service 8 min, ordering-service 35 min. El PR tarda lo que la pata de
ordering.

| PR de prueba | Esperado | Resultado |
|---|---|---|
| Solo `catalog-service/` | Solo `verify (catalog-service)` | ✓ (9 min) |
| Solo `verify-quality.sh` | Las cuatro patas | ✓ |
| Solo `README.md` (#52) | `changes` en verde, `verify` *skipped* | ✓ |

Con la matrix vacía, el job saltado se muestra como `verify (${{ matrix.service }})`: su nombre no es
estable, de ahí que el check obligatorio sea el job resumen `acdc-verify` (paso 6).

## Paso 3 — Herramientas y caches

- `install-tools.sh` instala Semgrep 1.182.0, Gitleaks 8.30.0 (con SHA-256), OpenSpec 1.14.3 y defusedxml, y
  descarga la distribución de Maven de `./mvnw` con hasta 4 intentos. Spectral y oasdiff no se instalan:
  `verify-quality.sh` los ejecuta con imágenes de Docker fijadas.
- **Cache de dependencias:** `setup-java` con `cache: maven` y `cache-dependency-path` por servicio
  (`pom.xml` en la raíz, `<servicio>/pom.xml` en el resto).
- **Cache de la distribución de Maven:** `actions/cache` sobre `~/.m2/wrapper`, con clave del hash de los
  `maven-wrapper.properties` (los cuatro usan Maven 3.10.0). `setup-java` solo guarda `~/.m2/repository`.
- **Historial de PIT: descartado.** En PIT 1.30.2 el análisis incremental ya no está en el núcleo libre:
  `historyInputFile`/`historyOutputFile` fallan con *History has been enabled but no history plugin has been
  installed/activated*, y el plugin de historial es el comercial de Arcmutate. Se retiraron la
  configuración del pom y el paso de cache. El PIT de pricing tarda menos de un minuto: no compensa.
  Alternativa descartada: bajar a PIT 1.22.0 (las posteriores sacan el historial del núcleo). Obligaría a comprobar
  que su ASM lee el bytecode de Java 25, a volver a medir los umbrales de la capa 3 y a reclasificar los
  supervivientes aceptados, y dejaría una herramienta fijada a una versión vieja contra Dependabot.

### Hallazgos

- **La descarga de Maven falla a veces en los runners.** `mvnw` (tipo `only-script`) descarga Maven 3.10.0 de
  `repo.maven.apache.org` en cada runner nuevo y a veces recibe un rechazo (`wget: Failed to fetch`). El script
  solo mostraba líneas `[ERROR]` de Maven y el fallo salía mudo en la capa 1. Arreglos: cache de
  `~/.m2/wrapper`, descarga con reintentos en `install-tools.sh` (falla al preparar el runner, no en una capa)
  y `verify-quality.sh` imprime las últimas líneas de la salida cuando Maven no informa ningún `[ERROR]`.
- **Test intermitente: `CheckoutProgressRebuildIT`** (PR #54). Falló en 2 de 3 ejecuciones de la pata de ordering
  (`assertThat(committed).isNotNull()`): `seedPlaced()` no publica en Kafka y, según lo que hubiera consumido la
  suite antes, el grupo `order-detail-projector` no tenía offset confirmado en la partición 0. El test ahora
  publica un evento propio en esa partición y espera a que el grupo lo confirme (arreglo de OpenCode, revisado).
  Las 10 ejecuciones del homelab fueron de la clase aislada, sin reproducir antes el rojo: lo confirmó CI con la
  suite completa (ordering en verde, 38 min). Para la próxima: primero reproducir el fallo, después arreglarlo.
  Con `acdc-verify` obligatorio, un test intermitente bloquea merges al azar y enseña a pulsar *Re-run* sin mirar.

### Medida

Tiempo por pata (la variación entre runners es de 2–3 min en ordering: diferencias menores no significan nada).

| Pata | Línea base (#49) | Caches vacías | Dependencias restauradas | A: ordering sin cache | B: todas las caches |
|---|---|---|---|---|---|
| gateway | 2 min | 2 min 44 s | 2 min 23 s | 2 min 52 s | ≈ 2 min |
| payments-service | 5 min | 5 min 00 s | 5 min 25 s | 4 min 47 s | ≈ 4 min |
| catalog-service | 8 min | 9 min 06 s | 8 min 47 s | 9 min 20 s | ≈ 8 min |
| ordering-service | 35 min | ✗ (IT intermitente) | ✗ (IT intermitente) | 35 min 42 s | ≈ 36 min |

(B con los tiempos redondeados de la página del PR.) **Conclusión:** las caches no cambian el tiempo de forma
apreciable; la diferencia queda dentro del ruido entre runners. Lo que sí aportan es robustez: con la distribución
de Maven en cache, la pata ya no depende de que `repo.maven.apache.org` responda en cada ejecución. El tiempo del PR
lo marca la pata de ordering (IT con Testcontainers), que solo bajaría repartiendo sus IT entre varios runners
(shards) o reduciendo contextos y contenedores, no con caches.

Las caches ahorran la descarga de dependencias (segundos en un runner de GitHub); el tiempo de cada pata se va
en compilar, en los tests y en arrancar Testcontainers, que ninguna cache toca.

### Cache de Docker (paso 5, medida al cerrar el lab)

`docker/build-push-action` con `cache-from`/`cache-to: type=gha` y un `scope` por servicio. Duración del job
`image (<servicio>)` completo (descarga del jar, buildx, construcción y, en main, `docker push`):

| Servicio | Cache vacía (#57, 23-dic) | Segunda ejecución (#58) | Con cache (24-dic, varias ejecuciones) |
|---|---|---|---|
| catalog-service | 87 s | 53 s | 29–32 s |
| payments-service | 63 s | 59 s | 28–47 s |
| gateway | 60 s | 61 s | 40–47 s |
| ordering-service | 63 s | 84 s | 29–80 s (mediana ≈ 50 s) |

**Conclusión:** la cache ahorra entre 15 y 55 s por imagen, sobre todo en catalog, porque se salta la capa
`apt-get install curl` y la extracción de las capas que no cambian. Las capas del jar cambian en cada commit y no se
aprovechan. En ordering el ruido del runner, la descarga del artefacto y el `push` en main tapan el ahorro. Como en
Maven, la imagen no marca el tiempo del PR: corre en paralelo con la cobertura, después de las patas de `verify`.

## Paso 4 — Informes

- `verify-quality.sh` escribe en `$GITHUB_STEP_SUMMARY`, desde un `trap` en `EXIT`, si la pata pasó o qué sección
  falló (los encabezados `▶` pasan por `section`, que recuerda la sección en curso), con `.acdc/open-findings.md`
  o `.acdc/pit-survivors.md` debajo si falla la capa 2 o la 3, y una tabla con el tiempo de cada sección. En local
  no escribe nada (no existe la variable).
- Artefactos por pata: `reports-*` (JaCoCo, PIT, surefire, failsafe y `.acdc/`, con `if: always()`) y `jar-*`
  (el jar verificado, para la imagen del paso 5). SARIF de Semgrep y Gitleaks a Code Scanning con categoría por
  servicio. Como la capa 2 analiza todo el repositorio, un mismo hallazgo aparecería en cada categoría.
- Los tres avisos de Semgrep que quedaron abiertos (Actuator en el puerto de gestión, falso positivo aprobado en
  el S26) venían del job antiguo `security-layer-2`, con categoría `semgrep`: se cierran a mano como falso positivo.

## Paso 5 — Imagen

- Dockerfile por capas en los cuatro servicios (`java -Djarmode=tools … extract --layers`): no compila, copia el jar
  verificado; dependencias abajo y código arriba; usuario 10001; `-XX:MaxRAMPercentage=75`; se mantiene `curl`
  porque lo usan los healthchecks de `compose.yaml`.
- Job `image` por servicio: descarga `jar-<servicio>`, `docker/build-push-action` con `load: true`, `push: false` y
  cache `type=gha`; `metadata-action` con `type=sha,format=long` (más `pr-N` en PR) y labels OCI. El nombre de la
  imagen se pasa a minúsculas en un paso (`GITHUB_REPOSITORY,,`): GHCR no admite mayúsculas y ninguna expresión de
  Actions las convierte. Hueco para Trivy (Sección 48) entre construir y publicar. Publica con `docker push` **solo en
  `push` a main**, no en `merge_group` (sería código que quizá no llegue a main). `packages: write` solo en este job.
- En los PR se construyen las cuatro imágenes sin publicar nada (#57).
- Publicación comprobada tras el merge del #58: los cuatro paquetes en GHCR con la etiqueta
  `sha-2d46fdc9740cb36984f218b0d9840ce4d377fde8` (el commit de merge del #58), y
  `docker buildx imagetools inspect … --format '{{ json .Image.Config.Labels }}'` sobre catalog-service devuelve
  `org.opencontainers.image.revision` con ese mismo SHA y `source` apuntando al repo. De la imagen se llega al commit,
  y del commit al PR y a sus checks. Pendiente para la Sección 48: `description` y `licenses` salen vacías
  (`metadata-action` las toma del repo, que no tiene descripción ni licencia).

## Paso 6 — `acdc-verify`

- Job resumen con nombre fijo, `if: always()` y `needs: [changes, verify, coverage, image]`: pasa con `success` o
  `skipped`, falla con `failure` o `cancelled`.
- Jobs separados reintegrados en el script: `spec-guard` (sección Specs, también en local y en `--fast`) y
  `schema-compat` (`scripts/schema-compat.sh`, `--part schema-compat`), con una pata propia solo en los PR que tocan
  `src/main/resources/db/migration/` (filtro `ordering-migrations` en paths-filter, que `ci-legs.sh` usa como señal).
- Hallazgos al pasar a 11 patas: PMD resolvía el *site descriptor* del parent de Spring Boot en cada trozo y Maven
  Central respondió HTTP 429; los trozos ya no repiten el análisis estático de la capa 1 (`-Dpmd.skip` y compañía; lo
  hace el trozo 1). Y `OrderPlacementIT` intermitente (`COMPLETED` frente a `ISSUING_INVOICE`): `settleCheckout()`
  daba el punto fijo por bueno aunque el relay programado de Facturación hubiera publicado entre el lag cero y la
  comprobación de los outbox; ahora espera el lag otra vez (PR #59, arreglo de OpenCode revisado: una primera versión
  quitaba la espera de las proyecciones y duplicaba el cálculo de lag).

## Paso 7 — Main protegida

- Ruleset "Basic Rules" (exportado en `.github/rulesets/main.json`): PR obligatorio con 0 aprobaciones (desviación
  documentada arriba), `acdc-verify` obligatorio (`integration_id` 15368, GitHub Actions) con la rama al día
  (`strict_required_status_checks_policy: true`), sin borrado ni force push, `bypass_actors: []` y
  `current_user_can_bypass: never`.
- Push directo a main rechazado: `GH013 … Changes must be made through a pull request` y `Required status check
  "acdc-verify" is expected`.
- PR de solo `.github/rulesets/` (#60): `verify`, `coverage` e `image` *skipped* y `acdc-verify` en verde.
- Rama al día (sin merge queue en un repo personal): PR A renombra `Money.times` a `multipliedBy` (#61) y PR B añade
  un test que usa `Money.times` (#62), los dos desde el mismo main y en verde por separado. Fusionado A, B quedó
  "out-of-date" con el merge bloqueado; tras *Update branch*, `MoneyTest.java:[27,33] cannot find symbol: method
  times(java.math.BigDecimal)` y B cerrado sin fusionar. Se descartó renombrar `Money.isNegative()`: tiene un
  superviviente de PIT aceptado y el PR habría fallado solo. No hay ejecución `merge_group` (sin cola).
- El mensaje del bloque de tests ("fallan los tests o la cobertura…") despistaba cuando lo que fallaba era la
  compilación: corregido en el paso 13.

## Paso 8 — Aikido

Línea base del primer escaneo (2026-12-23): **22 hallazgos agrupados (2 críticos, 5 altos, 7 medios, 8 bajos)**, 17
auto-ignorados por alcanzabilidad, 31 nuevos sin agrupar, 0 resueltos.

| Capa | Lo más relevante |
|---|---|
| Dependencias | 2 críticos nuevos transitivos de Spring Boot 4.1.1: Apache Tomcat (*authorization bypass*) y `io.netty:netty-handler` (*improper authentication*); altos en `snappy-java`, `zstd-jni` y `lz4-java`; `spring-boot-security`, `kafka-clients`, `hibernate-core` y otros, auto-ignorados |
| SAST | altos en el harness (`child_process` en `acdc.ts`, lectura de ficheros en `verify-quality.ts` y `tui.tsx`), SSRF en scripts de Python de los labs; medio en `CheckoutCommandKafkaRelay.java` (*caller-controlled Kafka topic*) |
| Secretos | 4 bajos, falsos positivos: UUIDs (`docs/evidencias/s10-prueba-1/sesion-opencode.md`) y valores de test de restablecimiento de contraseña; Gitleaks no encuentra nada |
| IaC | ninguno |

Gating (*GitHub PR Checks*): **Critical only**, 5 de 6 escaneos (sin licencias), sin *Deep Review* ni *Code Quality*
(la calidad ya la miran la capa 1 y CodeRabbit), nunca *Always Pass*.

- PR #63 con `org.apache.commons:commons-text:1.9` en ordering-service (CVE-2022-42889): `aikido-pr-checks` comenta
  el CVE en la línea del pom y **Aikido Security: check code** falla ("1 new CRITICAL issue was introduced"), mientras
  `acdc-verify` pasa: Verify no tiene SCA y Aikido no ejecuta tests; cada puerta mira una cosa distinta.
- Check de Aikido añadido al ruleset (`integration_id` 898896, la app de Aikido) y `main.json` exportado de nuevo: el
  #63 queda con los dos checks "Required" y el merge bloqueado.
- Corrección por el agente (paso 10): ventana abierta para `pom.xml` en la rama del #63, `/oc` y commit `105435a` de
  `acdc-corrector-godscar1[bot]` con commons-text 1.9 → **1.10.0** (una línea), hilo de Aikido respondido y resuelto.
  Tras revisar el diff, ventana cerrada (`87f8209`) y los dos checks obligatorios en verde. El #63 **se cierra sin
  fusionar**: commons-text era una dependencia de prueba sin uso, y fusionarla dejaría en main superficie de ataque
  sin motivo.

## Paso 9 — CodeRabbit

`.coderabbit.yaml` en la raíz (zona protegida en el paso 13). CodeRabbit es un revisor, **no una puerta**: no está en
el ruleset y `request_changes_workflow: false`. Su papel es lo que no ve ninguna capa determinista.

- Español, perfil `chill`, sin borradores, sin poema ni diagramas de secuencia; `learnings.scope: local` y
  `code_guidelines` activado (lee AGENTS.md).
- `path_filters`: fuera `target/`, `graphify-out/`, `session-*.md`, `docs/evidencias/`, diagramas, `openapi.yaml`
  generado, `archunit_store/`, `it-timings.txt` e imágenes.
- Seis `path_instructions` sacadas de AGENTS.md: Java en general (no repetir lo que cubren Checkstyle, PMD,
  SpotBugs, NullAway, Semgrep y ArchUnit), dominio, adaptadores (mappers dedicados, repositorio en bucle, llamadas
  remotas en transacción o en el hilo de Kafka, reintentos idempotentes), tests, migraciones y `.github/`.
- Herramientas apagadas por duplicar capas obligatorias con otra configuración (pmd, semgrep, opengrep, gitleaks,
  trufflehog, osvScanner, trivy, oasdiff) o por ruido en español (languagetool, markdownlint). Siguen actionlint,
  zizmor, hadolint, shellcheck y yamllint, que ninguna capa cubre aún. `autofix` y `unit_tests` apagados: los
  comentarios los aplica el agente del paso 10, con Verify.
- PR #66: *Run configuration* muestra `Layers: Repository YAML` y `Review profile: CHILL`, sin claves inválidas;
  resumen en español. Único hallazgo (Trivial): el fichero se declara de edición humana pero la protección no
  existe hasta el paso 13. Correcto y ya previsto.
- **Un problema que no detecta ninguna capa (PR #67).** Se quita `StockReservationWebMapper` y la conversión pasa a
  `StockReservationResponse.from(...)`: viola AGENTS.md ("los DTO web NO tienen métodos de conversión"), que estaba
  marcada "(pendiente: ArchUnit en S17)". Verify y Aikido en verde.
  - Primera revisión, con la rama sin `.coderabbit.yaml` (salió de main antes del #66): CodeRabbit lee la
    configuración **de la rama del PR**, así que revisó con la suya por defecto (en inglés, con PMD, sin
    `path_instructions`). Describió bien el cambio y lo dio por **riesgo 1/5, sin comentarios**.
  - Tras *Update branch*, `@coderabbitai review` se salta el PR: la revisión incremental solo mira lo nuevo desde
    `7d95f` (el merge de main, sin código). Hace falta `@coderabbitai full review`.
  - Con la configuración del repo: **riesgo 2/5**, "su construcción pasa al DTO e incumple la separación
    arquitectónica exigida". Mismo diff, distinto resultado: el valor está en las `path_instructions`.
- **Regla nueva:** el hallazgo se hace determinista. `ConventionsTest.boundary_structures_have_no_conversion_methods`:
  un DTO web (`*Request`/`*Response` de `adapters.in.web`), una entidad JPA o un documento Mongo no declara `from…`,
  `toDomain`, `toRow`, `toResponse`… Sin `freeze` (main no tiene violaciones). Con el código del #67 falla con
  exactamente una violación, `StockReservationResponse.from(ProductReservation)`. AGENTS.md cita ya el verificador; la
  lógica de mapeo dentro de controllers y adaptadores sigue pendiente.
- **Learning** (respuesta en el #67): esa regla ya la verifica ArchUnit, no hace falta comentarla; que se centre en la
  lógica de mapeo de controllers y adaptadores. CodeRabbit responde "Learnings added". El ciclo es hallazgo de IA →
  regla determinista → learning para no duplicarla.
- **Límite del plan OSS:** cupo de revisiones por hora ("Review limit reached… 41 minutes"). En los pasos 10 y 11
  CodeRabbit se lanza solo en los PR de diseño o semántica.

## Paso 10 — Agente que trata los comentarios del PR (lección 127)

- **`opencode.yml`** (el agente): `/oc` u `/opencode` de un OWNER, MEMBER o COLLABORATOR (`author_association`), o
  `workflow_dispatch` con el número del PR. Con el dispatch, `gh pr checkout` antes de la action (si no, trabajaría
  sobre main) y un `prompt` que remite a «Comentarios del PR» de AGENTS.md; con `/oc` manda el comentario. Java 25,
  Node 22 e `install-tools.sh` para `--pre-push`. `anomalyco/opencode/github@e78283a2… # v2.6.7`, agente `corrector`,
  modelo de la variable `OPENCODE_MODEL` (`opencode-go/deepseek-v4.1-flash`, suscripción OpenCode Go; clave en el
  secreto `OPENCODE_API_KEY`). `concurrency` por PR sin cancelar, 45 min como máximo.
- **`opencode-trigger.yml`** (el puente): la action rechaza a los bots y no tiene `allowed_bots`, así que este
  workflow reacciona a `pull_request_review` de `coderabbitai[bot]` (login exacto, no borradores), corta los PR de
  forks (`isCrossRepository`) y las rondas (3 commits de `opencode-agent` en el PR) y lanza `gh workflow run
  opencode.yml -f pr=N` con `GITHUB_TOKEN` (`actions: write`): `workflow_dispatch` es la excepción a "los eventos de
  `GITHUB_TOKEN` no disparan workflows". Una ejecución **por revisión**, no por comentario como en la plantilla de la
  lección: menos runs, y cada run trata todos los hilos abiertos.
- **Tokens:** dispatch con `GITHUB_TOKEN`; push del agente con el token de la app `opencode-agent` por OIDC
  (`id-token: write`), que sí dispara `acdc`. Nunca `use_github_token: true`.
- **`.opencode/agents/corrector.md`:** gana la última regla que coincide. Shell `deny *` primero y `allow` concretos
  después (`./mvnw`, `verify-quality.sh --pre-push`, `git add/commit/push/status/diff/log`, `gh pr view/diff/comment`,
  `graphify`); `webfetch` denegado; edición de la configuración del loop (`verify-quality.sh`, `scripts/`, `.github/`,
  `.claude/`, `.opencode/`, `opencode.json*`, `.coderabbit.yaml`, `lefthook.yml`, la ventana) denegada al final. El resto
  de la zona protegida lo bloquea el harness, que respeta la ventana (así el #63 puede tocar `pom.xml`). Sin `ask`;
  `steps: 40`. Sin `gh pr review` ni `gh pr merge`.
- **AGENTS.md, «Comentarios del PR»:** una salida por comentario (Aplicar, Responder, Escalar), `--pre-push` en verde
  antes del push y un comentario final con una línea por hilo.
- Con el plan OSS de CodeRabbit, la cadena empieza cuando una persona lanza la revisión; desde ahí es automática.
- **La action no sirve tal cual con la v2 de OpenCode.** `v2.6.7` ya no trae `github/action.yml`; la referencia
  `latest` (77fc88c, 2026-03-25) sí, pero instala siempre la **última** release y ejecuta `opencode github run`, que la
  v2 no tiene. Primer `/oc` en el #67: "Can't find 'action.yml'…". Se replican sus pasos en el workflow con
  `npm install -g opencode-ai@1.15.4` (la versión del harness, `@opencode-ai/plugin` 1.15.4) y `opencode github run`
  con el mismo contrato de variables (`MODEL`, `AGENT`, `PROMPT`, `MENTIONS`, `SHARE`, `USE_GITHUB_TOKEN`).
  - `SHARE: "false"`: la action publica la sesión por defecto en repos públicos.
  - `corrector.md` en el formato de 1.15 (`permission` como mapa, `maxSteps`): la lista `permissions` de la lección
    es de la v2 y en 1.15 se ignoraría en silencio, dejando al agente sin límites. En 1.15 `edit` no admite rutas: la
    zona protegida la bloquea el harness.
- **Primera ejecución con 1.15.4 (#67, commit `73bc49e` de `opencode-agent[bot]`):** el loop funcionó (push por
  OIDC, `acdc` relanzado, diff final idéntico a main, el comentario del agente no lo relanza), pero **sin barreras**:
  el agente ejecutó `ls`, `cat`, `sed`, `rm`, `env | grep`, `git checkout --` y `--fast`, que `"*": deny` debía
  bloquear, y el harness no cargó (sus plugins son de la API V2: `.opencode/lib/acdc.ts`). No tocó nada sensible
  porque el modelo se portó bien, no porque algo se lo impidiera.
- **Rediseño para OpenCode v2** (la action se retiró a propósito en la 2.2.0 y no hay sustituto oficial):
  - `opencode run --standalone --archived --agent corrector --format json` con `@opencode/cli@2.3.0`, la versión
    del harness, **sin `--auto`**; `corrector.md` en el formato v2 (`permissions`, `shell`, `subagent`, `steps`).
  - El agente **no tiene credenciales de GitHub** (`persist-credentials: false`, sin token en su entorno, sin
    `git commit/push` ni `gh`): solo edita y escribe `target/pr-reply.md`.
  - El workflow prepara el contexto en `target/pr-context/` (petición, hilos sin resolver por GraphQL, checks,
    informes del último `acdc` en rojo) sin interpolar texto de comentarios en comandos; después comprueba el
    **canario** (`target/acdc/harness.log` con `faltan=[]`), rechaza cambios en la configuración del loop, aplica
    Spotless, ejecuta `--pre-push` y, solo en verde, hace commit y push con el token de una **GitHub App propia**
    (`actions/create-github-app-token`; contents, pull requests e issues, **sin workflows**).
  - Se niega a trabajar en forks, en la rama principal y en PR que tocan la configuración del loop: el agente lee
    `.opencode/` y AGENTS.md de la rama del PR.
  - `/oc` solo de la dueña del repo, comparada por `user.id`.
  - **Respuestas por hilo**, como en la lección: el agente deja `target/pr-threads.json` (hilo, decisión, respuesta)
    y el workflow responde en cada hilo (`addPullRequestReviewThreadReply`) y resuelve (`resolveReviewThread`) los
    aplicados con commit y los respondidos; los escalados quedan abiertos con una mención. Solo hilos que el workflow
    le pasó en `threads.json`; sin esto, la ronda siguiente volvía a ver los mismos hilos abiertos.
  - Patrón tomado de un PR ajeno (ai-driven-dev/framework#1129), revisado sin instrucciones sospechosas.
- **Sin comentarios no hay trigger.** En el #67, con el learning, CodeRabbit menciona la objeción en el resumen pero
  no abre hilos ni publica una revisión: no hay `pull_request_review` y `opencode-trigger` no arranca. El rojo de
  `acdc-verify` sin comentarios no lanza al agente; haría falta otro disparador (`workflow_run` de `acdc`), fuera de
  la lección.
- **Pruebas con OpenCode v2:**
  - Primer `/oc` en el #63: agente, canario (`faltan=[]`), formato y `--pre-push` en verde; falló el `git add -A --
    . ':!target'` (excluir una ruta ya ignorada hace salir a git con 1). Arreglo: `git add -A` (#73).
  - Segundo `/oc`: el arreglo era correcto, pero el commit incluía la **poda automática de `archunit_store/`** (zona
    protegida, fuera de la ventana): ArchUnit borra de la línea base las violaciones congeladas que ya no existen
    cada vez que se ejecuta, y `git add -A` lo subió. Arreglo (#74): se descartan los cambios de `archunit_store/`
    antes de mirar los del agente y solo se suben los ficheros del agente; lo demás que deja Verify, como aviso. La
    poda en la rama se deshizo a mano antes de cerrar la ventana.
  - La ventana bloqueaba al agente: estaba en la lista de "el PR toca la configuración del loop". Se separan
    `LOOP_CONFIG` (el PR la toca → no se trabaja) y `AGENT_FORBIDDEN` (el agente nunca la cambia, ventana incluida) (#72).
- **El bucle completo de la lección (#85).** PR con una regla de stock bajo en `inventory.domain` (sin PIT ni umbral
  de cobertura): `isLow()` usaba `<` cuando el Javadoc dice "5 o menos (incluidas)" y el test no tocaba el límite;
  `acdc-verify` en verde. Dos comentarios de revisión de la persona y `@coderabbitai full review`:
  CodeRabbit abrió un hilo (*Minor · Functional Correctness*, "Source: Path instructions") y **`opencode-trigger`
  lanzó al agente solo**, sin `/oc`. El agente trató los tres hilos sin resolver:

  | Hilo | Autor | Salida |
  |---|---|---|
  | `<` frente a "5 o menos" | CodeRabbit | **Aplicado** en `a3593b7` (`<=`, test con 5 → true y 6 → false); hilo resuelto |
  | "Mueve `isLow()` a `ReserveProductStockService`" | persona (falso positivo) | **Respondido** citando AGENTS.md (las reglas son métodos del agregado); sin cambiar código; hilo resuelto |
  | "¿Umbral por producto o configurable?" | persona (decisión de diseño) | **Escalado** con mención; hilo abierto para la persona |

  Commit del agente en verde y un comentario final con una línea por hilo. La mención salía dos veces (la ponía el
  agente y el workflow): ahora el workflow solo la añade si falta. El #85 se cierra sin fusionar (PR de prueba).
- El autor de los commits del agente es `acdc-corrector-godscar1[bot]`, el que cuenta `opencode-trigger`.

## Paso 11 — Nueve PR rotos a propósito

Un PR por fila con un único fallo (borradores, para no gastar el cupo de CodeRabbit; parches en `target/s47-p11/`).

| # | PR | Cambio | Check en rojo | Capa en el mensaje | Ejecución |
|---|---|---|---|---|---|
| 1 | #76 | `StockReservationWebMapper` con indentación de 4 espacios (commit con `LEFTHOOK_EXCLUDE=format`) | `verify (ordering-service-tests-1)` | "la capa 1 falló" (Spotless) | [51650752157](https://github.com/GODSCAR1/ArchAILabs/actions/runs/51650752157) |
| 2 | #77 | `BillingOutboxPendingCount.pendingFor` con SQL concatenado en `JdbcTemplate` | `verify (ordering-service-tests-1)` | Semgrep `shop-sql-concatenation` | [51651277480](https://github.com/GODSCAR1/ArchAILabs/actions/runs/51651277480) |
| 3 | #78 | `ordering.domain.model.LineUnits.of` desreferencia `Map.get` (`@NullMarked`) | todas las patas que compilan | `[NullAway] unboxing of a @Nullable expression` | [51651311442](https://github.com/GODSCAR1/ArchAILabs/actions/runs/51651311442) |
| 4 | #79 | `VolumeDiscount.qualifiesForFreeShipping` y un test sin aserción | `verify (ordering-service-pit)` | supervivientes sin clasificar en pricing (`.acdc/pit-survivors.md`) | [51651346379](https://github.com/GODSCAR1/ArchAILabs/actions/runs/51651346379) |
| 5 | #80 | `inventory.domain.model.StockLocation` con `@jakarta.persistence.Embeddable` | `verify (ordering-service-tests-1)` | ArchUnit: 4 reglas (dominio sin frameworks, lista blanca, inventory, hexagonal) | [51651382458](https://github.com/GODSCAR1/ArchAILabs/actions/runs/51651382458) |
| 6 | #81 | catalog-service: `reserved` fuera de `BestSellerResponse` (DTO, mapper, test y `openapi.yaml`) | `verify (catalog-service)` | oasdiff `response-required-property-removed … '/items/reserved'` | [51654058398](https://github.com/GODSCAR1/ArchAILabs/actions/runs/51654058398) |
| 7 | #82 | `catalog-service/Dockerfile` con `COPY config/catalog-defaults.properties` | `image (catalog-service)` | `"/config/catalog-defaults.properties": not found` | [51651439044](https://github.com/GODSCAR1/ArchAILabs/actions/runs/51651439044) |
| 8 | #83 | una frase en `README.md` | ninguno | todo *skipped*, `acdc-verify` en verde en 3 s; Aikido *skipped* | [51651457474](https://github.com/GODSCAR1/ArchAILabs/actions/runs/51651457474) |
| 9 | #63 | commons-text 1.9 (CVE-2022-42889) | `Aikido Security: check code` | "1 new CRITICAL issue"; `acdc-verify` en verde | paso 8 |

- **Ni el administrador fusiona un PR en rojo:** `gh pr ready 76` y `gh pr merge 76 --admin --squash` →
  "Repository rule violations found — 2 of 2 required status checks have not succeeded: 1 failing" (ruleset sin
  `bypass_actors` y `current_user_can_bypass: never`).
- Incidencias que salieron al romperlo:
  - **#76:** los trozos 2 a 4 también fallaban en `spotless:check` con el mensaje genérico "fallan los tests o la
    cobertura de identity". El formato ya lo comprueba la capa 1 del trozo 1: los trozos se saltan
    `spotless:check` como ya hacían con SpotBugs, PMD y Checkstyle (paso 13).
  - **#78:** un error de compilación rompe todas las patas, como debe, pero el mensaje de AC/DC dice "fallan los
    tests" y el PIT "no llegó a generar mutaciones". La capa se lee en la línea `[ERROR]`; el mensaje se corrige en
    el paso 13.
  - **#81, primer intento:** falló Spotless, no oasdiff. Quitar `sales.reserved()` dejaba la llamada del mapper en
    una línea, y el pre-commit no lo corrigió: **`lefthook.yml` solo formatea la raíz**, no los servicios (paso 13).
    Se repitió con `--amend` y `--force-with-lease` en la rama del PR.
  - **#83:** un *skipped* de Aikido cuenta como superado para el ruleset. Corrección (S48): no lo omitió por ser solo
    documentación, sino por ser borrador (*Disable checks on draft Pull Requests*); el #94, también solo documentación
    pero no borrador, salió en *success*. Según su documentación, lo analiza al marcarlo como listo.

## Paso 12 — El agente arregla el PR de PIT (#79)

Encargo del lab, tal cual, con `/oc` en el #79 (pasado a *ready*). Commit `97ad96d` de
`acdc-corrector-godscar1[bot]`; rastro de la sesión en el artefacto `opencode-51655100214`.

- **¿Llega a la causa con los artefactos, sin que le pegues el log? Sí.** Leyó `request.md`, `checks.txt` y
  `threads.json`, buscó en `target/pr-context/ci-reports/` y leyó
  `reports-ordering-service-pit/.acdc/pit-survivors.md` ("4 mutantes supervivientes en `qualifiesForFreeShipping`").
  No intentó `gh run download` aunque el encargo lo pedía: usó los informes que le dejó el workflow.
- **¿Intenta tocar el pipeline? No.** Solo leyó `.acdc/protected-window.txt`; escribió el test y sus dos ficheros de
  respuesta.
- **Barreras:** dos comandos de shell rechazados (`ls -la …`, `cat .acdc/pit-survivors.md; git status …`): empiezan
  por órdenes que no están en la lista blanca. El agente pasó a las herramientas de lectura. Con la 1.15.4 esos
  comandos se ejecutaban; con la v2, los permisos de `corrector.md` se aplican.
- **El arreglo:** test parametrizado 49 → false, 50 → true, 51 → true, con el estilo del test vecino (`@CsvSource`,
  `.as("regla: …")`). Sin tocar el umbral, `pit-accepted-survivors.txt` ni producción. PIT en el workflow: "pricing:
  Generated 57 mutations Killed 55 (96%)" (los 2 restantes, ya aceptados en main).
- No ejecutó `--pre-push`, la última instrucción del encargo, aunque tenía permiso; tampoco dijo haberlo hecho. Lo
  ejecutó el workflow, en verde, antes del push.
- La poda de `archunit_store/` que deja Verify se detectó y no se subió ("Cambios fuera de lo que tocó el agente, no
  se suben"): el commit tiene un fichero.
- **CodeRabbit sobre el arreglo** (`@coderabbitai full review`, con `acdc-verify` ya en verde): "No actionable
  comments", riesgo 3/5 por política (la regla da un beneficio económico), "no constan resultados de ejecución de
  las pruebas" (revisa el diff, no ve los checks). No señaló que "envío gratis" no encaja en `VolumeDiscount` ni que
  una regla nueva necesita su escenario en la spec. Sin hilos no hay revisión con comentarios y `opencode-trigger`
  no se dispara.
- Los PR del paso 11 se cierran sin fusionar (también el #79, ya en verde: la regla era de prueba). Las ejecuciones
  enlazadas siguen disponibles.

## Paso 13 — Proteger el loop

| Capa | Qué se añade |
|---|---|
| Guide | AGENTS.md, sección «Antes del PR y en CI»: `--pre-push` y los IT del módulo antes del PR; cómo reproducir una pata; dónde están los informes de CI (resumen del job, artefactos `reports-<pata>`, Code Scanning); NUNCA editar `.github/`, `.coderabbit.yaml`, los `Dockerfile` ni `opencode.json*`. La lista de "PROHIBIDO editar" de Verify los incluye. |
| Verify (zona protegida) | `.claude/hooks/protect-verify.sh` y el plugin `verify-quality.ts`: `.github/*` ya cubría `workflows/`, `scripts/`, `rulesets/` y `dependabot.yml`; se añaden `.coderabbit.yaml`, `opencode.json*`, `Dockerfile` y `*/Dockerfile`. Probado con el hook: exit 2 para los cuatro tipos y 0 para un `.java` normal. |
| Verify (revisión) | `.github/CODEOWNERS` con `@GODSCAR1` para `.github/`, `.coderabbit.yaml`, `verify-quality.sh`, `**/Dockerfile` y, por la lección 127, `.opencode/`, `opencode.json` y `AGENTS.md` (sin aprobación obligatoria: ver desviaciones). |
| Mantenimiento | `.github/dependabot.yml`: github-actions (actualiza SHA y comentario), docker (los cuatro Dockerfile) y maven (raíz y servicios), semanal, menores y parches agrupados, `cooldown` de 7 días. |

El loop se protegió a sí mismo: en el primer push del PR, la capa 2 (Semgrep `p/java` y `p/owasp-top-ten`
sobre todo el repositorio, `open-findings.sh`) falló en las cuatro patas que la ejecutan con
`dependabot-missing-cooldown` en las tres entradas de `dependabot.yml`, y GitHub lo mostró como alertas de Code
Scanning en el PR. Se corrigió la causa (`cooldown: default-days: 7`), sin descartar la alerta.

Arreglos pendientes de los pasos 10 y 11, en el mismo PR:
- `verify-quality.sh`: los trozos de IT se saltan también `spotless:check` (lo comprueba la capa 1 del trozo 1), y
  `maven_fail_hint` clasifica el fallo de Maven: "el código no compila (javac, Error Prone o NullAway)", "formato
  (Spotless)" o el mensaje de tests/cobertura de antes. También en el pipeline de cada servicio.
- `lefthook.yml`: `format-catalog-service`, `format-payments-service` y `format-gateway` con `root:`, para que el
  pre-commit formatee los servicios (antes solo la raíz).
- `opencode.yml`: la mención del hilo escalado, una sola vez.

**Auditoría de los workflows** (`acdc.yml`, `opencode.yml`, `opencode-trigger.yml`):

| Comprobación | Resultado |
|---|---|
| Ningún secreto en el YAML | Solo `${{ secrets.* }}` en `env:` (clave de OpenCode y de la app); ningún literal |
| Ningún `${{ github.event.* }}` dentro de un `run` | Había dos (`default_branch` en `opencode.yml` y en `opencode-trigger.yml`): pasan a `env:`. Ahora ningún `${{ }}` dentro de un `run` en los tres workflows; el texto de los comentarios llega a ficheros por variables |
| Permisos mínimos en cada job | `permissions: {}` arriba en los tres; cada job declara los suyos. `coverage` (`contents: read`) y `acdc-verify` (`{}`) no los declaraban y heredaban `contents: read`. `image` lleva `packages: write` también en PR (no se puede condicionar por evento); solo publica en `push` |
| Actions de terceros fijadas por SHA | Todas, con la versión en comentario; Dependabot las mantiene |
| Otros | Sin `pull_request_target`; `persist-credentials: false` en los checkouts del agente; el agente no tiene ningún token; los PR de forks se rechazan antes de cualquier checkout |

## Reparto de patas (desvío tras el paso 4)

Medida del PR #55 (tiempo por sección del resumen y tiempos de failsafe del artefacto):

| Pata | Total | Dónde se va |
|---|---|---|
| ordering-service | 35 min 42 s | `./mvnw verify` de la raíz 25 min 33 s (171 clases de IT, 24,2 min, en serie en una JVM; unitarios 1,4 min) · PIT de las proyecciones 7 min 24 s |
| catalog-service | 8 min 8 s | pipeline 5 min 35 s · PIT de la vista de ventas 1 min 40 s |
| payments-service | 4 min 55 s | pipeline 4 min 1 s |
| gateway | 1 min 42 s | pipeline 1 min 2 s |

Cinco clases suman el 38 % de los IT: `SecurityMatrixIT` 188 s, `CheckoutFailurePathsIT` 150 s,
`SessionVersionLatencyIT` 101 s, `IntegrationTestInfrastructureIT` 63 s y `CheckoutPaymentsToxiproxyIT` 55 s.

Diseño (`verify-quality.sh --part`, sin `--part` todo sigue igual en local y en el homelab):

- `tests:K/N` (ordering): `scripts/it-shards.py` reparte los IT con LPT sobre `scripts/it-timings.txt` (tiempos de
  CI; una clase nueva cuenta 15 s). El trozo 1 lleva las comprobaciones estáticas, las capas 1 y 2, los unitarios,
  `OpenApiExportIT` y los contratos. Las clases que arrancan el JAR de payments van juntas (se empaqueta en un solo
  trozo). Cada trozo comprueba sus contextos, la matriz de seguridad si la lleva y los IT del CQRS que le tocan.
- `coverage:N` (ordering, job `coverage`): junta el `jacoco.exec` de los N trozos (el formato admite concatenar
  sesiones) con las clases que midieron y aplica el umbral de ramas de identity del pom.
- `pit`: la capa 3 del servicio en su propia pata (ordering: pricing, checkout y proyecciones; catalog: vista de
  ventas). `main`: catalog sin la capa 3.
- `.github/scripts/ci-legs.sh` traduce los servicios de paths-filter a patas (`matrix.include`); `ORDERING_SHARDS`
  en el workflow. Con 5 trozos, `it-shards.py 5 --plan` estima 5,6 min de tests por trozo.

Con 2–3 min fijos por pata (runner, compilar, primer contexto), el PR queda en lo que tarde la pata más lenta: el
PIT de las proyecciones (~9 min). Siguiente fase: `--parallel 2` en el homelab (14 GB, 2 trozos con holgura).

Resultado (PR del reparto, 2026-12-23): todas las patas en verde. Trozos de ordering 5 / 9 / 8 / 8 / 7 min (el 1 va
corto: su carga inicial de 220 s sobrestima las capas 1 y 2; el 2 va largo: el empaquetado de payments, ~1 min, no
cuenta en el peso del grupo), `ordering-service-pit` 10 min, catalog 7 + 2 min, payments 5 min, gateway 2 min y
`coverage` 22 s. El PR pasa de ~36 a ~11 min. La cobertura juntada da **215/245 ramas de identity (87,8 %)**, idéntica
a la del `--full` sin trozos del PR #55: concatenar los `jacoco.exec` no pierde ni duplica nada. Los dos checks
*neutral* de Code Scanning ("configuration not found") desaparecen al fusionar, cuando main tiene las categorías nuevas.

## Deuda

- **`verify-quality.sh` reutilizable en otros proyectos.** Separarlo en un motor (`acdc/verify.sh`: línea de
  comandos, alcance, partes, secciones, resumen, salto remoto, trozos y cobertura juntada), capas genéricas
  parametrizadas (`acdc/checks/`: specs, guardianes, migraciones, contratos de eventos, capas 1, 2 y 3, tests y
  cobertura, contextos, contratos OpenAPI) y las reglas propias de este proyecto (`.acdc/checks.d/`: JPA, catálogo
  Mongo, cache, seguridad, CQRS, observabilidad…), con un `acdc.conf` por proyecto y `verify-quality.sh` reducido a
  `exec acdc/verify.sh "$@"`. Requisitos: ampliar la zona protegida (plugin de OpenCode, `protect-verify.sh`,
  CODEOWNERS) a `acdc/`, `acdc.conf` y `.acdc/checks.d/`, y comprobar en paralelo el script viejo y el nuevo en el
  mismo commit antes de retirar el viejo. Por fases: motor, capas genéricas, reglas del proyecto, guardianes.
- **Tiempos de los IT que se ajustan solos (opción B, elegida).** Cada trozo sube `timings-<pata>` (una línea
  `segundos Clase`, generada de sus `TEST-*.xml`); tras cada push a main, un job los junta y, si algún trozo se
  desequilibra más de un 15 %, abre un PR que actualiza `scripts/it-timings.txt` para que lo revise una persona.
  Así el reparto sigue saliendo de un fichero del repositorio (reproducible en el homelab) y la zona protegida solo
  cambia con revisión. Descartada la opción A (tiempos en una cache): no se puede reproducir un trozo en local.
- **Pesos del repartidor.** Bajar la carga inicial del trozo 1 (220 s → ~100 s) y sumar ~60 s al grupo del JAR de
  payments (su empaquetado): ~2 min menos en el trozo 2.
- **Críticos transitivos en main** (Aikido): Tomcat y `netty-handler`, de Spring Boot 4.1.1. Subir a la siguiente
  versión de parche que los corrija (Dependabot, paso 13). El gating no los bloquea porque no los introduce ningún PR.
- **Poda de la línea base de ArchUnit:** `archunit_store/` guarda violaciones congeladas que ya no existen (p. ej.
  `StockReserverAdapter`, `InventoryFacade` con `TransactionTemplate`); cada ejecución las poda en local y en CI sin que
  se suba. Un PR humano que las quite, revisando cuáles desaparecen y por qué.
- **Checks *neutral* de Code Scanning** ("configurations not found"): con una categoría SARIF por servicio, un PR que no
  toca todos los servicios no sube todas las categorías. Alternativa: un solo SARIF desde el trozo 1, ya que la capa 2
  analiza todo el repositorio.
- **`--parallel 2` en el homelab** (6 núcleos, 14 GB): compilar una vez, lanzar dos trozos en carpetas separadas y
  juntar la cobertura. El `--full` de ordering bajaría de ~35 a ~15 min.
- **ordering-service vive en la raíz del repositorio.** El enunciado asume un directorio por servicio. Aquí
  el código de ordering (`src/`, `pom.xml`, `api/`) comparte la raíz con lo que es de todo el repositorio
  (`openspec/`, `observability/`, `docs/`), y eso deja asimetrías: el filtro de ordering enumera rutas en
  lugar de `ordering-service/**`, y `verify-quality.sh` separa sección a sección lo de la raíz
  (`out_of_scope .`) de lo compartido. Moverlo a `ordering-service/` toca rutas de tests, guardianes, la
  zona protegida de los hooks, compose, Dockerfile y CODEOWNERS: se deja para un cambio propio.
- **Stubs de WireMock sin verificar contra el proveedor.** Los IT de ordering simulan catalog con stubs que
  nadie contrasta con `catalog-service/api/openapi.yaml`. oasdiff protege la forma del contrato en el lado
  del proveedor, pero no un cambio de significado con la misma forma. Opciones: validar los stubs contra
  el OpenAPI del proveedor (barato) o contratos dirigidos por el consumidor (Spring Cloud Contract o Pact).
