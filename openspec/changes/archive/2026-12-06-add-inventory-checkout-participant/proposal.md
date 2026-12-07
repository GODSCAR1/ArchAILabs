# Proposal

## Why

Inventario solo reserva y libera mediante llamadas síncronas sin una reserva identificada por compra. El paso 5 del lab S22 necesita un participante durable por mensajes cuya compensación sea idempotente, conmutativa y sin rechazo de negocio, conservando el checkout actual hasta integrar el orquestador.

## What Changes

- Consumir `ReserveStock` y `ReleaseStock` de `inventory.checkout-commands`, grupo `inventory-checkout`, sin llamadas en memoria a Pedidos.
- Persistir una reserva por `sagaId`, con estados `ACTIVE`, `REJECTED` y `RELEASED`, resultado histórico y marca `cancelledBeforeCreation`.
- Reservar todas las líneas o ninguna; distinguir producto desconocido e insuficiencia, con prioridad del primero.
- Liberar una sola vez y responder siempre. Una liberación anticipada impide reservar; una reserva repetida tras liberar una reserva existente devuelve su éxito histórico, sin volver a descontar.
- Registrar respuestas en un outbox separado de Inventario y publicarlas en `ordering.checkout-replies` con clave `sagaId`, mediante relay confirmado.
- Crear las dos tablas de Inventario en V18; V19 sigue reservada a `checkout_saga`.
- Mantener los eventos `StockLevelChanged` por cada cambio real de saldo, atómicos con la reserva y su respuesta.
- Declarar el topic de comandos y su DLT. Adaptar localmente la política común de fallos, sin depender de clases de `ordering`.
- Cubrir las cuatro secuencias de compensación, reservas, duplicados, atomicidad, concurrencia, relay y fallos del consumidor.

## Capabilities

### New Capabilities

Ninguna: el comportamiento pertenece a la capacidad existente de Inventario.

### Modified Capabilities

- `inventory`: añadir reservas de checkout durables por mensajes, compensaciones y respuestas; precisar que un rechazo no publica eventos de cambio de saldo, pero sí su respuesta de checkout.

## Impact

- Código futuro: `inventory.domain`, `inventory.application` y adaptadores/configuración de Inventario; extensión por lotes de su persistencia de stock sin cambiar las firmas ni el comportamiento síncronos.
- Persistencia futura: `stock_reservation` e `inventory_checkout_outbox`, ambas de Inventario, en una nueva migración V18. `inventory_stock_outbox` conserva su finalidad, esquema y relay.
- Mensajería: contratos v1 existentes de los cinco mensajes de Inventario, sin cambios en `api/events/`; declaraciones y configuración según `docs/events.md`.
- Documentación futura: `docs/events.md`, glosario y relaciones de `docs/architecture/workspace.dsl`. El mapa de contextos y los guardianes requieren tareas PERSONA previas.
- Prerrequisitos humanos: registrar dueños y relación Kafka en el mapa y `TableOwnershipTest`, actualizar `SchemaIT` a V18 y preparar la base/configuración común de tests para limpieza, consumidor y topic de respuestas.
- Sin dependencias nuevas, cambios HTTP ni modificaciones de los manejadores protegidos de Pedidos. La adaptación local de la política fue elegida porque importarla rompería las fronteras de los ADR 0013 y 0014.

## Non-goals

- Implementar el orquestador, `checkout_saga`, pagos, timeouts de la SAGA o API 202.
- Cambiar la reserva síncrona actual, el POST de reservas, cancelaciones existentes o la creación actual de pedidos.
- Añadir `CONSUMED`, caducidad de reservas, nuevas reglas de catálogo o consultas a otros contextos.
- Tocar `handle-stock-shortage-after-payment`, contratos protegidos, reglas de ArchUnit o umbrales.
- Declarar `ordering.checkout-replies` en producción: pertenece al futuro orquestador y solo se crea en configuración común de test para este change.
- Implementar código en esta propuesta, archivar o sincronizar especificaciones.
