# Eventos de Pedidos

Contrato de integración versionado de los eventos de Pedidos, su topic y la correspondencia con
las proyecciones del ADR 0018. La decisión sobre datos personales está en el
[ADR 0019](adr/0019-datos-personales-en-eventos-de-pedidos.md).

## Topic

| Topic | Clave | Productor | Particiones | Retención | Consumidores previstos | Tipos |
|---|---|---|---|---|---|---|
| `ordering.order-events` | `orderId` | ordering-service | 6 | `retention.ms=-1`, `retention.bytes=-1`, `cleanup.policy=delete`, sin compactación | catalog-service (futuro) y proyecciones internas de ordering (futuro) | cinco tipos de esta versión |

La declaración vive en
`src/main/java/com/codeja/master_acdc/ordering/infrastructure/config/OrderEventsKafkaConfiguration.java`.
No declara `ordering.order-events-dlt`: el dead letter topic es responsabilidad de catalog-service
en otro change.

En Compose, ordering-service usa `SPRING_KAFKA_BOOTSTRAP_SERVERS=kafka:19092` (listener interno).
Desde el IDE se usa el listener externo `SPRING_KAFKA_BOOTSTRAP_SERVERS=localhost:9092`, publicado
solo en loopback por `compose.local.yaml`.

## Publicación

El historial `outbox_event` es la fuente de publicación. Cada fila guarda el `payload` interno que
leen las proyecciones del ADR 0018 y, desde la migración V15, tres columnas de integración:

| Columna | Contenido |
|---|---|
| `event_id` | UUID estable de la identidad de integración, generado una sola vez al persistir el evento. |
| `message` | Sobre completo del contrato; `null` en filas históricas y en reembolsos. |
| `published_at` | Momento en que el relay recibió la confirmación del broker; `null` mientras está pendiente. |

`OrderEventsAdapter` traduce el evento de dominio al sobre en la misma transacción que confirma el
pedido. Una confirmación sin `fixedAmount` lanza una excepción y revierte la transacción. Los
reembolsos se conservan con su `event_id` y sin `message`: no se publican en esta versión.

`OutboxKafkaRelay` reclama pendientes con `message IS NOT NULL AND published_at IS NULL` usando
`FOR UPDATE SKIP LOCKED`, excluye una versión mientras otra anterior del mismo pedido siga
pendiente, envía con clave `orderId` y espera la confirmación antes de marcar `published_at` en la
misma transacción. El reembolso sin `message` no es pendiente y no bloquea versiones posteriores.

La entrega es **al menos una vez**. `event_id` no cambia entre reintentos, pero un fallo después del
envío y antes del commit puede reenviar el mismo mensaje; los consumidores deducen duplicados por
`eventId`. El histórico anterior a V15 queda marcado como publicado y no se reenvía.

Las propiedades del productor (`acks=all`, `JacksonJsonSerializer`, sin cabeceras de tipo,
idempotencia y `max.in.flight.requests.per.connection=1`) viven en `application.properties`.

## Tipos y archivos

Cada tipo tiene un JSON Schema draft 2020-12 y un ejemplo en `api/events/`. Los esquemas son
autónomos: no hay un sexto esquema compartido ni referencias remotas.

| Tipo de integración | Esquema | Ejemplo |
|---|---|---|
| OrderPlaced | `order-placed.v1.schema.json` | `order-placed.v1.example.json` |
| OrderPaymentStarted | `order-payment-started.v1.schema.json` | `order-payment-started.v1.example.json` |
| OrderPaymentAbandoned | `order-payment-abandoned.v1.schema.json` | `order-payment-abandoned.v1.example.json` |
| OrderConfirmed | `order-confirmed.v1.schema.json` | `order-confirmed.v1.example.json` |
| OrderCancelled | `order-cancelled.v1.schema.json` | `order-cancelled.v1.example.json` |

