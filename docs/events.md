# Eventos de integración

Contrato de integración versionado de los eventos de Pedidos y de stock, sus topics y la
correspondencia con las proyecciones del ADR 0018. La decisión sobre datos personales está en el
[ADR 0019](adr/0019-datos-personales-en-eventos-de-pedidos.md); la publicación de stock en el
[ADR 0020](adr/0020-publicacion-de-stock-por-eventos.md).

## Topic

| Topic | Clave | Productor | Particiones | Retención | Consumidores previstos | Tipos |
|---|---|---|---|---|---|---|
| `ordering.order-events` | `orderId` | ordering-service | 6 | `retention.ms=-1`, `retention.bytes=-1`, `cleanup.policy=delete`, sin compactación | catalog-service (`catalog-service`) y proyecciones de ordering (`order-summary-projector`, `order-detail-projector`, `daily-sales-projector`) | ocho tipos de esta versión |

La declaración vive en
`src/main/java/com/codeja/master_acdc/ordering/infrastructure/config/OrderEventsKafkaConfiguration.java`.
`ordering.order-events-dlt` lo declaran sus consumidores con la misma configuración (catalog-service y,
desde el paso 9, las proyecciones de ordering en `OrderProjectionsConsumerConfiguration`).

En Compose, ordering-service usa `SPRING_KAFKA_BOOTSTRAP_SERVERS=kafka:19092` (listener interno).
Desde el IDE se usa el listener externo `SPRING_KAFKA_BOOTSTRAP_SERVERS=localhost:9092`, publicado
solo en loopback por `compose.local.yaml`.

## Publicación

El historial `outbox_event` es la fuente de publicación. Cada fila guarda el `payload` interno que
leen las proyecciones del ADR 0018 y, desde la migración V15, tres columnas de integración:

| Columna | Contenido |
|---|---|
| `event_id` | UUID estable de la identidad de integración, generado una sola vez al persistir el evento. |
| `message` | Sobre completo del contrato; `null` en filas históricas anteriores a V15. |
| `published_at` | Momento en que el relay recibió la confirmación del broker; `null` mientras está pendiente. |
| `traceparent` | Contexto W3C de la operación que encoló el mensaje (V23); `null` en filas históricas o escrituras sin span. |

Desde el lab S26 todas las tablas de outbox activas guardan el mismo metadato `traceparent` (V23 en la
raíz y V4 en payments-service), nullable y sin backfill. El relay lo usa como padre del span productor
y no lo escribe en el sobre de negocio. Una fila sin contexto (histórica o escritura sin span) se
publica igualmente e inicia una traza nueva.

| Outbox | Dueño | Relay |
|---|---|---|
| `outbox_event` | ordering | `OutboxKafkaRelay` |
| `checkout_command_outbox` | ordering | `CheckoutCommandKafkaRelay` |
| `inventory_stock_outbox` | inventory | `InventoryStockKafkaRelay` |
| `inventory_checkout_outbox` | inventory | `InventoryCheckoutKafkaRelay` |
| `billing_checkout_outbox` | billing | `BillingCheckoutKafkaRelay` |
| `payments.checkout_reply_outbox` | payments | `PaymentRepliesKafkaRelay` |

`OrderEventsAdapter` traduce el evento de dominio al sobre en la misma transacción que confirma el
pedido. Una confirmación sin `fixedAmount` o un reembolso sin líneas lanzan una excepción y revierten
la transacción. `OrderConfirmed` conserva el origen real: `PAYING` en la confirmación HTTP anterior y
`PENDING` en la compra orquestada, cuyo `fixedAmount` es el total fijado en la SAGA, sin recalcular ni
redondear. Desde la publicación de reembolsos (lab S24, paso 10), los reembolsos se publican como
cualquier otra transición; las filas anteriores con `message` nulo se conservan sin publicar.

`OutboxKafkaRelay` reclama pendientes con `message IS NOT NULL AND published_at IS NULL` usando
`FOR UPDATE SKIP LOCKED`. No adelanta un registro pendiente anterior del mismo pedido según el
par `(aggregate_version, id)`, incluidas dos entradas de igual versión observada. Envía con clave
`orderId` y espera confirmación antes de marcar publicado en la misma transacción. Una fila con
`message` nulo no es pendiente ni bloquea versiones posteriores. Las operaciones del mismo
coordinador se serializan al guardar su versión; no se usa el id del outbox como reloj global.

La entrega es **al menos una vez**. `event_id` no cambia entre reintentos, pero un fallo después del
envío y antes del commit puede reenviar el mismo mensaje; los consumidores deducen duplicados por
`eventId`. El histórico anterior a V15 queda marcado como publicado y no se reenvía.

Las propiedades del productor (`acks=all`, `JacksonJsonSerializer`, sin cabeceras de tipo,
idempotencia y `max.in.flight.requests.per.connection=1`) viven en `application.properties`.

### Contexto de traza al consumir

Cada consumidor activo extrae `traceparent` del registro antes de invocar su caso de uso, así los
outboxes de respuesta y los logs comparten el traceId de origen. Si el registro no trae contexto o es
inválido, el consumidor inicia una traza nueva: nunca hereda el hilo del contenedor ni la traza de un
mensaje anterior. Los relays cierran el scope por registro tanto en éxito como en fallo; un reenvío
del mismo mensaje conserva su `eventId` y su traceId.

## Tipos y archivos

Cada tipo tiene un JSON Schema draft 2020-12 y un ejemplo en `api/events/`. Los esquemas son
autónomos: no hay un esquema común compartido ni referencias remotas.

