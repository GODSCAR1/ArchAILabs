# Lab S24 — eventos de dominio en Kafka: procedimiento y evidencias

Complementa `docs/lab-s24-enunciado.md`. Decisiones: [ADR 0019](adr/0019-datos-personales-en-eventos-de-pedidos.md)
(eventos de pedidos) y [ADR 0020](adr/0020-publicacion-de-stock-por-eventos.md) (stock). Contratos y topics:
[events.md](events.md).

## Pasos 7 y 8 con Docker Compose (3 de diciembre de 2026)

Stack completo (`compose.yaml` + `compose.local.yaml`, variables de `~/.acdc-secrets/compose.env.sh`,
`COMPOSE_DISABLE_ENV_FILE=1`). Los comandos están en `docker/lab-s24.py` (cliente, productos y pedidos
por el gateway; exportación de `product_sales_view`; lag y reset de grupos).

Datos: dos productos con stock 50; 3 pedidos confirmados, 2 cancelados y 1 pendiente, con líneas en los
dos productos. Ranking antes de las pruebas: A `unitsSold=6, reserved=1`; B `unitsSold=3, reserved=2`.

### Paso 7: reconstrucción de la vista desde el topic

| Prueba | Procedimiento | Resultado |
|---|---|---|
| Reconstrucción | Exportar, parar catalog-service, `drop` de `product_sales_view`, `--reset-offsets --to-earliest` del grupo `catalog-service`, arrancar | Lag 0 en **7,1 s**; 2 = 2 documentos, exportación **idéntica** (`diff` vacío) |
| Reprocesar sin borrar | Parar, reset al principio, arrancar | Lag 0 en **12,4 s**; exportación **idéntica**: el consumidor idempotente no cambia nada |

La exportación ordena `appliedEvents`: los pedidos van en particiones distintas y, al reprocesar, el orden de
llegada entre pedidos cambia; el conjunto no. `lastOrderAt` usa `$max` por la misma razón.

### Paso 8: retirada de la llamada provisional y resiliencia

| Prueba | Procedimiento | Resultado |
|---|---|---|
| Catálogo parado | Con catalog-service parado, cancelar 3 pedidos pendientes | 200 en 34–55 ms; lag `catalog-service` = **3** (los tres `OrderCancelled`, partición 0) y `catalog-service-stock` = 6 (dos líneas por pedido → dos saldos liberados) |
| Catálogo vuelve | Arrancar catalog-service | Lag 0 en **8,1 s**; `best-sellers` refleja las cancelaciones (`reserved` vuelve a 1 y 2, `lastOrderAt` actualizado) |
| Ordering muere antes del relay | Kafka en pausa, cancelar un pedido, `kill` de ordering-service, reanudar Kafka, arrancar ordering | Antes: filas 30 (`order.placed.v1`) y 31 (`order.cancelled.v1`) con `published_at` nulo. Tras reiniciar: las dos publicadas; el log-end de su partición pasa de 3 a 5 y catalog-service las consume (lag 0) |
| Ficha por eventos | `GET /api/products/{sku}` frente a `stock` de Inventario | A: ficha 43 = Inventario 43 (`stock_version` 17); B: 45 = 45 (17). Ningún escritor HTTP: `PUT /internal/catalog/stock` está retirado y denegado (`CatalogSecurityMatrixIT`) |

Diferencia con el enunciado: el paso 8 pide **confirmar** tres pedidos con catalog-service parado. En este
repo crear un pedido consulta nombres y confirmar consulta precios a catalog-service de forma síncrona
(ADR 0017), así que sin catálogo responden 503 por diseño. La prueba usa **cancelaciones**, que no consultan
al catálogo y producen evento de pedido y de stock. El desacoplamiento probado es el de los efectos (vista de
ventas y disponibilidad); el de las consultas sigue siendo síncrono y está documentado en el ADR 0017.

Matar ordering "justo después de confirmar y antes del relay" no se puede hacer a mano: el relay pasa cada
segundo. Se fuerza el hueco pausando Kafka (`docker compose pause kafka`); al reanudarlo, el healthcheck tarda
en volver a `healthy` y compose no arranca ordering hasta entonces.

## Paso 9: proyecciones de CQRS por Kafka (4 de diciembre de 2026)

