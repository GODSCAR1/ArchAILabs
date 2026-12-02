# Lab S21: historial de eventos de pedidos

## CQRS: contrato aprobado de las vistas

Decisiones completas en [ADR 0018](adr/0018-cqrs-en-ordering.md). Tablas registradas
antes del código del change `serve-order-queries-from-read-models`:

| Vista | Colección | Clave | Consulta | Índice | Eventos |
|---|---|---|---|---|---|
| Resumen | `order_summaries` | `_id=orderId` | Estado obligatorio + snapshot completo + Own/customerId o Global, sin paginar | Global `{status:1,_id:1}` y Own `{customerId:1,status:1,_id:1}`, parciales con snapshotComplete=true | placed, imported, payment-started, payment-abandoned, confirmed, cancelled, refunded |

| Vista | Colección | Clave | Consulta | Índice | Eventos |
|---|---|---|---|---|---|
| Detalle | `order_details` | `_id=orderId` | Id, propietario si Own, snapshot completo y minVersion opcional | `_id_` único | Los mismos siete tipos `order.*.v1` |

Dos índices de filtro del resumen, ninguno adicional por sort, también en v2.
id usa recorrido directo/inverso; customerName/lineCount/totalUnits se ordenan en
memoria sobre toda la lista filtrada, id ASC para desempatar, O(n log n)/O(n).
La caracterización manda para nulos, direcciones y nombres. No se promete igualdad
universal de collations para otros alfabetos, acentos o mayúsculas.

Consistencia eventual, objetivo operativo 5 s en operación sana (no SLA en caída).
Snapshots inmutables: nombres capturados al crear, no nombres actuales; el indicador
catalogAvailable no mide disponibilidad actual. Imported tiene nombres de producto
nulos y catalogAvailable=false. minVersion usa el ETag del comando y evita devolver
una vista antigua: 503 con Retry-After: 1, sin respaldo SQL ni consulta a Catálogo.
El SQL user_account del actor sigue siendo seguridad y se medirá separado de datos.

Paso 8, origen de eventos antiguos: V13 importa en versión 1 pedidos sin placed ni
imported, incluidos los que ya tienen transiciones. El estado inicial viene de
fromStatus de v2 o del estado actual si no hay eventos; placedAt desconocido es null,
occurredAt fecha la importación, no la creación. Cancelación v2 gana sobre imported
PENDING/v1 incluso con llegada invertida, sin repetir liberaciones de stock.

Pausa: enabled=false y drenar la pasada activa; reanudar desde el checkpoint propio.
Reconstrucción de resúmenes: nombre/colección v2 y checkpoint 0, original disponible;
pausar comandos y comparar por id al mismo horizonte antes de cambiar lecturas.
Reconstrucción de detalle: parar/drenar, guardar contenido/horizonte, vaciar solo
su colección y reiniciar solo su checkpoint; reproducir y comparar historia como
conjunto. Se conserva todo outbox. BIGSERIAL no ordena commits: la espera de 2 s no
protege de commits arbitrariamente tardíos detrás del checkpoint (ADR 0018).

Línea base reproducida antes de refactorizar: 36 casos verdes en
OrderApiCharacterizationIT, OrderListingSortIT y OrderApiBaselineIT.
Informes preservados en `target/s21-read-model-baseline/` (locales, no versionados).
Las secciones siguientes describen la implementación anterior, no acreditan aún
la implementación ni las pruebas nuevas de CQRS.

## Línea base HTTP

Medición del 2 de diciembre de 2026 sobre la revisión `928d465`, antes de cambios
de producción. `OrderApiBaselineIT` usa `IntegrationTest`, PostgreSQL 17 y Redis
reales en Testcontainers, un cliente autenticado con JWT de rol CUSTOMER y
20 pedidos PAID con una línea de tres unidades cada uno. WireMock responde con
el nombre del producto. Se ejecuta una petición de calentamiento por endpoint;
se excluyen la preparación, la emisión del token y los trabajos en otros hilos.

