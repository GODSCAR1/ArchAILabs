# Proposal

## Why

La compra ya se recupera de respuestas, vencimientos y reinicios, pero su historial público no cuenta los pasos intermedios y el cliente no recibe el motivo de rechazo. Atención necesita consultar ese recorrido y Administración necesita reactivar una compensación atascada sin modificar datos a mano (lab S22, paso 8, adaptación 3 y ADR 0021).

## What Changes

- Añadir `OrderCheckoutProgressed` v1 a `ordering.order-events`: pasos aceptados, timeouts, inicio y reintentos de compensaciones, atasco y relanzamiento, en la misma transacción que la SAGA. No registrar avances ficticios por duplicados o no-ops.
- Conservar versiones independientes de pedido y SAGA; mantener los contratos publicados y la numeración/ETag del pedido.
- Ampliar el detalle proyectado con historial de eventos y último progreso de compra. Propagar el motivo ya presente en `OrderRejected` al detalle HTTP mediante `rejectionReason`, opcional y solo presente en REJECTED.
- Mantener PENDING = procesando, PAID = confirmado y REJECTED = rechazado. No introducir otro vocabulario público de estados.
- Añadir GET `/api/orders/{id}/support`, exclusivamente desde modelos de lectura, con historial y último estado de SAGA proyectado. Exigir `order:read-any` (SUPPORT y ADMIN).
- Añadir POST `/api/orders/{id}/checkout/compensation-retry`: 202 sin cuerpo tras confirmar el relanzamiento durable mediante `on(RetryCompensation)`. Exigir el nuevo `order:retry-compensation`, solo ADMIN.
- Proponer como PERSONA el contrato completo, su documentación y las ampliaciones protegidas de permisos y matriz; regenerar OpenAPI durante la implementación para copia humana.
- Comprobar el tratamiento explícito o la omisión sin efectos del evento nuevo por los cuatro consumidores actuales, antes de activar el productor.

## Capabilities

### New Capabilities

- `checkout-support`: consulta autorizada del historial y estado proyectado, y comando administrativo de recuperación.

### Modified Capabilities

- `checkout-orchestration`: ampliar atomicidad al historial de progreso y permitir exponer el motivo por lectura derivada.
- `order-events-contract`: octavo tipo aditivo, vocabulario cerrado de pasos y versión de SAGA independiente.
- `order-event-publication`: publicar pasos sin cambiar la versión del pedido y preservar orden entre eventos con igual versión del pedido.
- `order-read-models`: historial de soporte, progreso y motivo de rechazo; sustituir expresamente los requisitos que posponen su exposición.
- `authorization`: permiso nuevo solo ADMIN y matriz completa de los dos endpoints, sin ampliar escrituras por lectura global.

## Impact

- Raíz: dominio/aplicación de `ordering`, outbox y relay existentes, consumidor de detalle, consultas Mongo y frontera HTTP; `identity` para permisos y pruebas.
- `catalog-service`: únicamente pruebas de compatibilidad del consumidor de ventas; la omisión actual de tipos desconocidos v1 ya cubre el comportamiento previsto, pendiente de demostrar con el evento nuevo.
- Contratos y guardianes protegidos: propuestas exactas en `person/`, aplicación humana. Ninguna edición de `api/`, `Role`, matriz, infraestructura común, ADR o mapa de contextos durante esta propuesta.
- Sin tablas, colecciones, índices, dependencias ni puertos entre contextos nuevos. Sin cambios de configuración, gateway ni políticas de seguridad, DLT o reintentos.
- GET de soporte eventualmente consistente, no un diagnóstico transaccional del estado vivo. La historia anterior al despliegue solo puede mostrar los hechos realmente conservados.

## Non-goals

Medición de caminos de fallo del paso 9, factura, `handle-stock-shortage-after-payment`, cancelación de compras, nuevas reglas de precio, reejecución del cobro/reserva, edición manual de estados y reconstrucción inventada de pasos históricos. No implementar, sincronizar specs ni archivar en este workflow.