| Tipo de integración | Esquema | Ejemplo |
|---|---|---|
| OrderPlaced | `order-placed.v1.schema.json` | `order-placed.v1.example.json` |
| OrderPaymentStarted | `order-payment-started.v1.schema.json` | `order-payment-started.v1.example.json` |
| OrderPaymentAbandoned | `order-payment-abandoned.v1.schema.json` | `order-payment-abandoned.v1.example.json` |
| OrderConfirmed | `order-confirmed.v1.schema.json` | `order-confirmed.v1.example.json` |
| OrderCancelled | `order-cancelled.v1.schema.json` | `order-cancelled.v1.example.json` |
| OrderRefunded | `order-refunded.v1.schema.json` | `order-refunded.v1.example.json` |
| OrderRejected | `order-rejected.v1.schema.json` | `order-rejected.v1.example.json` |
| OrderCheckoutProgressed | `order-checkout-progressed.v1.schema.json` | `order-checkout-progressed.v1.example.json` |

El sobre requiere `eventId`, `type`, `version`, `occurredAt`, `orderId`, `aggregateVersion` y
`payload`. `version` es la versión del contrato y siempre vale 1. En los siete tipos de ciclo de
vida, `aggregateVersion` identifica la transición del pedido, no un offset: creación = 1 y
transiciones > 1. En `OrderCheckoutProgressed`, `aggregateVersion` observa la versión actual del
pedido antes de aplicar efectos locales y no la incrementa; el progreso se ordena por
`payload.sagaVersion` y `payload.stepIndex`. No se cambia la forma de ningún contrato publicado.

En las transiciones, `fromStatus` admite los seis estados actuales de `OrderStatus` (`PENDING`,
`PAYING`, `PAID`, `SHIPPED`, `CANCELLED` y `REFUNDED`) y `toStatus` fija el destino del tipo:
`PAYING`, `PENDING`, `PAID`, `CANCELLED`, `REFUNDED` o `REJECTED`. `OrderConfirmed`, `OrderCancelled`,
`OrderRefunded` y `OrderRejected` llevan líneas no vacías con `productId` y `quantity`;
`OrderConfirmed` añade `fixedAmount`, decimal no negativo con hasta dos decimales y diecisiete
dígitos enteros. `OrderRejected` añade `sagaId` y `reason` dentro de `payload`, no en la raíz: es un
evento del pedido y su clave de topic sigue siendo `orderId`. `reason` vale `INSUFFICIENT_STOCK`,
`UNKNOWN_PRODUCT`, `PAYMENT_DECLINED`, `INVENTORY_TIMEOUT`, `PAYMENT_TIMEOUT`,
`PAYMENT_GATEWAY_UNAVAILABLE` o `PAYMENT_CAPACITY_EXCEEDED`; `RESERVATION_CANCELLED` no pertenece a
este vocabulario.

## Datos personales

`customerId` y `customerName` de `OrderPlaced` son **datos personales**. Solo los necesitan las
proyecciones internas de ordering de resumen y detalle; ventas diarias no los usa. El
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
| `header.type` | Traducción explícita de los siete tipos de ciclo de vida; necesaria para `DailySalesProjector`. |
| `header.orderId`, `aggregateVersion`, `occurredAt` | Campos homónimos del sobre, sin reinterpretar `version` ni usar offsets. |
| `status` | `PENDING` para la creación; `payload.toStatus` para las transiciones, incluido `REJECTED`. |
| `snapshot` | Solo la creación: cliente, nombres, `placedAt` y líneas; `imported=false` derivado, sin exponerlo en el contrato. |
| `fixedAmount` | Decimal exacto de la confirmación; ausente en los otros tipos. |

`placedAt` coincide como instante con `occurredAt` y los productos no se repiten en las líneas. JSON
Schema no expresa esas dos relaciones; las comprueba el test de contrato, el productor las garantiza y
el mapper de las proyecciones de ordering rechaza un mensaje que no las cumpla.

### Rechazo en las cuatro proyecciones

| Consumidor | Efecto de `OrderRejected` |
|---|---|
| Catálogo | `RELEASE`: libera la reserva proyectada por `OrderPlaced`, cualquiera que sea el motivo; no toca las unidades vendidas ni el stock real. |
| Resumen | Estado `REJECTED` con `aggregateVersion`, sin importe ni motivo. |
| Detalle | Estado REJECTED e historial con occurredAt; conserva sagaId y reason versionados para soporte y rejectionReason en el detalle público. |
| Ventas diarias | Tipo conocido sin efecto: no crea ni resta contribuciones ni totales. |

Los cuatro consumidores aceptan OrderRejected. Su productor está activo: ordering-service lo emite
al aplicar un rechazo local desde PENDING, con sagaId y motivo original. Detalle conserva el motivo
sin cambiar su snapshot; resumen y ventas no lo exponen. El productor de OrderCheckoutProgressed
emite v2 para todos los pasos de compra; los cuatro consumidores aceptan v1 y v2. El detalle
interpreta ese tipo; resumen, ventas diarias y ventas de Catálogo lo ignoran sin cambiar sus vistas
ni ir al DLT.

## Progreso de compra en el historial del pedido

`OrderCheckoutProgressed` v2 es un evento de Pedidos, no una copia de las respuestas del canal
operativo. Conserva orderId como clave. Lo crea CheckoutSaga al aceptar una decisión y se registra
en outbox_event en la misma transacción que su versión, los efectos locales y comandos remotos.
No se publica directamente ni mediante un listener after-commit. El relay y su entrega al menos
una vez son los mismos del resto del historial. Cada fila conserva eventId y occurredAt al reenviar.
El productor emite v2 desde `activate-checkout-invoice-step`; v1 sigue publicado y validando para
el histórico y los lectores desplazados.

