# Proposal

## Why

Catálogo envía eventos válidos al DLT cuando el almacenamiento falla durante el intento inicial y dos reintentos inmediatos. Esto deja incompletas las ventas o la disponibilidad proyectadas; debe conservar el evento pendiente hasta la recuperación, siguiendo el criterio de Pedidos.

## What Changes

- Reintentar sin límite los fallos de infraestructura de los consumidores de pedidos y stock, con espera exponencial limitada a 30 segundos entre intentos y sin enviarlos al DLT.
- Mantener el envío inmediato al DLT de mensajes ilegibles y rechazos permanentes del contrato.
- Sustituir el escenario de agotamiento de stock por recuperación tras caída prolongada y añadir su equivalente para pedidos; conservar las pruebas de veneno y reintento idempotente.
- Actualizar la regla de reintentos en `catalog-service/AGENTS.md`.
- Preparar tareas PERSONA previas al apply para el manejador protegido y el traslado del spy de ventas a la base común.

## Capabilities

### New Capabilities

Ninguna.

### Modified Capabilities

- `product-sales-view`: modifica «Fallos permanentes y transitorios» para conservar eventos válidos durante fallos prolongados.
- `stock-level-events`: modifica «Errores aislados por topic» con el mismo criterio para disponibilidad.

## Impact

El manejador compartido `OrderEventsConsumerConfiguration` cubre ambos consumidores. Se afectan `OrderEventsConsumerIT`, `StockLevelEventsConsumerIT`, la base `catalog-service/IntegrationTest` y las instrucciones del servicio. No hay cambios de contratos HTTP o de eventos ni dependencias nuevas.

### Dependencies and archival order

Los requisitos base todavía viven en los changes completados `project-order-events-in-catalog` y `publish-stock-levels-to-kafka`, no en las specs principales. Por decisión de la persona, este change usa deltas `MODIFIED` y depende explícitamente de ambos. La persona archivará y sincronizará primero `project-order-events-in-catalog`, después `publish-stock-levels-to-kafka` y finalmente este change. El agente no sincroniza ni archiva.

## Non-goals

Cambiar productores, grupos, particiones, contratos, reglas de idempotencia o fronteras entre servicios; recuperar automáticamente eventos que ya estén en el DLT; añadir herramientas de replay o modificar el comportamiento de Pedidos.
