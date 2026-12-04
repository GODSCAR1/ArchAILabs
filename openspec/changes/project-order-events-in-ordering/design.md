# Design

## Context

Ver `proposal.md` para la motivación. Hoy las proyecciones de ordering (`order_summaries`, `order_details`, `daily_sales`) se alimentan del outbox: `OrderSummaryProjectionRunner`/`OrderDetailProjectionRunner`/`DailySalesProjectionRunner` (`@Scheduled`) → `TransactionalOrderProjectionBatch` → `OrderProjectionProcessorAdapter`, que lee `outbox_event` con `id > checkpoint`, margen `created_at < now() - 2s`, reclama `projection_checkpoint` con `FOR UPDATE SKIP LOCKED`, mapea con `OrderProjectionPayloadMapper` y registra fallos en `projection_failure`. El outbox ya se publica a `ordering.order-events` (changes previos). Este change cambia el transporte de las proyecciones a Kafka sin tocar los proyectores.

El payload interno del outbox (`type` = `order.placed.v1`, `order.imported.v1`, …) no coincide con el sobre de integración (`type` = `OrderPlaced`, …); por eso hace falta un mapper nuevo. El topic no contiene los eventos anteriores a V15 (su `message` es nulo), ni importaciones ni reembolsos anteriores al paso 10; la pasada legada los cubre.

## Goals / Non-Goals

**Goals:** sustituir los tres runners por tres `@KafkaListener` (uno por grupo), traducir el mensaje de integración a `OrderProjectionEvent` sin cambiar los proyectores, manejar errores con DLT como catalog-service, y cubrir el histórico fuera del topic con una pasada legada única disparada por propiedad.

**Non-Goals:** cambiar los proyectores ni sus mappers de Mongo; migrar o borrar `projection_checkpoint`/`projection_failure` (DROP en un change posterior); backfill al topic ni tipo `OrderImported`; añadir endpoints; cambiar el productor ni `docs/events.md`.

## Decisions

### 1. Tres listeners, un mapper compartido

Tres clases finales en `ordering.infrastructure.adapters.in.messaging`, una por grupo:

| Listener | Grupo | Puerto que invoca |
|---|---|---|
| `OrderSummaryProjectionListener` | `order-summary-projector` | `ProjectOrderSummary.project` |
| `OrderDetailProjectionListener` | `order-detail-projector` | `ProjectOrderDetail.project` |
| `DailySalesProjectionListener` | `daily-sales-projector` | `ProjectDailySales.project` |

Cada método `@KafkaListener(topics = "ordering.order-events", groupId = …)` recibe el mensaje, lo traduce con `OrderProjectionEventMapper` y llama al puerto. Sin transacción (cada actualización Mongo es atómica; el offset lo confirma el contenedor). Alternativa descartada: un listener con tres métodos; separa peor los grupos y su test.

### 2. El mensaje del consumidor mapea los datos que las vistas necesitan

`OrderEventMessage` (record package-private en `adapters.in.messaging`) deserializa el sobre completo: `eventId`, `type` (String), `version` (int), `occurredAt`, `orderId`, `aggregateVersion` y `payload`. A diferencia del de catalog-service, su `payload` sí mapea `customerId`, `customerName`, `placedAt`, `productName` por línea y `fixedAmount` (decimal anulable): los necesitan las vistas de resumen y detalle (ADR 0019). Ventas diarias no los usa.

`type` es `String` (no enum) para que un tipo futuro desconocido se ignore en lugar de romper la deserialización. Los campos opcionales son anulables con `@Nullable`; `fixedAmount` se mapea como `BigDecimal` y se convierte a `toPlainString()` para `OrderProjectionEvent.fixedAmount`.

### 3. Mapper de integración a `OrderProjectionEvent`

`OrderProjectionEventMapper` (clase final, métodos estáticos, sin estado) traduce el sobre a `OrderProjectionEvent` según "Correspondencia con las proyecciones" de `docs/events.md`:

| `type` de integración | `header.type` interno | `status` | `snapshot` | `fixedAmount` |
|---|---|---|---|---|
| `OrderPlaced` | `order.placed.v1` | `PENDING` | cliente, nombre, `placedAt`, líneas (`productId`, `quantity`, `productName`), `imported=false` | ausente |
| `OrderPaymentStarted` | `order.payment-started.v1` | `toStatus` (`PAYING`) | — | ausente |
| `OrderPaymentAbandoned` | `order.payment-abandoned.v1` | `toStatus` (`PENDING`) | — | ausente |
| `OrderConfirmed` | `order.confirmed.v1` | `toStatus` (`PAID`) | — | `payload.fixedAmount` (anulable) |
| `OrderCancelled` | `order.cancelled.v1` | `toStatus` (`CANCELLED`) | — | ausente |
| `OrderRefunded` | `order.refunded.v1` | `toStatus` (`REFUNDED`) | — | ausente |

Validaciones equivalentes a `OrderProjectionPayloadMapper`: `version == 1` (si no, rechazo no reintentable → DLT); creación con `aggregateVersion == 1`, líneas no vacías, sin producto repetido y `occurredAt == placedAt`; transiciones con `aggregateVersion >= 2`. El `type` interno es el que ya esperan los proyectores (p. ej. `DailySalesProjector` compara con `order.confirmed.v1`).