El sobre requiere `eventId`, `type`, `version`, `occurredAt`, `orderId`, `aggregateVersion` y
`payload`. `version` es la versión del contrato y siempre vale 1; `aggregateVersion` identifica la
transición del pedido, no un offset. `OrderPlaced` tiene `aggregateVersion` 1; las transiciones
tienen un entero mayor que 1.

En las transiciones, `fromStatus` admite los seis estados actuales de `OrderStatus` (`PENDING`,
`PAYING`, `PAID`, `SHIPPED`, `CANCELLED` y `REFUNDED`) y `toStatus` fija el destino del tipo:
`PAYING`, `PENDING`, `PAID` o `CANCELLED`. `OrderConfirmed` y `OrderCancelled` llevan líneas no
vacías con `productId` y `quantity`; `OrderConfirmed` añade `fixedAmount`, decimal no negativo con
hasta dos decimales y diecisiete dígitos enteros.

## Datos personales

`customerId` y `customerName` de `OrderPlaced` son **datos personales**. Solo los necesitan las
proyecciones internas de ordering de resumen y detalle; ventas diarias no los usa. El futuro
`OrderEventMessage` de catalog-service no mapea `customerId` ni `customerName`, aunque eso no
impide que un consumidor autorizado reciba los bytes del topic.

El topic conserva esos datos de forma indefinida (`retention.ms=-1`) porque las vistas actuales los
guardan en su snapshot. Kafka no permite borrar un mensaje concreto de forma selectiva. Las
alternativas para producción son un topic interno separado del contrato público o el borrado
criptográfico (crypto-shredding); están documentadas en el ADR 0019 y no se implementan aquí.

## Correspondencia con las proyecciones

La adaptación futura, todavía no implementada, traduce el contrato a la entrada de los proyectores
existentes sin cambiar su resultado:

| Entrada de `OrderProjectionEvent` | Fuente de integración |
|---|---|
| `header.type` | Traducción explícita de los cinco tipos anteriores; necesaria para `DailySalesProjector`. |
| `header.orderId`, `aggregateVersion`, `occurredAt` | Campos homónimos del sobre, sin reinterpretar `version` ni usar offsets. |
| `status` | `PENDING` para la creación; `payload.toStatus` para las transiciones. |
| `snapshot` | Solo la creación: cliente, nombres, `placedAt` y líneas; `imported=false` derivado, sin exponerlo en el contrato. |
| `fixedAmount` | Decimal exacto de la confirmación; ausente en los otros tipos. |

`placedAt` coincide como instante con `occurredAt` y los productos no se repiten en las líneas. JSON
Schema no expresa esas dos relaciones; las comprueba el test de contrato y el futuro productor
deberá garantizarlas.

## Evolución

Los esquemas admiten campos adicionales para permitir evolución aditiva; los campos requeridos, sus
tipos y su nulabilidad se mantienen. Un cambio incompatible exige una versión nueva del contrato,
no modificar silenciosamente la v1.

El esquema valida la forma del evento; el agregado decide qué transiciones permite. Restringir los
orígenes por tipo duplicaría la máquina de estados y podría romper consumidores cuando cambien las
reglas del dominio. El enum de estados fija el vocabulario conocido: añadir un estado nuevo exige
revisar la evolución del contrato; permitir una transición nueva entre estados ya conocidos no
obliga a cambiar los esquemas.

## Pendientes antes de migrar las proyecciones

Estos cinco tipos no bastan por sí solos para reconstruir todo el histórico:

- Los pedidos importados no tienen un tipo de importación en esta versión.
- Los reembolsos (`OrderRefunded`) quedan para el paso 10.
- Las confirmaciones históricas incompletas pueden carecer de importe o de cantidades; su replay
  necesita una estrategia acordada antes del paso 9.

Tampoco se incluyen en esta entrega los consumidores, el DLT, el replay histórico completo, la
publicación de reembolsos ni la migración de las proyecciones a Kafka. La serialización de eventos
reales, el relay del outbox y el contrato del productor sí están cubiertos por los tests.