| Campo del payload | Contenido |
|---|---|
| sagaId | UUID de la compra; puede diferir de orderId para el caso de uso interno |
| sagaVersion | entero 1..2147483647 confirmado al guardar la SAGA; independiente de Order |
| stepIndex | 0 o 1; orden de los hechos de esa operación |
| step | uno de los diecisiete valores de la tabla siguiente |
| state | estado posterior a la decisión completa |
| retries | en compensación, entero 0..3; en ISSUING_INVOICE, 0..2147483647 (satura sin desbordar); cero en los demás estados |
| reason | obligatorio en REFUNDING_PAYMENT, RELEASING_STOCK, COMPENSATION_STUCK y FAILED; ausente en los otros |
| compensationStep | REFUND_PAYMENT o RELEASE_STOCK, obligatorio durante compensación o atasco; ausente en otros estados |
| deadline | instante con zona obligatorio en estados en espera; ausente en COMPLETED, FAILED y COMPENSATION_STUCK |

Los estados son RESERVING_STOCK, CAPTURING_PAYMENT, ISSUING_INVOICE, COMPLETED, REFUNDING_PAYMENT,
RELEASING_STOCK, COMPENSATION_STUCK y FAILED. Los motivos son INSUFFICIENT_STOCK, UNKNOWN_PRODUCT,
PAYMENT_DECLINED, INVENTORY_TIMEOUT y PAYMENT_TIMEOUT; no RESERVATION_CANCELLED.
REFUNDING_PAYMENT conserva motivo PAYMENT_TIMEOUT y paso REFUND_PAYMENT; RELEASING_STOCK conserva
paso RELEASE_STOCK. COMPENSATION_STUCK conserva retries=3. ISSUING_INVOICE exige plazo y no lleva
motivo ni compensación; INVOICE_RETRY_WARNING solo aparece con retries=3 e INVOICE_ISSUED en
COMPLETED conserva los reintentos observados. No se envía null en campos opcionales.
El contrato admite campos adicionales, pero el productor no incorpora PII, líneas, importes,
tokens ni texto remoto.

| Causa aceptada | Pasos en orden | Estado posterior |
|---|---|---|
| Inicio | CHECKOUT_STARTED | RESERVING_STOCK |
| Reserva aceptada | STOCK_RESERVED | CAPTURING_PAYMENT |
| Reserva rechazada | STOCK_REJECTED | FAILED |
| Cobro aceptado | PAYMENT_CAPTURED, INVOICE_REQUESTED | ISSUING_INVOICE |
| Factura emitida | INVOICE_ISSUED | COMPLETED |
| Tercer vencimiento de factura | INVOICE_RETRY_WARNING | ISSUING_INVOICE |
| Cobro rechazado | PAYMENT_DECLINED, RELEASE_STARTED | RELEASING_STOCK |
| Vence reserva | INVENTORY_TIMEOUT, RELEASE_STARTED | RELEASING_STOCK |
| Vence cobro | PAYMENT_TIMEOUT, REFUND_STARTED | REFUNDING_PAYMENT |
| Anulación confirmada | PAYMENT_REFUNDED, RELEASE_STARTED | RELEASING_STOCK |
| Liberación confirmada | STOCK_RELEASED | FAILED |
| Vence compensación con presupuesto | COMPENSATION_RETRIED | Mismo estado de compensación |
| Agotamiento | COMPENSATION_STUCK | COMPENSATION_STUCK |
| Relanzamiento administrativo | COMPENSATION_RELAUNCHED, REFUND_STARTED o RELEASE_STARTED | Paso conservado reactivado |

Todos los hechos de una operación conservan la misma sagaVersion, fecha y estado posterior. Por
ejemplo, PAYMENT_DECLINED y RELEASE_STARTED no inventan un estado intermedio del coordinador.
Un timeout expresa incertidumbre, no una respuesta del participante. Un envío o reintento de
compensación no demuestra que haya terminado.

Una respuesta ignorada por estado, un inicio repetido compatible o un timeout no elegible no añade
historia ni consume una versión por no-op. La anulación idempotente que ya prevé el dominio ante
un PaymentCaptured tardío se conserva, sin registrar un avance PAYMENT_CAPTURED aceptado cuando el
snapshot no cambia. No se introduce deduplicación de recepciones por identidad de mensaje.

El detalle añade eventHistory por eventId y mantiene checkout por sagaVersion/stepIndex, sin
modificar su estado o versión de pedido por este tipo. Un evento antiguo completa la historia y
no retrocede el progreso. El rechazo conserva su motivo asociado a la versión del pedido.
GET /api/orders/{id}/support lee únicamente esa vista y devuelve su último progreso proyectado,
no una lectura transaccional de checkout_saga. Exige order:read-any.
POST /api/orders/{id}/checkout/compensation-retry exige order:retry-compensation (solo ADMIN),
llama al relanzamiento del dominio y responde 202 tras confirmar la operación durable.

PENDING sigue significando procesando, PAID confirmado y REJECTED rechazado. El detalle público
añade rejectionReason solo en REJECTED si está disponible; no expone identidad ni estados de SAGA.
Las entradas legadas sin metadatos de integración se identifican como tales, sin reconstruir pasos
que nunca se guardaron. saga=null en soporte significa que no hay progreso proyectado; no prueba
que nunca existió una compra. No se completa el GET consultando datos de escritura.

## Evolución