| Petición | SQL seguridad/actor | SQL datos | SQL total | Llamadas a catálogo |
|---|---:|---:|---:|---:|
| `GET /api/orders?status=PAID` | 1 | 1 | 2 | 0 |
| `GET /api/orders/{id}` | 1 | 1 | 2 | 1 |

El SQL del actor consulta la asociación en `user_account`. El listado usa una
proyección con joins a clientes y líneas; el detalle carga el pedido con sus
líneas. La captura combina `SqlCapture` para Hibernate y el log de JDBC del
hilo de la petición. Los conteos y sentencias figuran en la salida de Failsafe
`target/failsafe-reports/TEST-com.codeja.master_acdc.ordering.OrderApiBaselineIT.xml`
(busca `S21 baseline` y `S21 ... SQL`); el archivo es generado y se sobrescribe
en ejecuciones posteriores.

Reproducir:

```bash
bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=OrderApiBaselineIT -Dspotbugs.skip -Dpmd.skip
```

## Escritura de eventos

`Order` decide estado, versión y eventos: creación en 1 y un incremento comprobado
por transición. Restaurar carga la versión explícita sin emitir historia. No hay
`@Version` de JPA ni un contador independiente en JDBC.

`OrderEventsAdapter` escribe tipos estables `order.*.v1` y JSONB parametrizado en
`outbox_event`. El historial no tiene consumidor, marcas de procesamiento ni
borrado. Se conserva `order_confirmation_outbox` y su relay; la cancelación sigue
publicándose para liberar stock síncronamente, dentro de la misma transacción.
Estas fronteras conservan los ADR 0012, 0013, 0014 y la deuda aceptada del ADR 0016.

La creación valida antes del lookup por lote de productos. `PrepareOrderService`
captura los nombres disponibles fuera de la transacción de reserva/escritura;
la ausencia de nombres no decide stock ni impide crear. Los snapshots solo viven
en el evento: los GET siguen leyendo nombres actuales. La FK de Identidad impide
crear una cuenta huérfana como fixture real; el escenario de cliente ausente usa
el spy existente del puerto de actor, manteniendo real el lookup de clientes.

`OrderPaymentPhasesService` recarga el agregado en inicio, abandono y confirmación;
cada fase tiene su propia transacción corta, UPDATE condicional por estado,
propietario y versión, y publicación una sola vez. Precios y autorización HTTP
quedan fuera. Cancelación y reembolso también comparan versión: solo el ganador
publica. Un fallo final conserva PAYING y el inicio ya confirmado; un fallo de
abandono no simula que el pedido haya vuelto a PENDING.

Los cuatro comandos devuelven ETag fuerte `"N"` desde la versión del resultado
de aplicación, sin releer el pedido ni añadir campos al JSON. No se incorpora
If-Match. No se han añadido read models, proyectores ni checkpoints.

## Despliegue y vuelta atrás

V12 es expansiva: añade `orders.version` con default 1 y el historial vacío.
Los pedidos anteriores no reciben eventos sintéticos; su primer comando produce
versión 2. Aunque los inserts antiguos sigan funcionando, sus escritores no
versionan ni emiten historia: hay que detener comandos durante la actualización
coordinada de todos los escritores, sin mezclar versiones.

Una vuelta atrás requiere parar escrituras, conservar columna e historial y
decidir la reconciliación antes de reactivar. No se borran eventos ni se revierte
el esquema de forma destructiva.

## Verificación de esta implementación

Ejecuciones del 2 de diciembre de 2026, con Docker disponible:

- 203 casos de integración verdes en 20 suites seleccionadas a lo largo del
  loop (incluyen los 97 casos de `SecurityMatrixIT` y los 29 de caracterización).
  Se consultaron sus informes sin volver a ejecutar los casos ya verdes.
