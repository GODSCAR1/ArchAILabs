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