Los esquemas admiten campos adicionales para permitir evolución aditiva; los campos requeridos, sus
tipos y su nulabilidad se mantienen. Un cambio incompatible exige una versión nueva del contrato,
no modificar silenciosamente la v1.

El esquema valida la forma del evento; el agregado decide qué transiciones permite. Restringir los
orígenes por tipo duplicaría la máquina de estados y podría romper consumidores cuando cambien las
reglas del dominio. El enum de estados fija el vocabulario conocido: añadir un estado nuevo exige
revisar la evolución del contrato; permitir una transición nueva entre estados ya conocidos no
obliga a cambiar los esquemas.

`REJECTED` es terminal y se añade solo como destino fijo del esquema de `OrderRejected`. Los seis
esquemas v1 publicados permanecen intactos y no lo incluyen en sus estados de origen. El esquema
nuevo admite los seis orígenes previos porque valida forma, no la máquina de estados, y no amplía
sus orígenes con `REJECTED`; aceptar la forma tampoco autoriza una transición que el agregado no
permite.

## Historia fuera del topic (paso 9)

El topic por sí solo no basta para reconstruir todo el histórico: los pedidos importados no tienen
tipo de integración, las filas anteriores a V15 y los reembolsos anteriores a la publicación de
reembolsos (lab S24, paso 10) tienen `message` nulo y no están en el topic, y hay confirmaciones
históricas incompletas, sin importe. Las proyecciones de
ordering cubren esas filas con `LegacyOrderProjectionPass`, una pasada sin estado que se dispara a
mano (`shop.projections.legacy-rebuild-on-startup`). Topic y pasada son fuentes disjuntas: una fila
del outbox tiene `message` (va al topic) o no lo tiene (la cubre la pasada). Ventas diarias rechaza
las confirmaciones sin importe y lo registra en el log; resumen y detalle las aplican. Procedimiento
de reconstrucción: ADR 0018 (enmienda) y `docs/lab-s24.md`.

# Eventos de stock

## Topic y contrato

| Topic | Clave | Productor | Particiones | Retención | Consumidor | Tipo |
|---|---|---|---|---|---|---|
| `inventory.stock-levels` | `productId` | inventory (raíz) | 6 | `retention.ms=-1`, `retention.bytes=-1`, `cleanup.policy=compact`, sin `delete` | catalog-service, grupo `catalog-service-stock` | `StockLevelChanged` v1 |
| `inventory.stock-levels-dlt` | misma que el origen | catalog-service | 6 | sin compactar | operación | mensajes rechazados |

La declaración del topic vive en
`src/main/java/com/codeja/master_acdc/inventory/infrastructure/config/InventoryStockKafkaConfiguration.java`
y el DLT en
`catalog-service/src/main/java/com/codeja/master_acdc/catalog/infrastructure/config/OrderEventsConsumerConfiguration.java`.
El contrato está en `api/events/stock-level-changed.v1.{schema,example}.json`; Catálogo guarda su
propio ejemplo en `catalog-service/src/test/resources/events/`.

```json
{
  "eventId": "39e60378-56be-49cc-8957-0349e1ed21e9",
  "type": "StockLevelChanged",
  "version": 1,
  "occurredAt": "2026-12-03T10:15:30Z",
  "productId": "653cb92f-2a85-4c70-bef0-d0662d38c99a",
  "stockVersion": 1,
  "payload": { "available": 12 }
}
```

`available` es el saldo absoluto (0 es un valor normal y nunca un tombstone). `stockVersion` es un
contador persistente por producto (`stock.stock_version`) que sube en uno con cada cambio real del
saldo; no es la versión del contrato ni la de edición del producto. Una escritura que no cambia
`available` no incrementa la versión ni registra evento.

## Publicación y carga inicial

`inventory_stock_outbox` es propiedad de Inventario. `StockRepositoryAdapter` captura cada cambio
real de saldo en la misma transacción: reserva de pedidos, reserva directa, liberación y ajuste
autorizado. Si falla la inserción, se revierte el cambio de saldo completo. `event_id`,
`occurred_at` y `message` se generan una sola vez y no cambian en los reintentos.

`InventoryStockKafkaRelay` reclama pendientes con `FOR UPDATE SKIP LOCKED`, excluye una versión
mientras otra anterior del mismo producto siga pendiente, envía con clave `productId`, espera la
confirmación del broker y marca `published_at` en la misma transacción. La entrega es al menos una
vez; los consumidores deducen duplicados por versión. Una pasada publica como máximo una versión
por producto y un lote acotado.

La migración `V16__inventory_stock_publication.sql` añade `stock_version`, crea el outbox y encola
un evento por cada saldo existente, incluido cero, con versión 1, dentro de la misma transacción.
`StockReconciliationJob` se conserva como red de seguridad: reenlista el saldo y la versión
actuales sin incrementarlos.

## Consumo, DLT y replay

Catálogo usa un container factory propio (`stockLevelEventsContainerFactory`), grupo
`catalog-service-stock`, `auto-offset-reset=earliest`, deserializador propio sin cabeceras de tipo y
el mismo `DefaultErrorHandler` que los eventos de Pedidos. El destino del DLT se resuelve por topic
de origen: `ordering.order-events → ordering.order-events-dlt` e
`inventory.stock-levels → inventory.stock-levels-dlt`. `StockLevelEventRejectedException` no se
reintenta; un fallo transitorio (por ejemplo, Mongo caído) se reintenta sin límite con espera
exponencial de hasta 30 s y nunca va al DLT: la partición conserva el evento hasta poder proyectarlo.