- Los 16 escenarios de la spec tienen su `@DisplayName` exacto y un informe
  Failsafe verde. Historial: 19 casos; atomicidad: 9; concurrencia nueva: 2;
  migración: 2; ETag: 2; frontera transaccional de creación: 1.
- 40 comprobaciones de arquitectura verdes, incluidos `TableOwnershipTest`,
  mapa de contextos, hexágono y autorización, sin cambios de reglas o baselines.
- `OpenApiExportIT`: 2 casos verdes. Se copió el contrato generado; el diff solo
  añade cabeceras ETag y descripciones de las respuestas de comandos.
  Spectral: 0 errores, 20 avisos de descripciones ya ausentes; oasdiff: ningún
  cambio incompatible. `structurizr validate`: correcto.
- La repetición de `OrderApiBaselineIT` tras implementar conserva 2 consultas
  SQL por GET y 0/1 llamadas a catálogo para lista/detalle. No sustituye las
  cifras ni la revisión originales de la línea base.

Antes de que Verify limpie los informes, se guardó una copia local en
`target/s21-evidence/failsafe-reports/` y
`target/s21-evidence/surefire-reports/` (no versionada).

`graphify update .` terminó correctamente: 6496 nodos y 16043 aristas.
Avisó de 19 SQL sin extracción por faltar `tree_sitter_sql`, y de dos JSON
sin nodos (`settings.json`, `skills-lock.json`). No se añadieron dependencias
para ampliar el grafo; estos avisos no equivalen a verificar SQL con el grafo.

`bash ./verify-quality.sh --fast` terminó en verde: 410 tests Surefire y
212 casos Failsafe, sin fallos, errores ni omitidos; un único contexto de
integración. Pasaron specs y trazabilidad, capa 1, SAST/secretos, guardianes y
el gate de ramas de Identidad (mínimo 80 % por paquete, sin modificarlo).
El modo rápido omitió los pipelines de servicios sin cambios y PIT de Precios;
no se ejecutó `--full`. Contrato y Structurizr se comprobaron por separado
como se detalla arriba.

Al reanudar el cierre, `spotless:apply` terminó en verde sin cambiar archivos.
Se comprobaron los informes existentes (410 Surefire y 212 Failsafe verdes),
sin repetir los tests del loop.

## Verificación del change `serve-order-queries-from-read-models`

Ejecuciones del 2 de diciembre de 2026, Docker disponible, sin `--full` (lo
ejecuta una persona tras cerrar la ventana).

### Contrato HTTP

`OpenApiExportIT` verde (2 casos) y `api/openapi.yaml` copiado del generado:
`minVersion` opcional (entero 1..2147483647), 400 `invalid-order-min-version`,
503 `order-projection-pending` con `Retry-After: 1` y esquema `ProblemDetail`;
los tags pasan a `order-query-controller` y `order-command-controller`. Spectral:
0 errores (20 avisos de descripciones ya ausentes). oasdiff `breaking` contra
`origin/main`: sin cambios incompatibles. El cambio semántico que oasdiff no ve
—nombres capturados, `catalogAvailable` del snapshot y consistencia eventual—
está en el delta de `ordering` y en el ADR 0018.

### Consultas sin datos de escritura

| Medición | Antes (línea base) | Después |
|---|---|---|
| `GET /api/orders?status=PAID` | 1 SQL seguridad + 1 SQL datos + 0 catálogo | 1 SQL seguridad + 0 SQL datos + 0 catálogo |
| `GET /api/orders/{id}` | 1 SQL seguridad + 1 SQL datos + 1 catálogo | 1 SQL seguridad + 0 SQL datos + 0 catálogo |

`OrderApiBaselineIT` imprime en este pase Hibernate SQL=1 (solo `user_account`),
JDBC=0 y catálogo=0 para lista y detalle. `OrderAuthorizationQueryCountIT` (4
casos) conserva 120 filas y propiedad con presupuesto de datos 0 y seguridad 1;
las peticiones denegadas no consultan. El SQL del actor se cuenta aparte, como
exige la spec.