Change `project-order-events-in-ordering`. Los tres runners del outbox (resumen, detalle y ventas diarias) pasan a
`@KafkaListener` con su grupo (`order-summary-projector`, `order-detail-projector`, `daily-sales-projector`), sin
cambiar los proyectores. Enmienda en el [ADR 0018](adr/0018-cqrs-en-ordering.md).

Decisiones:

| Tema | Decisión |
|---|---|
| Retención | Ya era `retention.ms=-1` (paso 1): el topic conserva todo lo publicado y la reconstrucción usa el topic. |
| Historia que no está en el topic | Las filas de `outbox_event` con `message` nulo (anteriores a V15, importados, confirmaciones incompletas, reembolsos de antes del paso 10) las proyecta `LegacyOrderProjectionPass`: una pasada sin estado, disparada a mano. Topic y pasada son fuentes disjuntas. Sin backfill ni tipo `OrderImported`. |
| Fallos | Veneno (ilegible o rechazado por el mapper) al DLT `ordering.order-events-dlt` sin reintentos; infraestructura (Mongo caído) con backoff exponencial sin límite y nunca al DLT. |
| `projection_checkpoint` y `projection_failure` | Dejan de usarse pero **no se borran**: `AGENTS.md` (expandir-contraer) prohíbe un `DROP` de lo que lee la versión anterior. El `DROP` va en un change posterior. Diferencia con el enunciado, que pedía retirarlas con una migración. **Contraer en dos pasos (2026-12-05):** la rama `lab/s24-deuda` deja de usarlas y hace que la limpieza de `IntegrationTest` salte las tablas que no existan; la V17 las borra, junto con `order_confirmation_outbox`, en el PR siguiente (el gate de CI ejecuta los IT de persistencia de la rama base contra el esquema nuevo). |
| Tests | Los escenarios de la Sección 36 conservan nombre y aserciones; cambian el estímulo (al topic) y la espera (`awaitOrderProjections()`: relay + pasada legada + lag 0). Aislamiento por ids únicos y, en ventas diarias, una fecha por test. |

Prueba con Docker Compose (comandos de `docker/lab-s24.py`). Datos: 14 pedidos; 22 filas del outbox en el topic y
9 fuera (pasada legada).

| Prueba | Procedimiento | Resultado |
|---|---|---|
| Cambio de transporte | Exportar `order_details` y `order_summaries` con la imagen anterior; desplegar la nueva (grupos nuevos desde `earliest`) | Lag 0 en los tres grupos (16,7 s el primero, con el arranque); 14 = 14 documentos, exportaciones **idénticas** |
| Reconstrucción | Parar, vaciar `order_details` (14 borrados), `--reset-offsets --to-earliest --execute` de `order-detail-projector`, arrancar con `SHOP_PROJECTIONS_LEGACY_REBUILD_ON_STARTUP=true` | Lag 0 en **19,7 s** desde el arranque; la pasada legada informa 2 rechazos (ver abajo); 14 documentos, **idéntica** a la de antes |
| Reprocesar sin vaciar | Parar, reset al principio, arrancar sin la pasada | Lag 0 en 16,5 s; **idéntica** |

La exportación ordena `history`: se acumula con `$addToSet` y al reconstruir cambia el orden de llegada, no el
conjunto.

Los 2 rechazos son las filas 3 y 6 del outbox: `order.confirmed.v1` históricas sin `fixedAmount` (de las 9 filas
con `message` nulo: 4 creaciones, 2 inicios de pago, 2 confirmaciones y 1 cancelación). Las rechaza solo ventas
diarias, que necesita el importe; resumen y detalle las aplican, por eso la reconstrucción del detalle es idéntica.
Es el comportamiento que tenía la incidencia en `projection_failure`, ahora como aviso en el log de la pasada.

Qué detectó Verify: en el primer turno del apply, PMD (`CloseResource`) en `IntegrationTest`, en el código que
escribí yo como prerrequisito protegido (un `Admin` de Kafka cacheado sin cerrar). El agente se detuvo sin tocarlo;
lo cambié a `try-with-resources`.