La proyección usa un único `findAndModify` por evento sobre `catalog_products`: filtra por `_id` y
`stockVersion` menor o ausente, fija `availableStock` y `stockVersion` juntos y devuelve la
preimagen. Solo invalida la ficha si el saldo cambió; un duplicado, un valor viejo o un producto
desconocido no crean documento ni invalidan caché. `stockVersion` es un metadato interno: no viaja
en la ficha pública ni en el valor cacheado.

El topic compactado conserva el último registro de cada producto. Reprocesar el grupo desde el
principio es idempotente y reconstruir la disponibilidad con el último registro de cada producto
—incluidos los agotados— no necesita versiones intermedias ni consultar Inventario.

# Comandos y respuestas del checkout

Contratos de los mensajes que el orquestador de checkout intercambia con Inventario y Pagos
(ADR 0021). Esta sección fija la forma versionada y la topología. Los tres participantes están
activos: Inventario y Pagos consumen sus comandos y responden por su outbox; ordering-service
declara `ordering.checkout-replies` y su DLT, y consume las respuestas con el grupo
`checkout-orchestrator`. Los cuatro comandos remotos y las seis respuestas tienen un JSON Schema
draft 2020-12 autónomo y un ejemplo en `api/events/`. Los comandos locales `ConfirmOrder`,
`RejectOrder` y `AlertCompensationStuck` no tienen contrato de transporte.

## Sobre y correlación

Cada mensaje requiere `eventId` UUID, `type`, `version` 1, `occurredAt` con zona, `sagaId` UUID y
`payload` objeto; solo los comandos requieren además `orderId` UUID. Los ejemplos no llevan
`aggregateVersion`, `messageId`, `causationId`, `paymentId` ni `reservationId`. `eventId` identifica
el mensaje para deduplicar entregas; `sagaId` correlaciona la compra y es la clave de partición. Un
reenvío de la misma fila de outbox conserva `eventId`; un comando nuevo de relanzamiento tiene otra
identidad de mensaje y la misma saga.

## Tipos y archivos

| Tipo | Base | Dirección | Required del payload |
|---|---|---|---|
| ReserveStock | `reserve-stock.v1` | comando a Inventario | `lines` |
| ReleaseStock | `release-stock.v1` | comando a Inventario | `ninguno` |
| CapturePayment | `capture-payment.v1` | comando a Pagos | `total`, `currency` |
| RefundPayment | `refund-payment.v1` | comando a Pagos | `ninguno` |
| StockReserved | `stock-reserved.v1` | respuesta de Inventario | `ninguno` |
| StockRejected | `stock-rejected.v1` | respuesta de Inventario | `reason` |
| StockReleased | `stock-released.v1` | respuesta de Inventario | `ninguno` |
| PaymentCaptured | `payment-captured.v1` | respuesta de Pagos | `ninguno` |
| PaymentDeclined | `payment-declined.v1` | respuesta de Pagos | `ninguno` |
| PaymentUnavailable | `payment-unavailable.v1` | respuesta de Pagos | `reason` |
| PaymentRefunded | `payment-refunded.v1` | respuesta de Pagos | `ninguno` |

Cada base tiene `<base>.schema.json` y `<base>.example.json`; todos los esquemas admiten campos
adicionales en el sobre, el payload y las líneas. Todos los campos definidos son no nulos.

| Campo | Forma |
|---|---|
| `lines` | array con al menos un elemento; cada línea requiere `productId` y `quantity` y admite campos adicionales |
| `productId` | string UUID |
| `quantity` | entero entre 1 y 2147483647 |
| `total` | número entre 0 y 99999999999999999.99 con `multipleOf` 0.01 |
| `currency` | string con patrón `^[A-Z]{3}$` |
| `reason` | `StockRejected`: enum `INSUFFICIENT_STOCK`, `UNKNOWN_PRODUCT`, `RESERVATION_CANCELLED`; `PaymentUnavailable`: enum `PAYMENT_GATEWAY_UNAVAILABLE`, `PAYMENT_CAPACITY_EXCEEDED` |

La unicidad por `productId` no la expresa `uniqueItems` (el mismo producto con distinta cantidad no
se detecta): la comprueba el test de contrato y la exige la frontera productora. `total` usa el
mismo rango y precisión que `fixedAmount` de `OrderConfirmed`: `CheckoutCommandMessageMapper` valida
el importe antes de encolarlo, sin redondear ni recalcular, y no cambia el dominio del checkout.

## Topics

| Topic | Tipos | Productor | Declarante | Grupo consumidor | Particiones | Retención |
|---|---|---|---|---|---|---|
| `inventory.checkout-commands` | ReserveStock, ReleaseStock | ordering-service, orquestador | Inventario | `inventory-checkout` | 6 | `retention.ms=604800000`, `retention.bytes=-1`, `cleanup.policy=delete` |
| `payments.checkout-commands` | CapturePayment, RefundPayment | ordering-service, orquestador | payments-service | `payments-checkout` | 6 | `retention.ms=604800000`, `retention.bytes=-1`, `cleanup.policy=delete` |
| `billing.checkout-commands` | IssueInvoice | ordering-service, orquestador | Facturación | `billing-checkout` | 6 | `retention.ms=604800000`, `retention.bytes=-1`, `cleanup.policy=delete` |
| `ordering.checkout-replies` | las siete respuestas | Inventario, payments-service y Facturación, desde su outbox | ordering-service | `checkout-orchestrator` | 6 | `retention.ms=604800000`, `retention.bytes=-1`, `cleanup.policy=delete` |

