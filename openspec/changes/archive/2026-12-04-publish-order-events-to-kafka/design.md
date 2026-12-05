# Design

## Context

Ver `proposal.md` para la motivación y `specs/order-event-publication/spec.md` para el contrato de comportamiento.

Evidencias revisadas:

- `OrderEventsAdapter` escribe `outbox_event` con `OrderEventMapper`, que produce JSON interno con tipo `order.*.v1` (no el sobre de integración). Además conserva el outbox de confirmación HTTP (`order_confirmation_outbox`) y el evento Spring de cancelación. Se instancia en `OrderingConfiguration` con `ApplicationEventPublisher` + `JdbcTemplate`.
- `OrderConfirmed` lleva hoy `List<UUID> productIds`, no líneas ni cantidades, y `fixedAmount` anulable. `OrderCancelled` sí lleva `List<OrderLine> lines`. `Order.registerPayment` ya dispone de las líneas.
- `settle()` (`OrderPaymentPhasesService`) obtiene `fixedAmount` con `orElseThrow`, así que una confirmación nueva nunca llega con importe nulo; el null es solo histórico/legado.
- `outbox_event` se crea en V12; V13 importa snapshots de pedidos antiguos con `event_type='order.imported.v1'`. Las proyecciones del ADR 0018 leen `payload` por ids ascendentes con checkpoints independientes.
- Kafka, `testcontainers-kafka`, `json-schema-validator` y Awaitility ya están en `pom.xml`; `TestcontainersConfiguration` ya expone `KafkaContainer` `apache/kafka:4.2.1` con `@ServiceConnection` y el bloqueo entre suites. El topic lo declara `OrderEventsKafkaConfiguration`.
- `ScheduledConfirmationRelay` y `ConfirmationRelayConfiguration` muestran el patrón de relay programado existente: `@Scheduled(fixedDelayString=...)` con un `Runnable` delegado.
- `SchemaIT` fija la versión de Flyway en `"14"`; `OrderEventMigrationIT` comprueba las columnas exactas de `outbox_event` y debe ampliarse.

## Goals / Non-Goals

**Goals:** traducir el evento de dominio al contrato dentro del adaptador de eventos, persistir identidad y mensaje en la transacción del pedido, publicar por Kafka con orden por pedido y entrega al menos una vez, y cubrir el productor con tests de integración reales sin cambiar la API ni los lectores.

**Non-Goals:** consumir o deserializar en ordering; DLT; mover las proyecciones a Kafka; publicar reembolsos; retirar el relay HTTP; tocar `catalog-service`; modificar contratos de `api/events/`.

## Decisions

### 1. `OrderConfirmed` lleva líneas, no solo identificadores

`OrderConfirmed` pasa a ser `(orderId, List<OrderLine> lines, aggregateVersion, occurredAt, fixedAmount)`, con `List.copyOf` en el constructor compacto, igual que `OrderCancelled`. `Order.registerPayment` rellena `lines.stream().map(OrderLine::productId).toList()` sustituido por `lines` directamente.

Los dos consumidores actuales derivan los identificadores de las líneas:

- `OrderEventsAdapter.append(OrderConfirmed)` construye hoy `UUID[] ids` de `productIds()` para el outbox de confirmación. Pasa a `event.lines().stream().map(OrderLine::productId).toArray(UUID[]::new)`. El `order_confirmation_outbox` resultante es idéntico.
- `OrderEventMapper.confirmed(OrderConfirmed)` escribe el array `productIds` en el payload interno. Pasa a recorrer `event.lines()` para emitir los mismos `productId`. El `payload` de `outbox_event` no cambia: las proyecciones siguen leyendo exactamente lo de antes.

Alternativa descartada: enriquecer en el adaptador leyendo `order_lines` de la base de datos. La persona lo rechazó: el evento debe ser autosuficiente y el adaptador solo traduce. El cambio de firma es interno de Java, no un cambio de contrato externo.