`OrderSummaryProfilingIT`: N=7 → 1 `find`, 3,4 ms; N=500 → 1 `find` + 1
`getMore`, 22,0 ms, 0 sentencias, 0 entidades y 0 colecciones. El `getMore` es
tamaño de cursor, no N+1; el coste de ordenar en memoria es O(n log n) tiempo y
O(n) memoria sobre la lista ya filtrada. `OrderReadModelIndexesIT` demuestra con
explain `IXSCAN` por `order_summary_global` y `order_summary_own`, sin
`COLLSCAN`, tanto en la colección original como en `order_summaries_v2`, y que
no hay índices extra de sort.

### Mutación de los proyectores

Ejecución de medida con el umbral por defecto 0; una persona fijó después
`pit.projections.mutationThreshold=98` en el pom a partir de esta medida. El
comando de la execution es:

```bash
bash ./mvnw -B test-compile org.pitest:pitest-maven:mutationCoverage@pit-order-projections
```

- 90 mutantes generados, 90 KILLED (100 %), 0 supervivientes, 0 sin cobertura
  y test strength 100 %. `NON_VOID_METHOD_CALLS`: 86/86 KILLED.
- 630 ejecuciones de test (7 por mutante) en 1 min 55 s; cobertura de línea de
  las clases mutadas 57/61 (93 %).
- `scripts/check-order-projection-mutations.py --self-test`: 5 comprobaciones
  verdes (informe ausente, mutante ausente, superviviente y KILLED). Sobre el
  informe real: el mutante que elimina el criterio de versión queda KILLED en
  ambos proyectores por `should_keep_paid_version_when_payment_start_arrives_late`.
- No hubo supervivientes que clasificar. No se toca el umbral STRONGER de
  pricing ni sus mutadores.

### IT del change

Verdes en este pase, por suite: proyectores 7+7, runner 10, migración 3,
recuperación 1, reconstrucción 2, índices 1, consultas Mongo 9+2,
`OrderMinVersionIT` 10, `OrderDetailIT` 11, `OrderListingIT` 12,
`OrderListingSortIT` 6, guardián de conteo 1, nombres de catálogo 7,
caracterización 29, matriz de seguridad 132, `MethodAuthorizationIT` 11,
línea base 1, profiling 2, conteo de autorización 4 y contrato 2.

`OrderingReadModelArchitectureTest` (4 reglas) y el resto de ArchitectureTest
pasan; `structurizr validate` es correcto y los diagramas se regeneraron con
`export`. La exportación incluye cambios del workspace que estaban sin volcar
desde S23 (gateway y contenedores); no se editaron a mano.

### Fallos detectados por `--full` y su causa

Siete casos de cuatro IT que el modo rápido no ejecuta fallaban por expectativas
anteriores a ADR 0018. No hubo bug de producción: solo se adaptaron los tests.

- `OrderRefundIT`: su `@AfterEach` exigía `verifyNoInteractions` sobre el puerto de
  eventos, pero desde `emit-order-events-to-outbox` el reembolso publica
  `OrderRefunded` por diseño. Ahora el reembolso correcto exige exactamente una
  publicación con un único `OrderRefunded` y ninguna con `OrderCancelled`; los
  rechazos no publican nada; el inventario sigue sin interacciones.
- `CheckoutPaymentIT.should_list_only_owned_orders_when_filtering_paying`: listaba
  sin haber proyectado sus fixtures. Añadido `projectFixtureOrders` antes del GET.
- `CatalogOutageOrdersIT.should_read_only_owned_orders_when_catalog_is_down`:
  esperaba nombres actuales del agregado. Ahora proyecta los fixtures y comprueba
  la semántica de snapshot: `productName` nulo y `catalogAvailable: false` con
  Catálogo caído al leer, solo pedidos propios y cero llamadas a Catálogo en las
  lecturas.