Los cuatro usan la clave textual del UUID `sagaId`, seis particiones y sin compactación. Inventario
declara `inventory.checkout-commands` y su DLT en su `infrastructure/config`; Pagos declara
`payments.checkout-commands` y su DLT en payments-service; Facturación declara
`billing.checkout-commands` y su DLT en `billing.infrastructure.config`; ordering-service declara
`ordering.checkout-replies` y su DLT en `CheckoutConfiguration`.

La retención de siete días corresponde a canales operativos, no a fuentes de reconstrucción. El
estado durable estará en `checkout_saga` y en el outbox de cada dueño; desde `COMPENSATION_STUCK`
el relanzamiento administrativo genera un comando nuevo por el outbox, no relee mensajes antiguos.
`ordering.order-events` conserva su retención indefinida para reconstruir vistas. Un consumidor
parado más de siete días no encontrará el mensaje original; no se promete replay de checkout.

## DLT y reintentos

| Topic origen | DLT | Responsable |
|---|---|---|
| `inventory.checkout-commands` | `inventory.checkout-commands-dlt` | consumidor de Inventario, change 3b |
| `payments.checkout-commands` | `payments.checkout-commands-dlt` | consumidor de payments-service, change 3a |
| `billing.checkout-commands` | `billing.checkout-commands-dlt` | consumidor de Facturación |
| `ordering.checkout-replies` | `ordering.checkout-replies-dlt` | consumidor del orquestador |

Cada consumidor declara y usa su DLT con la clave, el contenido recuperable, las cabeceras de
origen y la partición; seis particiones y sin compactar. Aplica la política de fallos de los
consumidores de este documento completa: veneno sin reintentos, infraestructura sin agotamiento,
inesperadas con tres reintentos y entrega confirmada al DLT antes de avanzar. Inventario, Pagos y el
orquestador declaran y usan su DLT y arrancan su consumidor.

## Reserva cancelada

`RESERVATION_CANCELLED` describe una reserva impedida por una liberación anterior a su creación
(`cancelledBeforeCreation`): es un hecho local de Inventario, no un timeout. La frontera de
respuestas de ordering la traduce al motivo interno `INVENTORY_TIMEOUT`; el único camino que pide
`ReleaseStock` antes de `StockReserved` es el timeout de inventario, que ya abandonó la espera y
ignora la respuesta tardía. No se amplía `CheckoutFailureReason` ni se modifica `CheckoutSaga`.

| Respuesta externa | Entrada al dominio de ordering |
|---|---|
| StockRejected / `INSUFFICIENT_STOCK` | `CheckoutReply.StockRejected(sagaId, INSUFFICIENT_STOCK)` |
| StockRejected / `UNKNOWN_PRODUCT` | `CheckoutReply.StockRejected(sagaId, UNKNOWN_PRODUCT)` |
| StockRejected / `RESERVATION_CANCELLED` | `CheckoutReply.StockRejected(sagaId, INVENTORY_TIMEOUT)` |

### Participante de Inventario

El participante de Inventario está **activo** en este change. Su consumidor vive en
`inventory.infrastructure.adapters.in.messaging`, usa el grupo `inventory-checkout`, arranca en
`earliest`, no confirma offsets por auto-commit y deserializa con su propio container factory, sin
confiar en cabeceras de tipos Java. Valida el sobre v1 completo, el tipo, la versión numérica, los
UUID, la fecha con zona y la clave igual a `sagaId`; exige líneas no vacías, productos distintos y
cantidades enteras dentro del contrato, y admite campos adicionales. Un mensaje inválido o un
comando que contradice el pedido o las líneas ya conocidas se conserva como veneno en
`inventory.checkout-commands-dlt`, sin respuesta de negocio ni cambios de reserva, pedido o stock.

Las respuestas durables viven en `inventory_checkout_outbox`, propiedad de Inventario. Cada
recepción válida —también un duplicado— registra una respuesta nueva con `eventId` propio, `sagaId`
como clave, `occurredAt` con zona y versión 1; reserva, cambios de saldo, eventos de saldo y
respuesta se confirman o revierten juntos. El relay `InventoryCheckoutKafkaRelay` reclama pendientes
con `FOR UPDATE SKIP LOCKED`, no adelanta una respuesta anterior pendiente de la misma saga, espera
la confirmación del broker y marca la fila en la misma transacción. `ordering.checkout-replies` lo
declara el orquestador en producción.

La reserva conserva estado (`ACTIVE`, `REJECTED`, `RELEASED`) y resultado histórico. Un
`ReserveStock` repetido responde el resultado original sin repetir efectos; tras una liberación
normal responde `StockReserved` o el rechazo histórico, sin reactivar la reserva ni tocar el stock.
`RESERVATION_CANCELLED` queda reservado a la liberación anterior a la creación
(`cancelledBeforeCreation`), que impide reservar después y cuya traducción a `INVENTORY_TIMEOUT`
hace el orquestador. No se añade `CONSUMED` ni caducidad.

La política de fallos se implementa localmente en Inventario, con el inventario completo de este
documento y sin importar clases de Pedidos ni crear un módulo compartido. El consumidor libera su
presupuesto de inesperadas al completar, recuperar o perder la asignación y al cerrar.

### Participante de Pagos

Pagos consume CapturePayment y RefundPayment con el grupo `payments-checkout` y publica sus
respuestas desde `payments.checkout_reply_outbox`, con clave `sagaId`. PaymentDeclined también
significa «no se cobró porque ya estaba anulado» cuando CapturePayment llega tras una anulación; no
introduce un motivo nuevo. Un resultado sin respuesta conserva el estado incierto, confirma el
consumo y no publica respuesta de captura. `PaymentUnavailable` responde cuando la pasarela no se
llegó a llamar (circuito abierto o capacidad excedida) y lleva en `payload.reason` cuál de los dos
fue; el pago no se cobró. RefundPayment responde siempre, también sin cobro o al
repetirse; si no hubo cobro no llama a la pasarela. Los reenvíos del relay conservan `eventId` y
`occurredAt`; una nueva respuesta encolada puede tener otra identidad.

