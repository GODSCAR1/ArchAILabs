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