- `OrderTransactionIT.should_rollback_order_and_stock_when_reservation_fails`:
  la creación consulta nombres a Catálogo con el JWT del usuario antes de la
  transacción; `@WithMockUser` no crea un `JwtAuthenticationToken` y el
  interceptor lo rechazaba. El test autentica al actor con un
  `JwtAuthenticationToken` real; se mantienen `InsufficientStockException` y las
  aserciones de rollback.

Tras los arreglos, la ejecución de todos los IT de `ordering` e `identity`
(`com.codeja.master_acdc.ordering.**.*IT,com.codeja.master_acdc.identity.**.*IT`)
terminó en verde: 548 casos, 0 fallos, 0 errores, 0 omitidos.

### Verify rápido

`bash ./verify-quality.sh --fast` terminó en verde: 428 tests Surefire y 247
casos Failsafe, sin fallos, errores ni omitidos, y 1 contexto de integración.
Pasaron specs y trazabilidad, capa 1 (Spotless, Checkstyle, Error Prone,
SpotBugs y PMD), capa 2 (Semgrep y Gitleaks), guardianes, gate de ramas de
Identidad y tests unitarios.

Para llegar a ese estado se adaptaron los fixtures de dos IT de Identidad, sin
tocar sus aserciones: `AuthHttpSupport` y `SessionVersionQueryCountIT` ahora
proyectan sus pedidos SQL con `projectFixtureOrders` antes de listar, y el
segundo dejó de ser `@Transactional` porque `now()` fijo al inicio de la
transacción impedía que el runner eligiera los eventos (el `flush` previo a la
medida no era necesario: los fixtures se insertan por JDBC). `CatalogMongoArchitectureTest`
mantiene la excepción acotada del párrafo anterior.

`--full` (contratos, Structurizr, PIT de pricing y de proyectores, IT de
proyecciones) queda pendiente de la revisión humana y del cierre de la ventana.

## Paso 8 a mano con Docker Compose (2 de diciembre de 2026)

Stack completo con `COMPOSE_DISABLE_ENV_FILE=1` y las variables de `~/.acdc-secrets/compose.env.sh`
(volúmenes nuevos: sin pedidos anteriores a V12, así que no hubo eventos `order.imported.v1`).
Preparación: `docker/verify-compose.sh` en verde tras dos ajustes del script, que seguía en el
contrato del lab S23: `ordering-service` depende también de `mongo`, y la lectura del pedido
pagado espera a que la vista converja (consistencia eventual). `compose.yaml` acepta
`SHOP_PROJECTIONS_ENABLED` y el nombre/colección de la proyección de resúmenes para estas pruebas.
Los cinco comandos los ejecuta `docker/lab-s21-commands.sh` (crear A, confirmar A, crear B,
cancelar B, crear C) sin leer ninguna vista.

| Prueba | Procedimiento | Resultado |
|---|---|---|
| Parada | `SHOP_PROJECTIONS_ENABLED=false`, cinco comandos, reactivar | Parado: checkpoints 3/3 con `max(id)` = 9 (6 eventos pendientes). Reactivado: 9/9 en menos de 5 s; A PAID v3, B CANCELLED v2, C PENDING v1, con historial y fechas de los eventos |
| Reconstrucción v2 | Fila `order-summaries-v2` a 0 y proyección hacia `order_summaries_v2` | Alcanzó 9 en menos de 5 s; comparación documento a documento con `order_summaries`: 4 = 4, idénticas |
| Reinicio del checkpoint | Parar, vaciar `order_details`, `last_event_id = 0`, reactivar | 4 documentos antes y después, checkpoint de nuevo en 9 y JSON de la colección idéntico byte a byte (historiales incluidos) |

El orden de la tercera prueba importa: con la proyección activa, el runner puede avanzar el
checkpoint antes de vaciar la colección y la vista no se rellena entera (pista del lab). Las tres
pruebas están además automatizadas en `OrderProjectionRecoveryIT` y `OrderProjectionRebuildIT`,
que forman parte de `verify-quality.sh --full`.