Qué corregí en la revisión: el manejador de errores copiado de catalog (`FixedBackOff(0, 2)`) mandaba al DLT
eventos válidos durante una caída de Mongo; la propuesta retiraba justo los tests que lo protegían. También el
aislamiento de tests con un `KafkaContainer` reutilizado, la pasada legada para los fixtures en
`awaitOrderProjections()` y que un rechazo de un proyector no impidiera aplicar el evento en los otros.

## Paso 10: `OrderRefunded` con un agente (4 de diciembre de 2026)

Change `publish-order-refunded-event`, propuesto y aplicado por el agente en `lab/s24`, primero en
ordering-service y después en catalog-service. Sin migración ni cambios en la zona protegida.

Decisiones que el agente preguntó antes de cerrar la propuesta:

| Pregunta | Decisión |
|---|---|
| El evento de dominio no llevaba líneas | `OrderRefunded` gana `lines` (como `OrderCancelled`); `Order.refund()` las rellena |
| Filas de reembolso con `message` nulo | Se quedan sin publicar; hueco documentado en `docs/events.md` para el paso 9 |
| Catálogo ignora tipos desconocidos y confirma el offset | Desplegar catalog-service antes que ordering-service |
| Reembolso de unidades que la vista no tiene | `unitsSold` puede quedar negativo (suma conmutativa: igual tras un replay); el ranking excluye negativos |

Revisión con las preguntas del enunciado: esquema y ejemplo nuevos (`order-refunded.v1.*`) sin tocar los
cinco existentes; traducción en `OrderIntegrationEventMapper`, que rechaza un reembolso sin líneas;
consumidor idempotente con test de duplicado por Kafka (`ProductSalesViewIdempotencyIT`, el mismo
reembolso dos veces resta una vez); tabla de `docs/events.md` actualizada.

Qué detectó Verify:

- `OrderEventsConsumerIT."Un tipo desconocido no cambia la vista"` falló en el pipeline de catalog-service:
  el test usaba `OrderRefunded` como tipo desconocido y ahora se proyecta. El agente lo cambió por
  `OrderImported`.
- El guardián de la shell bloqueó `./verify-quality.sh --fast > /tmp/verify.log` como si escribiera en la
  zona protegida: falso positivo del harness ante una redirección en un comando que nombra el script. El
  agente lo relanzó sin redirección.

Qué corregí yo (en la revisión, antes del apply y al final):

- El ranking filtraba `unitsSold > 0`, lo que sacaba también productos con cero ventas que hoy aparecen
  (solo reservas o venta cancelada desde PAID). Pasó a `>= 0`.
- La propuesta quitaba los reembolsos de "Pendientes antes de migrar las proyecciones"; se mantienen
  reescritos, porque el replay del paso 9 no ve los reembolsos anteriores.
- Un requisito de la spec (reembolso sin líneas revierte la transacción) no tenía tarea ni test.
- `docs/events.md` conservaba texto desfasado: catalog-service como consumidor "futuro", "no se incluyen
  consumidores ni DLT" y referencias relativas a "este change".

## Paso 11: proteger el loop (4 de diciembre de 2026)

| Capa | Qué se añadió |
|---|---|
| Guide | `docs/events.md` al día (seis tipos, publicación de reembolsos, pendientes reales); en `AGENTS.md` de la raíz y de catalog-service, reglas de listeners, grupos, idempotencia y errores, y plantillas (`OutboxKafkaRelay`, `OrderSummaryProjectionListener`, `OrderEventsListener` y sus `*ConsumerIT`). Enmienda del ADR 0018. |
| Verify (tests) | Testcontainers de productor (`OrderEventsKafkaPublicationIT`, `InventoryStockKafkaPublicationIT`) y consumidores (`OrderEventsConsumerIT`, `StockLevelEventsConsumerIT`, ITs de proyección de ordering): clave, orden, DLT, reintento, duplicado, concurrencia, caída de Mongo y fuentes disjuntas. Los ITs nuevos del paso 9 entran en la lista de CQRS de `--full`. |
| Verify (contratos) | Tests de esquema del productor (`OrderEventsContractTest`) y de ejemplos del consumidor (`OrderEventMessageContractTest`); gate nuevo "Contratos de eventos": las copias de ejemplos de un servicio son idénticas a `api/events/` y todo ejemplo tiene esquema. |
| Verify (idempotencia) | `scripts/check-sales-view-mutations.py` en `--full`: muere el mutante que quita el filtro de `appliedEvents` y lo mata el test de duplicado por Kafka; ningún mutante del adaptador sobrevive (9/9). |
| Verify (arquitectura) | ArchUnit en los dos servicios: `KafkaTemplate` solo en `adapters.out.messaging`, `@KafkaListener` solo en `adapters.in.messaging`, núcleo sin Kafka. |
| Verify (zona protegida) | `api/events/`, `<servicio>/api/oasdiff-accepted.txt` y los manejadores de errores (`OrderProjectionsConsumerConfiguration`, `OrderEventsDeadLetters`, `OrderEventsConsumerConfiguration`) en los dos harness y en `AGENTS.md`. |
| Verify (OpenAPI) | oasdiff acepta solo los cambios incompatibles que una persona lista en `<servicio>/api/oasdiff-accepted.txt` (aquí, el `PUT /internal/catalog/stock` retirado; la línea se quita cuando `main` lo tenga). |

