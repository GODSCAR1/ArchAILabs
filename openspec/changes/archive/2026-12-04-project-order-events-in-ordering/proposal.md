# Proposal

## Why

ordering-service mantiene sus vistas de CQRS (`order_summaries`, `order_details` y `daily_sales`) leyendo el outbox `outbox_event` con un checkpoint propio por proyección y un margen de antigüedad de 2 segundos. Desde los changes `define-order-events-contract`, `publish-order-events-to-kafka` y `publish-order-refunded-event`, esos mismos eventos se publican en `ordering.order-events`; las proyecciones siguen leyendo el outbox con su maquinaria de checkpoint y fallos (`projection_checkpoint`, `projection_failure`). Hay que cambiarles el transporte a Kafka sin tocar los proyectores, y retirar la maquinaria de checkpoint y de margen de antigüedad.

## What Changes

- Sustituir los tres runners `@Scheduled` (`OrderSummaryProjectionRunner`, `OrderDetailProjectionRunner`, `DailySalesProjectionRunner`) por tres `@KafkaListener` en `ordering.infrastructure.adapters.in.messaging`, uno por grupo de consumidores: `order-summary-projector`, `order-detail-projector` y `daily-sales-projector`. Cada listener traduce el mensaje de integración a `OrderProjectionEvent` y llama al puerto del proyector que ya existe (`ProjectOrderSummary`, `ProjectOrderDetail`, `ProjectDailySales`), sin cambiarlos.
- Cada grupo arranca desde el principio del topic (`auto-offset-reset: earliest`): reaplicar eventos ya proyectados es inofensivo por el filtro de versión (resumen y detalle) y por la idempotencia por pedido + agregación conmutativa (ventas diarias).
- Un mapper nuevo (mensaje de integración → `OrderProjectionEvent`) que traduce los seis tipos según la tabla "Correspondencia con las proyecciones" de `docs/events.md`, con test unitario por tipo, incluido `OrderRefunded`. Ningún proyector cambia.
- Errores con veneno e infraestructura separados: la deserialización fallida y el rechazo de proyección (`OrderProjectionRejectedException`) van a `ordering.order-events-dlt` sin reintentos; cualquier otro fallo (p. ej. Mongo caído) se reintenta con `ExponentialBackOff` sin límite de tiempo transcurrido (intervalo máximo 30 s, por debajo de `max.poll.interval.ms`) y nunca va al DLT. ordering declara el `NewTopic` del DLT.
- Una pasada legada (`LegacyOrderProjectionPass`, bean que existe siempre con un método público `run()` que devuelve cuántos eventos rechazó) que procesa solo las filas del outbox con `message` nulo reutilizando `OrderProjectionPayloadMapper`; sin `@Scheduled`, sin checkpoint, sin margen de antigüedad y sin endpoints. La propiedad `shop.projections.legacy-rebuild-on-startup` dispara la pasada al arrancar mediante un `ApplicationRunner` condicional aparte.
- Sin migración: `projection_checkpoint` y `projection_failure` dejan de leerse y escribirse pero NO se eliminan (expandir-contraer; el DROP va en un change posterior). Durante el despliegue pueden convivir runners viejos y listeners nuevos escribiendo las mismas vistas: es inofensivo por el filtro de versión (resumen y detalle) y por la idempotencia por pedido (ventas diarias).

## Capabilities

### New Capabilities

Ninguna.

### Modified Capabilities

- `order-read-models`: el consumo recuperable y la reconstrucción de las vistas de resumen y detalle pasan del outbox con checkpoint al topic con grupos de consumidores, con la pasada legada y la condición de fuentes disjuntas.
- `daily-sales`: el diagnóstico seguro de confirmaciones incompletas y la recuperación/progreso independiente pasan del checkpoint y la incidencia durable al topic de fallos (o al log en la pasada legada), con la pasada legada y la condición de fuentes disjuntas.

## Non-goals

- No tocar los proyectores (`OrderSummaryProjector`, `OrderDetailProjector`, `DailySalesProjector`) ni sus índices ni sus mappers de Mongo.
- No tocar el productor (`OutboxKafkaRelay`, `OrderEventsAdapter`, el contrato de `api/events/`) ni `docs/events.md` en este change.
- No migrar ni borrar tablas: `projection_checkpoint` y `projection_failure` siguen existiendo; el DROP es de un change posterior.
- No backfill hacia el topic ni tipo `OrderImported` nuevo.
- No añadir endpoints nuevos para disparar la reconstrucción.
- No cambiar los ITs de migración (`OrderReadModelMigrationIT`, `DailySalesCheckpointMigrationIT`) ni `SchemaIT`.

