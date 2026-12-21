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

## Deuda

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