### 4. Idempotencia y desorden: dos mecanismos, ninguno cambia

Cada grupo arranca desde `earliest`; reaplicar es inofensivo:

- **Resumen y detalle**: filtro `version < aggregateVersion`, snapshot completado una sola vez (`snapshotComplete`) e historial con `$addToSet`.
- **Ventas diarias**: ignora todo tipo que no sea `order.confirmed.v1`; contribución idempotente por `_id = orderId` con `setOnInsert`; total del día recalculado con `count + sum` conmutativo entre pedidos y entre fuentes.

Verificado contra los tests de desorden de la Sección 36 (`OrderProjectorSupport` para resumen/detalle y `DailySalesProjectorIT` para ventas diarias): los tres proyectores toleran desorden y reordenamiento entre fuentes. No cambia ningún proyector.

### 5. Fuentes disjuntas

Una fila de `outbox_event` tiene `message` no nulo (→ publicada en el topic) o `message` nulo (→ fuera del topic), nunca ambas. La pasada legada procesa solo `message IS NULL`; el listener solo lo que llega del topic. Disjuntas y completas: no hay solapamiento, así que el orden entre pasada legada y topic da igual. Un test lo comprueba con un pedido que tiene un evento en cada fuente.

### 6. La pasada legada no guarda estado

`LegacyOrderProjectionPass` (en `adapters.in.projection`, junto a `OrderProjectionPayloadMapper`) es un bean que existe siempre, con un método público `int run()` que procesa todas las filas con `message IS NULL` y devuelve cuántos eventos rechazó. Página por `id` dentro de la ejecución (una variable local `lastId` que avanza, sin persistir el progreso) las filas con `message IS NULL` ordenadas por `id`, en lugar de cargar todas las filas de una vez; las mapea con `OrderProjectionPayloadMapper` y aplica a los tres proyectores. Un evento rechazado (payload ilegible o `OrderProjectionRejectedException`) se registra en el log con el identificador y el código saneado. No usa la tabla `projection_failure` ni ninguna otra, ni checkpoint ni margen de antigüedad ni `@Scheduled`.

La propiedad `shop.projections.legacy-rebuild-on-startup` (por defecto `false`) solo controla un disparador aparte: un `ApplicationRunner` condicional que llama a `run()` al arrancar. `awaitOrderProjections()` (reescrito en `IntegrationTest` por una persona) usa el mismo `run()`: pasada del relay + pasada legada + esperar lag 0 de los tres grupos.

`OrderProjectionEnvelope` se simplifica a `(UUID orderId, int version, String type, String payload, Instant occurredAt)`: se retiran `id` y `eligible`, que solo usaba el procesador de checkpoint. `OrderProjectionPayloadMapper` y `OrderProjectionJson` no cambian.

### 7. Errores: veneno al DLT, infraestructura se reintenta

Se separa el veneno de la infraestructura:

- **Veneno (no reintentable → DLT inmediato)**: la deserialización fallida (`DeserializationException`) y el rechazo de proyección (`OrderProjectionRejectedException`: importe ausente o inválido, `version != 1`, snapshot inválido). Van a `ordering.order-events-dlt` sin reintentos y no bloquean la partición.
- **Infraestructura (reintentable → nunca DLT)**: cualquier otra excepción (p. ej. Mongo no disponible) se reintenta con `ExponentialBackOff` sin límite de tiempo transcurrido y con intervalo máximo 30 s (por debajo de `max.poll.interval.ms`, 5 min por defecto), y NUNCA va al DLT: bloquear la partición mientras el almacén está caído es lo correcto. Si el DLT no acepta un mensaje venenoso, el offset no se confirma y el evento se reprocesa.

Configuración: `ErrorHandlingDeserializer` con delegate `JacksonJsonDeserializer`; `DefaultErrorHandler` con `DeadLetterPublishingRecoverer` (KafkaTemplate con `DelegatingByTypeSerializer`: byte[] → `ByteArraySerializer`, resto → `JacksonJsonSerializer`) y `addNotRetryableExceptions(OrderProjectionRejectedException.class)`; backoff `ExponentialBackOff` con `maxInterval=30s` y sin `maxElapsedTime`. ordering declara el `NewTopic` con la misma configuración que catalog (6 particiones, `replicas=1`). La `@Configuration` que declara el DLT y el `DefaultErrorHandler` la aplica una persona (archivo protegido).

### 8. Qué se retira

`OrderSummaryProjectionRunner`, `OrderDetailProjectionRunner`, `DailySalesProjectionRunner`, `OrderProjectionProcessorAdapter`, `TransactionalOrderProjectionBatch` y los puertos `OrderProjectionBatch`/`OrderProjectionProcessor`; el margen de antigüedad; la lectura/escritura de `projection_checkpoint` y `projection_failure`; y `CoordinatedOrderProjections`/`OrderProjectionControl` (el "pause" lo sustituye parar el contenedor del listener y el aislamiento de tests pasa a grupos únicos + lag 0). Las tablas `projection_checkpoint` y `projection_failure` y la fila `daily-sales` de `projection_checkpoint` permanecen (sin migración), así como `db/checks/daily_sales_checkpoint.sql`.

