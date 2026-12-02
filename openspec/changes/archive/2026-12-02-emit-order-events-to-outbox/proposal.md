# Proposal

## Why

Pedidos solo conserva eventos de confirmación para publicar stock y cancelaciones en memoria; no existe un historial duradero de todas sus transiciones. La primera parte del lab S21 prepara CQRS con eventos versionados y atómicos, sin cambiar el JSON público ni introducir todavía modelos de lectura.

## What Changes

- Registrar cada transición persistida del pedido, incluida su creación, el inicio del pago y la vuelta a pendiente tras rechazo, timeout o indisponibilidad.
- Versionar el agregado: creación en 1, pedidos anteriores en 1 y un incremento por transición confirmada.
- Guardar los eventos en un outbox genérico append-only en la misma transacción que cada transición.
- Capturar nombres de producto y cliente al crear el pedido; los nombres ausentes se representan como null.
- Añadir ETag con la versión final a las respuestas satisfactorias de creación, confirmación, cancelación y reembolso, sin modificar sus cuerpos.
- Mantener el outbox de confirmaciones, su relay y la publicación en memoria de cancelaciones.
- Medir primero la línea base en `docs/lab-s21.md` y completar la caracterización de lista y detalle en PENDING, PAID, CANCELLED y REFUNDED antes de modificar producción.

## Capabilities

### New Capabilities

- `order-event-history`: historial durable y versionado de transiciones de pedido, atomicidad por transacción, datos de creación y exposición de la versión en ETag.

### Modified Capabilities

Ninguna. Se añaden garantías complementarias a `ordering` y `order-payment`, conservando sus estados, rechazos, propiedad, JSON, lecturas con nombres actuales e idempotencia de pagos.

## Impact

- Dominio y aplicación de `ordering`: agregado, eventos sellados, servicios, puertos de persistencia y resultados de comandos.
- Infraestructura de `ordering`: persistencia JPA/JDBC, adaptador de eventos y serialización, ensamblado transaccional, consulta degradable de nombres y controladores de comandos.
- PostgreSQL: migración Flyway nueva para `orders.version` y `outbox_event`; invariantes de datos y pruebas de migración.
- Tests: caracterización, dominio, aplicación, mappers, slices web, atomicidad, concurrencia, pagos y compatibilidad del relay.
- Documentación: línea base S21 y referencias mínimas de arquitectura; contratos HTTP regenerados, nunca editados a mano.
- La propiedad de datos está ya documentada en el mapa de contextos y en `TableOwnershipTest.OWNER`: no se modifican esos archivos. No se añaden dependencias.

## Non-goals

- Modelos de lectura, proyectores, checkpoints, gestión de fallos de proyección y reconstrucción de vistas.
- Publicar o consumir el nuevo outbox fuera de Pedidos, sustituir el relay existente o borrar eventos.
- Introducir envío, caducidad de reservas, nuevas políticas de cancelación o reembolso, ni resolver hotspots abiertos.
- Event sourcing, If-Match, nuevos endpoints, cambios de permisos, cuerpos JSON o precios.