### Orquestador de Pedidos

ordering-service declara `ordering.checkout-replies` y `ordering.checkout-replies-dlt` en su
`infrastructure/config`, con seis particiones y sin compactación. `CheckoutRepliesListener` vive en
`ordering.infrastructure.adapters.in.messaging`, usa el grupo `checkout-orchestrator`, arranca en
`earliest`, no confirma offsets por auto-commit, no autocrea topics y deserializa con su propio
container factory sin confiar en cabeceras de tipos Java. Valida el sobre v1 completo, el tipo, la
versión integral, los UUID, la fecha con zona, el payload y la clave igual a `sagaId`; admite campos
adicionales, traduce `RESERVATION_CANCELLED` a `INVENTORY_TIMEOUT` e interpreta `InvoiceIssued`.
Una respuesta inválida o una respuesta sin SAGA se conserva como veneno en
`ordering.checkout-replies-dlt` sin reintentos.

`checkout_saga` guarda el snapshot completo con versión optimista y una SAGA por pedido. Los
comandos remotos viven separados en `checkout_command_outbox`, propiedad de ordering, con clave
`sagaId` y una identidad de mensaje generada al insertar. `CheckoutCommandKafkaRelay` reclama
pendientes con `FOR UPDATE SKIP LOCKED`, no adelanta un comando anterior pendiente de la misma SAGA,
espera la confirmación del broker y marca la fila en la misma transacción. `IssueInvoice` se encola
desde ese mismo outbox hacia `billing.checkout-commands` con clave `sagaId`. Los comandos locales
`ConfirmOrder`, `RejectOrder`, `WarnInvoiceRetry` y `AlertCompensationStuck` no pasan por el outbox:
confirmar y rechazar se aplican al pedido y se publican como eventos en la misma transacción que
guarda la SAGA y encola los comandos remotos; el aviso de factura se registra como WARN tras el
commit, sin datos personales.

La entrada HTTP `POST /api/orders` confirma en una transacción el pedido PENDING, `order.placed.v1`,
la SAGA y el primer comando de reserva; responde 202 y no reserva ni cobra en la petición. `sagaId`
es el id del pedido y el importe fijado vive en `checkout_saga.total` con su moneda.

La política de fallos es la común de este documento, reutilizada dentro de ordering
(`KafkaConsumerFailurePolicy` y `KafkaConsumerFailureHandling`) con el inventario completo y el ciclo
de vida del presupuesto: se libera al completar, recuperar, perder la asignación o cerrar. Un
conflicto `ObjectOptimisticLockingFailureException` es infraestructura y se reintenta sin llegar al
DLT. Las compensaciones atascadas no crean tabla de alertas: en `COMPENSATION_STUCK` se registra un
log ERROR estructurado tras el commit con `sagaId`, `orderId`, paso y reintentos; el snapshot sigue
siendo la fuente durable.

### Participante de Facturación

El participante de Facturación está **activo** en el checkout: el orquestador produce `IssueInvoice`
al aceptar el cobro e interpreta `InvoiceIssued` para completar la compra. La espera de factura es
reintentable sin agotamiento: cada vencimiento reenvía el comando con la misma `sagaId` y un `eventId`
nuevo, y la SAGA permanece en ISSUING_INVOICE. Una compra real pide y recibe la factura una sola vez;
el detalle del cliente sigue en PAID.

| Tipo de facturación | Base | Dirección | Required del payload |
|---|---|---|---|
| IssueInvoice | `issue-invoice.v1` | comando a Facturación | `total`, `currency` |
| InvoiceIssued | `invoice-issued.v1` | respuesta de Facturación | `invoiceId`, `issuedAt` |

Ambos usan el sobre v1 de esta sección; solo el comando requiere `orderId`. `InvoiceIssued` no lleva
`aggregateVersion` y conserva `invoiceId` e `issuedAt` originales al repetirse. La factura es
**simulada, no fiscal**: no hay PDF, impuestos, numeración fiscal ni datos personales.

Facturación declara `billing.checkout-commands` y `billing.checkout-commands-dlt` en
`billing.infrastructure.config`, con seis particiones, sin compactación, `retention.ms=604800000` y
`retention.bytes=-1` para los comandos. Consume con el grupo `billing-checkout`, clave textual
`sagaId`, arranca en `earliest`, sin auto-commit ni autocreación, y valida el sobre completo, el
tipo, la versión 1, los UUID, la fecha con zona, la clave igual a `sagaId`, el importe entre cero y
99999999999999999.99 con hasta dos decimales y la moneda `^[A-Z]{3}$`. Un mensaje inválido o una
identidad de compra reutilizada con otro pedido, importe o moneda se conserva como veneno en
`billing.checkout-commands-dlt`, sin reintentos, sin factura y sin respuesta de negocio.

Las respuestas durables viven en `billing_checkout_outbox`, propiedad de Facturación, y se publican
en `ordering.checkout-replies`, declarado por Pedidos. Cada recepción válida —también un duplicado—
registra una respuesta nueva con `eventId` propio y `occurredAt` del sobre; el `issuedAt` del payload
es siempre el de la primera emisión. Factura y respuesta se confirman o revierten juntas. El relay
`BillingCheckoutKafkaRelay` reclama pendientes con `FOR UPDATE SKIP LOCKED`, no adelanta una respuesta
anterior pendiente de la misma saga, espera la confirmación del broker y marca la fila en la misma
transacción. La simulación usa `invoiceId = sagaId` como derivación determinista, no como numeración
fiscal.