## Impact

Solo ordering-service (`src/main/java/com/codeja/master_acdc/ordering/` y sus tests en `src/test/java/com/codeja/master_acdc/ordering/`). La API HTTP de pedidos no cambia; no se añaden endpoints. Kafka, el `KafkaContainer` de test y el productor ya existen en la base común.

Los escenarios de la Sección 36 (duplicado, desorden, parada y reconstrucción) conservan sus `@DisplayName` y aserciones; solo cambia el estímulo (al topic) y la espera (lag 0 de los grupos). Los casos de checkpoint, margen y `projection_failure` se reescriben como su equivalente con DLT o se retiran (listado en `tasks.md`).

### Intervenciones humanas en archivos protegidos

Prerrequisitos externos a las tareas del agente, no autorizaciones para editarlos. Rutas relativas a la raíz del repositorio:

| Archivo | Cambio exacto solicitado a la persona |
|---|---|
| `src/main/resources/application.properties` | Añadir las propiedades de consumidor de Kafka para los tres grupos (`spring.kafka.consumer.group-id` por grupo: `order-summary-projector`, `order-detail-projector`, `daily-sales-projector`; `auto-offset-reset=earliest`; `key-deserializer=StringDeserializer`; `value-deserializer=ErrorHandlingDeserializer` con `spring.deserializer.value.delegate.class=JacksonJsonDeserializer`; `spring.json.value.default.type` para el mensaje de ordering y `spring.json.use.type.headers=false`), y la propiedad de la pasada legada (`shop.projections.legacy-rebuild-on-startup`, por defecto `false`). Los grupos son fijos; los tests los heredan. |
| `src/test/resources/application-test.properties` | Quitar `shop.projections.enabled`, `shop.projections.initial-delay` y `shop.projections.poll-delay` (el scheduler ya no existe) y añadir `shop.projections.legacy-rebuild-on-startup=false` (los tests que la prueban invocan la pasada explícitamente, no al arrancar el contexto compartido). Los tres grupos de consumidores siguen fijos (heredados de `application.properties`): no se ponen únicos por prueba. El aislamiento es por identificadores únicos por test (`orderId`/`productId`) y, para ventas diarias, por una fecha `occurredAt` única por test. Los relays conservan `initial-delay=PT1H` y `poll-delay=PT1H` (los tests ejecutan pasadas explícitas). |
| Configuración del `DefaultErrorHandler` y del DLT | Declarar el `NewTopic` `ordering.order-events-dlt` (6 particiones, `replicas=1`) y el bean `DefaultErrorHandler` con `DeadLetterPublishingRecoverer` (KafkaTemplate con `DelegatingByTypeSerializer`: byte[] → `ByteArraySerializer`, resto → `JacksonJsonSerializer`) y `addNotRetryableExceptions(OrderProjectionRejectedException.class)` (la deserialización fallida ya es fatal por defecto). Backoff `ExponentialBackOff` con `maxInterval=30s` y sin `maxElapsedTime`: los fallos de infraestructura se reintentan indefinidamente y NUNCA van al DLT; el veneno va al DLT sin reintentos. En una `@Configuration` de ordenación. |
| `src/test/java/com/codeja/master_acdc/IntegrationTest.java` | Reescribir `awaitOrderProjections()` como "pasada del relay + pasada legada (`LegacyOrderProjectionPass.run()`) + esperar lag 0 de los tres grupos" (las filas de `outbox_event` sin `message` nunca llegan al topic y solo las proyecta la pasada legada); retirar el sembrado de checkpoints de `resetProjectionStores()` y el uso de `projectionControl`/`OrderProjectionControl`. |
| Regla de ArchUnit | Añadir en `OrderingKafkaArchitectureTest` (o un test nuevo de `architecture/`) la regla `@KafkaListener` solo en clases de `com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging..`, sin relajar las dos reglas existentes. |
| `verify-quality.sh` | Si cambia la lista de ITs de CQRS (bloque `--full`), actualizarla. Solo la edita una persona. |

No se necesitan cambios de migración, `SchemaIT`, `pom.xml`, ADR ni mapa de contextos. Si aparece otra necesidad, apply debe detenerse y pedir decisión.