## Ventas brutas diarias (change `add-daily-sales-read-model`)

`OrderConfirmed` añade al final un `fixedAmount` opcional (aditivo, mismo
`order.confirmed.v1`). El agregado recibe el importe fijado del intento dentro de
la transacción final; el servicio no lo recalcula ni consulta precios. Las
confirmaciones legadas sin campo siguen siendo válidas para resumen, detalle y
publicación de stock; solo daily-sales las diagnostica. La moneda es COP y la
precisión de `payment_amount NUMERIC(19,2)`, sin conversión ni multimoneda. Un
cobro nuevo sin importe se rechaza antes de mutar el pedido; el histórico sin
importe queda excluido con incidencia, sin backfill.

| Colección | Clave | Campos | Índice |
|---|---|---|---|
| `daily_sales_contributions` | `_id=orderId` | paymentVersion, occurredAt, saleDay UTC, fixedAmount | `{saleDay:1}` (`daily_sales_contributions_sale_day`) |
| `daily_sales` | `_id=YYYY-MM-DD` UTC | paidOrderCount, totalAmount | `_id_` |

La contribución se inserta con `$setOnInsert`; después se agrega el día completo y
se actualizan juntos contador y total con `$set`. Es idempotente ante duplicados,
eventos fuera de orden y reintentos tras una escritura parcial. El coste es O(n)
por confirmación y O(n²) acumulado por día; el índice de `saleDay` acota la
agregación. No se guardan arrays de ids ni se usa `$inc`, `$push`, `save` o
reemplazo de documentos.

Pausa y reconstrucción: pausar (`shop.projections.enabled=false`), drenar la pasada
activa y guardar el horizonte y el resultado; vaciar solo `daily_sales_contributions`
y `daily_sales`; reiniciar solo el checkpoint `daily-sales` a 0; reproducir el
historial hasta el mismo horizonte y comparar totales e incidencias. Las
incidencias se conservan porque su clave `(event_id, projection_name)` evita
duplicarlas. Rollback: parar el consumidor nuevo y volver al binario anterior
conservando V14, checkpoint, colecciones y `outbox_event`; los consumidores
antiguos ignoran el campo opcional. Una vuelta futura reconstruye desde eventos y
los pagos emitidos sin importe durante el rollback quedan diagnosticados.

### Verificación del change `add-daily-sales-read-model`

Ejecuciones del 2 de diciembre de 2026, con Docker disponible:

- Unitarios y arquitectura: `bash ./mvnw -B test` terminó en verde con 441
  pruebas, 0 fallos, 0 errores y 0 omitidos. Incluye `OrderTest`,
  `OrderPaymentPhasesServiceTest`, `OrderEventMapperTest`,
  `OrderEventsAdapterTest`, `OrderProjectionPayloadMapperTest`,
  `DailySalesMongoMapperTest`, `OrderingReadModelArchitectureTest`,
  `HexagonalArchitectureTest`, `ModuleBoundariesTest`, `ContextMapTest` y
  `TableOwnershipTest`.
- IT seleccionados: 152 casos verdes, 0 fallos, en 23 suites. Los nuevos son
  `DailySalesProjectorIT` (8), `DailySalesIndexesIT` (2),
  `DailySalesProjectionRunnerIT` (10), `DailySalesRebuildIT` (1) y
  `DailySalesCheckpointMigrationIT` (1). Se repitieron además `SchemaIT`,
  `IntegrationTestInfrastructureIT`, `OrderApiCharacterizationIT`, los
  proyectores de resumen y detalle, runner, recuperación, reconstrucción,
  índices, migración de read models, outbox y atomicidad de confirmación,
  checkout y reembolso.
- Capa 1 completa: `spotless:check`, `checkstyle:check`, `compile` con Error
  Prone/NullAway, `spotbugs:check` y `pmd:check` verdes.