### 9. Tests

- **Unitario del mapper**: `OrderProjectionEventMapperTest` con un caso por tipo (incluido `OrderRefunded`), siguiendo la tabla de la decisión 3, más los rechazos (`version != 1`, creación sin `placedAt` coincidente o con líneas vacías/duplicadas, transición con `aggregateVersion < 2`). Los `@DisplayName` usan los nombres de escenario de la spec.
- **IT de la Sección 36 reescritos**: conservan `@DisplayName` y aserciones; cambia el estímulo (producir al topic y esperar lag 0 de los grupos) y la espera. Los casos de checkpoint, margen y `projection_failure` se retiran o reescriben como DLT (listado en `tasks.md`).
- **IT de fuentes disjuntas**: un pedido con un evento `message IS NULL` (legado) y otro en el topic; ejecutar la pasada legada y consumir; las vistas convergen sin duplicar.
- **IT de DLT**: mensaje no deserializable → DLT y el siguiente se proyecta; `version: 99` → DLT sin reintentos; rechazo (confirmación sin importe para ventas diarias) → DLT sin reintentos.
- **IT de reconstrucción manual**: vaciar `order_details`, reiniciar el grupo `order-detail-projector` a `earliest` y la pasada legada; y reprocesar sin vaciar (la vista no cambia).
- **IT de migración** (`OrderReadModelMigrationIT`, `DailySalesCheckpointMigrationIT`) y `SchemaIT`: **sin cambios**.

Los ITs conservan los nombres de clase que `verify-quality.sh` lista; si alguno debe renombrarse o borrarse, lo actualiza una persona.

### Reglas de arquitectura

Dependencias entre módulos que comprobará ArchUnit:

- `@KafkaListener` solo en clases de `com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging..` (regla nueva, añadida por una persona en `OrderingKafkaArchitectureTest` o un test nuevo).
- `KafkaTemplate` solo en `adapters.out.messaging` (existente).
- `domain`/`application` sin dependencias de `org.apache.kafka..` ni `org.springframework.kafka..` (existente `core_does_not_depend_on_kafka`).
- `adapters.in.messaging` depende solo de puertos de aplicación (existente `inbound_adapters_do_not_use_outbound_ports`).
- La pasada legada (`adapters.in.projection`) no usa `@KafkaListener` ni `KafkaTemplate`; lee el outbox con `JdbcTemplate` y llama a los puertos `ProjectOrderSummary`/`ProjectOrderDetail`/`ProjectDailySales`.

## Risks / Trade-offs

- [Entrega al menos una vez] → idempotencia de los proyectores absorbe duplicados; el offset se confirma solo tras aplicar.
- [Cohabitación runner/listener durante el despliegue] → inofensiva por el filtro de versión (resumen/detalle) y la idempotencia por pedido (ventas diarias); documentado en el plan de migración.
- [Pasada legada sin checkpoint] → no es reanudable: si se interrumpe, se vuelve a disparar por propiedad; es idempotente por el filtro de versión.
- [`projection_failure` con filas huérfanas] → la tabla queda sin escribirse; sus filas históricas no se leen; el DLT y el log la sustituyen. El DROP es de un change posterior (expandir-contraer).
- [Grupos con `earliest` en entornos que ya consumieron] → el grupo nuevo no tiene offsets y empieza desde el principio por diseño; en producción los grupos fijos no se reutilizan entre despliegues de versiones incompatibles.

## Migration Plan

1. Revisión humana de artefactos y apertura de rutas protegidas (proposal: `application.properties`, `application-test.properties`, config del `DefaultErrorHandler`/DLT, `IntegrationTest`, regla ArchUnit, `verify-quality.sh`).
2. Mapper nuevo + mensaje del consumidor + tres listeners, con el unitario del mapper.
3. Pasada legada + simplificación de `OrderProjectionEnvelope`, con su test.
4. Retirar runners, procesador, batch y control de pausa; retirar la lectura/escritura de checkpoint y `projection_failure`.
5. Reescribir los ITs de la Sección 36 (estímulo al topic + lag 0) y añadir los de DLT, fuentes disjuntas y reconstrucción manual.
6. Documentar la regla de `@KafkaListener` en el `AGENTS.md` de la raíz (sección "Eventos de Pedidos y relay Kafka").
7. Despliegue: conviven runners viejos y listeners nuevos escribiendo las mismas vistas (inofensivo: filtro de versión en resumen/detalle e idempotencia por pedido en ventas diarias). Rollback: revertir código; los runners viejos retoman desde su checkpoint congelado y se ponen al día de forma idempotente (por eso no se borran las tablas).

## Open Questions

Ninguna que afecte a specs, enfoque o tareas: los cinco puntos (historia fuera del topic, `projection_failure`, DLT compartido, espera determinista de ITs y reconstrucción manual) quedaron resueltos con la persona durante la propuesta.