### 2. Un solo mapper de infraestructura para el sobre de integración

Se añade un mapper (clase final, métodos estáticos, sin estado) en `ordering.infrastructure.adapters.out.events` que, a partir de cada evento de dominio, produce el `message` del contrato de `api/events/`:

| Evento de dominio | `message.type` | `payload` |
|---|---|---|
| `OrderPlaced` | `OrderPlaced` | `customerId`, `customerName`, `placedAt`, `lines` con `productId`, `quantity`, `productName` |
| `OrderPaymentStarted` | `OrderPaymentStarted` | `fromStatus`, `toStatus=PAYING` |
| `OrderPaymentAbandoned` | `OrderPaymentAbandoned` | `fromStatus`, `toStatus=PENDING` |
| `OrderConfirmed` | `OrderConfirmed` | `fromStatus=PAYING`, `toStatus=PAID`, `lines` con `productId` y `quantity`, `fixedAmount` |
| `OrderCancelled` | `OrderCancelled` | `fromStatus`, `toStatus=CANCELLED`, `lines` con `productId` y `quantity` |
| `OrderRefunded` | — | sin `message` (paso 10) |

El sobre es `eventId`, `type`, `version=1`, `occurredAt`, `orderId`, `aggregateVersion` y `payload`. `fixedAmount` se escribe como número decimal que conserva la escala (`25.30`), no como `double`; `quantity` como entero. `occurredAt` y `aggregateVersion` se toman del evento; el contrato no exige `eventId` igual a nada del dominio: se genera una vez y se conserva.

Alternativa descartada: serializar el evento de dominio directamente. No coincide con el sobre y carece de líneas/cantidades, como ya documentó `define-order-events-contract`.

### 3. Identidad de integración estable, generada al persistir

`event_id` es un UUID generado una única vez en el adaptador (por evento de dominio) y guardado en la columna `event_id` junto al `message`. El relay lo reutiliza en todos los reintentos; nunca se regenera por envío. Para un mismo evento del historial (mismo `id` de `outbox_event`), `event_id` es estable. El broker no impone idempotencia; la entrega es al menos una vez y los consumidores deducen duplicados por `eventId`.

Alternativa descartada: generar `event_id` en el relay en cada envío. Rompería la deduplicación y la estabilidad exigida por el contrato (`eventId` conservado en reintentos/replay).

### 4. Migración V15 aditiva que marca el histórico como publicado

`V15__order_event_publication.sql` añade a `outbox_event`:

- `event_id uuid NOT NULL DEFAULT gen_random_uuid()`: da valor a las filas existentes (creación e importadas de V13).
- `message jsonb`: el sobre de integración; null para históricos y reembolsos nuevos.
- `published_at timestamptz`: null para pendiente/refunded nuevo; `now()` para histórico.

A continuación actualiza las filas existentes con `published_at = now()`. No se toca `payload`: las proyecciones del ADR 0018 lo siguen leyendo. Las filas históricas quedan con `message` null y `published_at` no null, de modo que el relay no las reclama (reclama solo `message IS NOT NULL AND published_at IS NULL`).

Nuevas inserciones: el adaptador escribe `event_id` y `message` explícitamente; `published_at` queda null. Los reembolsos nuevos se insertan con `event_id` y `message` null.

`SchemaIT` espera Flyway `"14"` y `OrderEventMigrationIT` fija las columnas exactas: ambas se actualizan (la primera es un archivo protegido, ver proposal). Se añade un test de migración con base aislada hasta V14, datos de pedidos con y sin eventos previos, migración a V15 y comprobación de que el histórico queda publicado y las columnas nuevas existen.

Alternativa descartada: re-publicar el histórico al topic. Violaría el no-replay del enunciado y el orden con eventos nuevos del mismo pedido.

### 5. El relay mantiene la transacción y el bloqueo durante el envío

