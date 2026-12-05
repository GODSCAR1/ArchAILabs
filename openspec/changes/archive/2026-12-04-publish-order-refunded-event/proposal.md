# Proposal

## Why

Los reembolsos no se publican hoy: `OrderIntegrationEventMapper` devuelve `null` para `OrderRefunded` y el consumidor de catalog-service ignora ese tipo, de modo que la vista `product_sales_view` sigue contando como vendidas las unidades de un pedido ya reembolsado. El contrato ya fija `toStatus=REFUNDED` en su vocabulario, pero no existe un tipo `OrderRefunded` con líneas que permita revertir la venta.

## What Changes

- **ordering-service**: añadir `lines` al evento de dominio `OrderRefunded` (igual que `OrderCancelled`), rellenadas por `Order.refund()` con las líneas del pedido, y traducir ese evento en `OrderIntegrationEventMapper` a un sobre de integración `OrderRefunded` con `fromStatus`, `toStatus=REFUNDED` y líneas, usando el mismo sobre que el resto de tipos.
- **Contrato**: añadir `order-refunded.v1.schema.json` y `order-refunded.v1.example.json` en `api/events/`, sin modificar los esquemas existentes.
- **catalog-service**: mapear `OrderRefunded` a la acción `REVERT` de la vista de ventas (decrementa `unitsSold`), y hacer que la consulta de más vendidos no muestre productos con `unitsSold` negativo (un producto con cero unidades vendidas sigue apareciendo). La proyección es idempotente por `eventId`, igual que el resto.
- **Documentación**: añadir `OrderRefunded` a la tabla de tipos de `docs/events.md` y reescribir en "Pendientes antes de migrar las proyecciones" la línea de reembolsos para indicar que los anteriores a este change tienen `message` nulo y no están en el topic.

## Capabilities

### New Capabilities

Ninguna.

### Modified Capabilities

- `order-events-contract`: el contrato pasa de cinco a seis tipos; añade el esquema y ejemplo de `OrderRefunded` con líneas autosuficientes.
- `order-event-publication`: el reembolso deja de conservarse "sin publicar"; ahora se traduce a mensaje de integración y lo publica el relay.
- `product-sales-view`: el consumidor proyecta el reembolso revirtiendo la venta; la lectura de más vendidos excluye unidades negativas.

## Non-goals

- No reenviar reembolsos históricos: las filas de `outbox_event` de reembolso con `message` nulo se dejan como están (hueco documentado); solo los reembolsos posteriores a este change se publican.
- No añadir migración Flyway ni cambiar `SchemaIT` (se evita el backfill de filas huérfanas).
- No tocar el relay `OutboxKafkaRelay`, la partición ni las propiedades del productor.
- No tocar el DLT, el consumidor de stock ni el endpoint de más vendidos (solo cambia su filtro de lectura).
- No publicar reembolsos de pedidos importados ni reconstruir confirmaciones históricas incompletas.
- No modificar `docs/architecture/workspace.dsl` (no hay contenedor, componente ni relación nuevos).

## Impact

Afecta a ordering-service (dominio `Order`/`OrderRefunded`, adaptador `OrderIntegrationEventMapper`, tests), al contrato en `api/events/`, a catalog-service (mapper `OrderEventMessageMapper`, adaptador `BestSellersMongoAdapter`, tests) y a `docs/events.md`.

No hay intervenciones en archivos protegidos: no se añaden dependencias (`pom.xml`), no hay migración (por tanto `SchemaIT` no cambia), no se tocan guardianes de test ni configuración de seguridad.

Dependencia de sincronización de specs: las tres capacidades que este change modifica (`order-events-contract`, `order-event-publication`, `product-sales-view`) fueron introducidas por los changes previos `define-order-events-contract`, `publish-order-events-to-kafka` y `project-order-events-in-catalog`, cuyas deltas aún no se han sincronizado a `openspec/specs/`. Para archivar este change, una persona debe sincronizar primero esos tres (operaciones `MODIFIED`/`REMOVED` exigen que la spec destino exista).

Prerrequisito operativo (decisión de despliegue, no tarea de código): desplegar catalog-service (consumidor que ya entiende `OrderRefunded`) **antes** que ordering-service (productor), para que ningún reembolso se consuma-y-descarte por tipo desconocido.