Corrección de fondo detectada al proteger el loop: el manejador de errores de catalog-service (`FixedBackOff(0, 2)`)
mandaba al DLT eventos válidos durante una caída de Mongo, y la spec lo exigía. Change
`retry-catalog-infrastructure-failures`: veneno al DLT sin reintentos; infraestructura con backoff exponencial sin
límite (máximo 30 s), nunca al DLT, igual que ordering. Configuración y spy común los hice yo (zona protegida); specs
y tests, el agente.

Change `bound-unexpected-kafka-consumer-retries` (2026-12-05): la política de reintento pasa a estar
documentada en [docs/events.md](events.md#política-de-fallos-de-los-consumidores). Veneno al DLT sin
reintentos; las siete familias de infraestructura se reintentan sin límite (500 ms, ×2, tope 30 s);
las inesperadas tienen tres reintentos (100/200/400 ms) y después al DLT, sin bloquear la partición.
El presupuesto se acumula por registro y no se reinicia al cambiar la excepción ni al intercalar
infraestructura; si el DLT no confirma, el offset no avanza. Los errores de integridad y los
duplicados ya no simulan indisponibilidad: los IT inyectan `DataAccessResourceFailureException` por
los spies comunes en lugar de índices únicos artificiales. El contador es local a la asignación
activa: un reinicio o rebalanceo puede volver a procesar el registro con presupuesto nuevo (límite
documentado, no garantía global). Implementación local en cada servicio, con el mismo inventario de
casos en `KafkaConsumerFailurePolicyTest`; la configuración protegida solo ensambla
`KafkaConsumerFailureHandling` y declara el DLT con confirmación de envío.

Harness: el guardián de la shell bloqueaba `./verify-quality.sh --fast > /tmp/verify.log` como escritura en la zona
protegida. Ahora una redirección a `/tmp/` o `target/` (sin `..`) no cuenta como escritura en el repo.

Qué detectó Verify en el cierre:

- `--fast`: `AuthFlowIT."Fallo al poblar clave no autentica"` intermitente (la pausa de Redis de 2 s vencía antes de
  la petición con la suite completa). El agente la subió a 10 s (se levanta en `finally`) y añadió la aserción de la
  premisa; commit aparte.
- `--full` (los 645 tests de la raíz; `--fast` corre 247):
  - `IntegrationTestInfrastructureIT` esperaba los checkpoints sembrados que retiré en el paso 9; ahora comprueba que
    la limpieza vacía `projection_checkpoint` como cualquier otra tabla.
  - `DailySalesRebuildIT` contaba 3 ventas en vez de 2: la reconstrucción vuelve a `earliest` y el topic (contenedor
    reutilizado, retención infinita) conserva las confirmaciones de ejecuciones anteriores con la misma fecha fija.
    La fecha pasa a ser única por ejecución. Con un topic de historia infinita, "fecha única por test" no aísla: hace
    falta "única por ejecución".
  - oasdiff: la línea aceptada no casaba con el mensaje real (`api path removed without deprecation`).
- `--full` final en verde: contratos, Spectral, oasdiff, Structurizr, CQRS y PIT (pricing, proyecciones y vista de
  ventas 9/9).
- CI (contenedores limpios, `TESTCONTAINERS_REUSE_ENABLE=false`): fallaron por timeout casi todos los IT de los
  consumidores de catalog-service. Sin productor en ese servicio, el broker de test (autocreación activada por defecto)
  creaba `ordering.order-events` e `inventory.stock-levels` con **una partición** al suscribirse el consumidor; el
  consumidor solo veía la partición 0 hasta refrescar metadatos (5 minutos). En local no se veía porque el contenedor
  reutilizado ya tenía los topics de la raíz. Corrección: Kafka de test sin autocreación (como compose), los topics
  declarados en la configuración de test de catalog con la configuración de sus productores y
  `allow.auto.create.topics=false` en los consumidores. Fuera de los tests era un riesgo real: un topic autocreado
  pierde la compactación y la retención infinita. El artifact de CI incluye ahora los informes de cada servicio.

Archivo: los changes se archivaron en orden de dependencia. `openspec archive` rechazó dos deltas `MODIFIED` que
dejaban fuera escenarios vigentes (un `MODIFIED` reemplaza el bloque entero): se copiaron los que siguen siendo ciertos
y, donde un escenario dejaba de serlo ("Los cinco tipos tienen contrato y ejemplo", "Agotamiento de reintentos de
stock"), el requisito pasó a `REMOVED` + `ADDED` con nombre nuevo. Spec-trace pidió además tests para dos escenarios
del reembolso y para la ruta de stock retirada.

## Corte de la publicación HTTP

1. Desplegar V16 (`stock_version`, `inventory_stock_outbox` y carga inicial) junto con el nuevo
   `StockRepositoryAdapter`. El backfill encola todos los saldos existentes, incluidos los ceros.
2. Activar `InventoryStockKafkaRelay` y su scheduler. El relay publica pendientes con clave
   `productId`; un broker caído deja las filas pendientes y no modifica saldos ni pedidos.
3. Arrancar el consumidor de Catálogo (`catalog-service-stock`) con el topic
   `inventory.stock-levels`. La proyección actualiza `availableStock` y `stockVersion` en una sola
   operación y solo con versión mayor.
4. Retirar el escritor HTTP antes de dar el corte por terminado: `PUT /internal/catalog/stock`
   responde 401 sin JWT y 403 con cualquier audiencia aceptada, incluida SERVICE. No queda ningún
   `CatalogStockClient` ni `StockProjectionAdapter`.
5. Confirmar que el flujo de confirmación ya no escribe `order_confirmation_outbox`; la tabla se
   conserva con su histórico y `OrderConfirmed` sigue en `outbox_event`.

## Replay

1. Anotar los offsets finales de `inventory.stock-levels` y el estado de la proyección
   (`availableStock` y `stockVersion` por producto, más las fichas cacheadas).
2. Parar el contenedor del listener de stock y reiniciar el grupo `catalog-service-stock` desde el
   principio. Los duplicados y los valores viejos se descartan por `stockVersion`.
3. Consumir hasta los offsets anotados y comparar: disponibilidad, versión, resto del producto y
   fichas cacheadas no cambian.

## Reconstrucción desde el topic compactado

1. Exportar, solo desde Catálogo, la disponibilidad y `stockVersion` de los productos existentes.
2. Reinicializar esos dos campos y las cachés de fichas.
3. Reproducir únicamente el último registro retenido de cada producto en un topic de prueba
   compactado, incluidos los agotados (`available: 0`).
4. Comparar con la exportación: deben coincidir exactamente, sin consultar Inventario y sin
   modificar pedidos, precios, reseñas ni ventas.

Medición local de `StockLevelReplayIT` (PostgreSQL, MongoDB, Redis y Kafka de Testcontainers, sin
caché de resultados): replay con el grupo de stock parado y reanudado desde el principio, 0,75 s;
reconstrucción desde el topic compactado, 0,80 s; último saldo con cero, 1,70 s.

## Prueba de punta a punta del stock

Hecha en el paso 8 (tabla de arriba): pedidos creados y cancelados por el gateway, productores y consumidores
drenados, fichas con el saldo de Inventario y ninguna escritura HTTP de stock.