`OutboxKafkaRelay` (en `ordering.infrastructure.adapters.out.messaging`, empaquetado privado salvo lo que ensambla `config`) recibe `ProducerFactory<String, JsonNode>` y `TransactionTemplate`, y crea su propio `KafkaTemplate<String, JsonNode>`. El ciclo por pasada:

1. Abre una transacción y reclama un lote acotado de pendientes con `FOR UPDATE SKIP LOCKED`, leyendo `id`, `event_id`, `aggregate_id`, `aggregate_version` y `message`, ordenado por `aggregate_id`, `aggregate_version`, `id`. La consulta excluye una versión si existe otra pendiente de versión menor del mismo `aggregate_id` (subconsulta `NOT EXISTS`).
2. Sin cerrar la transacción, envía cada mensaje con clave `orderId` (el `aggregate_id`) y valor el `JsonNode` del `message`, esperando la confirmación del envío.
3. En la misma transacción, marca `published_at = now()` y confirma.

"Pendiente" significa `message IS NOT NULL AND published_at IS NULL`, tanto en la reclamación como en la subconsulta de exclusión: un reembolso (sin `message`) no es pendiente y no bloquea versiones posteriores del pedido.

Mantener la transacción y el bloqueo durante el envío es lo que hace útil a `SKIP LOCKED`: si se confirmara la reclamación antes de enviar, otra instancia podría reclamar la misma fila. Los timeouts del productor (5 s) acotan la transacción. Si el envío falla, se revierte y la fila queda pendiente.

La planificación reutiliza el patrón de `ScheduledConfirmationRelay`: un bean `@Scheduled` con intervalo configurable (`shop.order-events-relay.*`), delegando en un `Runnable` que ejecuta una pasada. En tests, `initial-delay` y `poll-delay` altos desactivan el scheduler y los IT invocan la pasada explícitamente.

Alternativa descartada: reclamar en una transacción corta, enviar fuera y marcar después (el patrón de `OrderConfirmationRelay`). Libera el lock al confirmar la reclamación y deja a `SKIP LOCKED` sin protección ante instancias concurrentes, así que no aplica aquí.

### 6. Productor con acks all, serializador Jackson y sin cabeceras de tipo

`config` declara el `ProducerFactory<String, JsonNode>` con el serializador de clave `StringSerializer` y el de valor `JacksonJsonSerializer`, y lo inyecta en `OutboxKafkaRelay`, que crea su `KafkaTemplate`. Las propiedades del productor (lista exacta en `proposal.md`) las añade la persona en `application.properties`: `acks=all`, sin cabeceras de tipo (`spring.json.add.type.headers=false`), idempotencia y `max.in.flight.requests.per.connection=1`. El valor es `JsonNode`, no una clase propia: no se envían cabeceras de tipo que obliguen al consumidor a conocer clases de ordering.

Alternativa descartada: `StringSerializer` para el valor enviando la cadena JSON ya guardada. Reutiliza menos la configuración estándar y obliga a manejar la serialización a mano; `JacksonJsonSerializer` sobre `JsonNode` conserva el contenido (incluida la escala del decimal) sin cabeceras.

### 7. Tests: integración real y contrato del productor

- Cuatro IT en `ordering` (PostgreSQL + Kafka reales de la base común), consumiendo con un `KafkaConsumer` de prueba: confirmar publica un registro con clave `orderId` y JSON válido contra el esquema; fallo de guardado tras save no publica nada; tres eventos del mismo pedido caen en la misma partición y en orden; Kafka no disponible (productor apuntando a un bootstrap inalcanzable, sin parar el contenedor compartido) deja el evento pendiente y el ciclo posterior con el productor del contexto lo publica con la misma identidad.
- Contrato del productor: test unitario que traduce los cinco eventos reales, los serializa con el mismo serializador y valida cada mensaje contra su esquema de `api/events/`, más el mantenimiento de los ejemplos existentes (`OrderEventsContractTest` sigue verde).
- Migración V15 (base aislada hasta V14) y concurrencia/repetición del relay (marca condicional, `event_id` estable).
- Caracterización y proyectores sin cambios: `OrderApiCharacterizationIT`, los `*IT` de proyecciones y los tests unitarios de dominio/adaptador de eventos deben pasar; se actualizan solo los que cambian de firma (`OrderConfirmed`).

