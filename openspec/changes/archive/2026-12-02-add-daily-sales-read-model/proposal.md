# Proposal

## Why

Pedidos necesita una vista interna de ventas brutas por día que pueda reconstruirse desde su historial durable. Las vistas actuales describen pedidos individuales y las confirmaciones todavía no conservan el importe fijado.

## What Changes

- Añadir `daily_sales` en ordering: número de pedidos pagados e importe total por fecha UTC de la confirmación.
- Añadir a `OrderConfirmed` el importe fijado como campo opcional, conservando los campos y el tipo de evento existentes.
- Contabilizar una sola vez cada pedido confirmado con importe, incluso con duplicados, llegada fuera de orden o reintentos tras fallo parcial.
- Conservar las ventas brutas ante cancelaciones y reembolsos posteriores.
- Registrar una incidencia técnica saneada para confirmaciones sin importe, sin contabilizarlas ni recuperar datos de tablas de pedidos.
- Consumir el historial con checkpoint independiente; reconstruir exclusivamente desde eventos.
- Escribir primero los tests del proyector, incluidos duplicados y eventos fuera de orden.

## Capabilities

### New Capabilities

- `daily-sales`: ventas brutas diarias internas, contrato de importe de confirmación, idempotencia y recuperación.

### Modified Capabilities

Ninguna. Se conservan los contratos de comandos y consultas de `ordering` y `order-payment`. El campo opcional respeta la evolución aditiva prevista por `order-event-history`, aún en el change `emit-order-events-to-outbox`.

## Impact

- Dominio de ordering: `OrderConfirmed` y emisión desde `Order.registerPayment`.
- Aplicación: fase de confirmación con `OrderPayments.fixedAmount` y contratos de proyección.
- Infraestructura: mappers de eventos, consumidor del historial, proyector Mongo, configuración y runner propios.
- MongoDB de ordering: resumen diario y contribuciones idempotentes por pedido. PostgreSQL: una fila de checkpoint en la tabla existente mediante nueva migración.
- Tests de dominio, aplicación, mappers, proyectores y runners; caracterización HTTP existente.
- Documentación de arquitectura y operación; revisión humana del inventario de colecciones del mapa de contextos antes de implementar.
- Sin dependencias nuevas ni nuevas relaciones entre contextos.

## Non-goals

Endpoints HTTP, dashboards, ventas netas, conversión de monedas, recuperación de importes históricos, cambios de precios o de reglas de cancelación/reembolso y modificación de los read models existentes.