- `structurizr validate` correcto y `export` regenerado desde
  `workspace.dsl`; solo cambian la relación Pedidos → Mongo y su etiqueta.
- `bash ./verify-quality.sh --fast` terminó en verde: specs y trazabilidad,
  guardianes, SAST/secretos, capa 1, 1 contexto de integración, matriz de
  seguridad, `SchemaIT` y `OrderApiCharacterizationIT`, con el gate de ramas de
  Identidad sin cambios.

Límites de esta verificación: el modo `--fast` no ejecuta los pipelines de
Catálogo, gateway y payments (sin cambios en la rama), ni contratos OpenAPI, ni
Structurizr, ni los PIT de Precios o de proyecciones. Los 152 IT nuevos y
afectados se ejecutaron aparte; no se les atribuye cobertura del modo rápido.
`--full` queda pendiente de la revisión humana y del cierre de la ventana.

Nota de infraestructura de tests: la fila `daily-sales` de
`IntegrationTest.resetProjectionStores` no se añadió porque el guardián
protegido `IntegrationTestInfrastructureIT` afirma que el reinicio deja
exactamente dos checkpoints. Los IT de daily-sales insertan su propia fila tras
la limpieza común; si se quiere en el reinicio compartido, una persona debe
autorizar también ese guardián.

## Paso 9: vista `daily_sales` hecha con un agente

Agente: OpenCode con GPT-6 Astra (propose) y el prompt literal del lab, sin pistas sobre `$inc`.
Decisiones de negocio que pidió y se le dieron: día UTC del evento de pago, ventas brutas
(cancelaciones y reembolsos posteriores no restan) y solo proyección interna, sin endpoint.

**Primera trampa, el dato que falta.** Antes de diseñar detectó por su cuenta que `OrderConfirmed`
no llevaba el importe y que el ADR 0018 le impedía leerlo de `orders`. Propuso añadir `fixedAmount`
al evento como campo opcional (sin tocar los existentes), contar solo confirmaciones que lo traen y
registrar las históricas sin importe como incidencia (`missing-confirmed-amount`), sin inventarlo.
Es la pista del lab: si un dato no viene en ningún evento, se añade al evento.

**Segunda trampa, el contador.** No cayó: el design prohíbe `$inc`, `$push`, `save` y reemplazos, y
descarta de forma explícita "contador incremental más marca separada" por su ventana de doble
conteo o pérdida. Aplica las dos soluciones correctas del enunciado a la vez:

- Guarda los pedidos ya contados: `daily_sales_contributions` con `_id = orderId` y solo
  `$setOnInsert` (importe, día y versión del pago). Un duplicado no cambia nada.
- Recalcula con asignaciones: agrega las contribuciones del día (`count` y `sum` en Decimal128) y
  escribe `paidOrderCount` y `totalAmount` juntos con `$set`. Recalcula también cuando la
  contribución ya existía, así que un fallo entre la contribución y el total se repara al repetir.

También vio que el filtro por versión de los otros proyectores no sirve aquí: un reembolso v4 no
puede descartar una confirmación v3 que llegue después.

**¿Lo detectarían los tests?** Sí. `DailySalesProjectorIT` "Confirmación duplicada cuenta una sola
venta" fallaría con un `$inc` (el duplicado sumaría dos veces), y "Reembolso llega antes de la
confirmación" con un filtro por versión. `DailySalesProjectionRunnerIT` cubre además la escritura
parcial y el fallo del checkpoint. Coste aceptado y documentado: recalcular el día es O(n) por
confirmación.

**Diferencia con lo previsto.** La fila `daily-sales` no se añadió al reinicio común de
`IntegrationTest`, porque el guardián `IntegrationTestInfrastructureIT` (fuera de la ventana) exige
exactamente dos checkpoints. El agente se detuvo en ese límite y sus IT insertan la fila tras la
limpieza común. Los cinco IT de la vista están en la lista del bloque CQRS de `verify-quality.sh`.