### Reglas de arquitectura

Dependencias entre módulos que comprobará ArchUnit (nuevo `OrderingKafkaArchitectureTest`, añadido por una persona):

- `KafkaTemplate` (y el envío Kafka) solo en `ordering.infrastructure.adapters.out.messaging`; `config` declara el `ProducerFactory` y lo inyecta, y el relay crea su `KafkaTemplate`.
- `ordering.domain` y `ordering.application` sin `org.apache.kafka..` ni `org.springframework.kafka..`: se apoyan en `domain_is_free_of_frameworks` y `application_is_free_of_frameworks` ya existentes.
- El relay es un adaptador de salida autocontenido; no depende de otros adaptadores (`adapters_do_not_know_each_other`).
- Sin dependencias nuevas entre contextos (ADR 0013/0014): la publicación sale por Kafka, no por puertos ni tablas de otro módulo. `ContextMapTest`, `ModuleBoundariesTest` y `TableOwnershipTest` no se modifican.

## Risks / Trade-offs

- [Reenvío si el commit falla tras enviar] → el bloqueo evita que dos instancias reclamen la misma fila, pero Kafka no comparte la transacción: si falla el commit después del envío, la fila se vuelve a reclamar y reenviar con el mismo `event_id` (al menos una vez); los consumidores deducen por `eventId`. Documentado en `docs/events.md`.
- [Orden por pedido se garantiza en la consulta] → la subconsulta `NOT EXISTS` evita adelantar versiones y define "pendiente" con `message` y `published_at`; el lock retenido durante el envío evita reclamaciones concurrentes. Un envío en curso no bloquea versiones de otros pedidos.
- [Transacción retenida durante el envío] → acotada por los timeouts del productor (5 s); Kafka es local y rápido en el laboratorio.
- [Relay y proyecciones compiten por el mismo outbox] → el relay solo añade `message`/`published_at`; las proyecciones siguen leyendo `payload` y sus checkpoints, sin ver las columnas nuevas.
- [Histórico sin `message`] → nunca se reclama; si el paso 9 necesita replay desde el topic, se resolverá en su change (ya aceptado en `define-order-events-contract`).
- [Kafka suma coste de arranque en la base común] → reutiliza el `KafkaContainer` ya existente y el lock de suites; los IT nuevos no añaden contextos ni contenedores propios.
- [Archivos protegidos] → `application*.properties`, la regla ArchUnit nueva y `SchemaIT` los edita una persona (proposal); el agente no los toca y se detiene si aparece otra necesidad.

## Migration Plan

1. Revisión humana de artefactos y apertura de las rutas protegidas (`application.properties`, `application-test.properties`, `OrderingKafkaArchitectureTest`, `SchemaIT`).
2. Migración V15 (aditiva) y código nuevo que escribe `event_id`/`message`. Desplegar de forma atómica (un único desplegable); las columnas son aditivas y el código anterior no existirá tras el despliegue.
3. Tests unitarios del evento/mapper/adaptador y los cuatro IT + contrato + migración + concurrencia con Kafka real. La persona ejecuta además `verify-quality.sh --full`.
4. Documentar en `docs/events.md` y `AGENTS.md`; actualizar `workspace.dsl` (relación de publicación desde Pedidos a Kafka) y regenerar diagramas.
5. Rollback: revertir código y deshabilitar el relay por configuración; conservar V15 (aditiva, inofensiva) y el relay HTTP intacto. No borrar datos ni usar `down -v`.

## Open Questions

Ninguna: el origen del importe y de las cantidades quedó resuelto por la persona (el evento, no la base de datos).