La política de fallos es la común de este documento, implementada localmente en Facturación sin
importar clases de Pedidos: veneno sin reintentos, infraestructura sin agotamiento con espera acotada
a 30 s, inesperadas con tres reintentos 100/200/400 ms y entrega confirmada al DLT antes de avanzar el
offset. La factura emitida completa la compra; el reembolso de un pedido PAID con la factura aún
pendiente no se bloquea: la factura se emite igualmente y la rectificativa sigue siendo futura
(límite conocido, documentado en `docs/lab-s22.md`).

# Política de fallos de los consumidores

Contrato común de los consumidores de Catálogo y de las proyecciones de Pedidos, implementado
localmente en cada servicio con el mismo inventario de casos. No hay módulo ni dependencia
compartida.

## Clasificación

Cada fallo se clasifica recorriendo toda la cadena de `getCause()`, con detección de ciclos por
identidad. La prioridad es global, no la primera coincidencia al recorrer:

1. Si cualquier causa es veneno/fatal, no se reintenta.
2. Si no hay veneno y alguna causa es de infraestructura, se reintenta sin límite.
3. En cualquier otro caso, el fallo es inesperado.

| Categoría | Clases admitidas en ambos servicios |
|---|---|
| Veneno común | `org.springframework.kafka.support.serializer.DeserializationException`, `org.springframework.messaging.converter.MessageConversionException`, `org.springframework.kafka.support.converter.ConversionException`, `org.springframework.messaging.handler.invocation.MethodArgumentResolutionException`, `java.lang.NoSuchMethodException`, `java.lang.ClassCastException`: la lista fatal predeterminada de Spring Kafka 4.1.1, conservada expresamente. |
| Veneno de Catálogo | `OrderEventRejectedException`, `StockLevelEventRejectedException`. |
| Veneno de Pedidos | `OrderProjectionRejectedException`, incluidas confirmaciones sin importe o con importe inválido. |
| Infraestructura común | `org.springframework.dao.TransientDataAccessException`, `org.springframework.dao.RecoverableDataAccessException`, `org.springframework.dao.DataAccessResourceFailureException`, `org.springframework.transaction.CannotCreateTransactionException`, `com.mongodb.MongoSocketException`, `com.mongodb.MongoTimeoutException`, `org.apache.kafka.common.errors.RetriableException`. |
| Inesperada | Cualquier otra excepción: entre ellas `NullPointerException`, `IllegalStateException`, `DuplicateKeyException`, `DataIntegrityViolationException`, errores de consultas y las demás `DataAccessException`, salvo que su cadena contenga veneno o infraestructura admitida. |

No se admite en bloque `DataAccessException`, `MongoException`, `SQLException`/`PSQLException`,
`KafkaException` ni `TransactionException`. Un bloqueo o timeout de consulta traducido hereda de
`TransientDataAccessException`; una conexión caída traducida hereda de
`DataAccessResourceFailureException`. Un envoltorio genérico de aplicación con causa de socket es
infraestructura; un rechazo explícito con esa misma causa sigue siendo veneno. No se clasifica por
el texto del mensaje ni se inspeccionan excepciones `suppressed`.

## Decisión por registro

La identidad del presupuesto es grupo/consumidor + topic + partición + offset, no la clave de
negocio ni solo el offset. El estado guarda únicamente los registros pendientes y se libera al
completar, al entregar al DLT o al dejar de poseer la asignación o el hilo.

| Estado observado en un fallo de procesamiento | Siguiente acción |
|---|---|
| Veneno/fatal | Recuperar al DLT sin espera de procesamiento. |
| Infraestructura admitida | Esperas de 500, 1000, 2000, 4000, 8000, 16000 y 30000 ms; continuar a 30000 ms sin agotamiento. No consumir ni borrar el presupuesto de inesperadas. |
| Primera inesperada | Conceder primer reintento tras 100 ms. |
| Segunda inesperada del registro | Conceder segundo reintento tras 200 ms. |
| Tercera inesperada del registro | Conceder tercer reintento tras 400 ms. |
| Cuarta inesperada del registro | Intentar el DLT, sin otra espera ni un presupuesto nuevo. |
| Recuperación al DLT fallida | Mantener pendiente y presupuesto agotado; reintentar su conservación sin límite y sin adelantar el offset. |

El presupuesto de inesperadas se acumula por registro aunque cambie el tipo de fallo y no se consume
ni se reinicia durante la indisponibilidad. No se comparte entre grupos, topics ni particiones.

## Entrega al DLT

El recoverer espera el resultado del envío (`failIfSendResultIsError=true`) y usa el destino
`<topic>-dlt` en la misma partición, con seis particiones, serialización dual de bytes/mensajes y
cabeceras de origen. Si el DLT no confirma, la excepción vuelve al manejador: el offset no avanza, se
reintenta la conservación con espera de infraestructura, sin bucle ocupado y sin reiniciar el
presupuesto agotado de inesperadas. La entrega sigue siendo al menos una vez. Un fallo de envío al
DLT nunca se clasifica como payload corrupto.

## Límite del contador

El contador vive en memoria y solo cubre la asignación activa: reiniciar el proceso o reasignar la
partición puede volver a procesar el registro con un presupuesto nuevo. No hay progreso durable
distinto del offset confirmado ni una garantía global de cuatro ejecuciones a través de reinicios.
