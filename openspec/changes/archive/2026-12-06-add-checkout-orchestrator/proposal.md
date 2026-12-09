# Proposal

## Why

El dominio del checkout y sus participantes ya existen, pero falta el coordinador transaccional que conserve el progreso y entregue sus comandos sin perder efectos ante duplicados o concurrencia. Este change cubre los pasos 3 y 4a del lab S22 y el ADR 0021, antes de conectar la API HTTP.

## What Changes

- Persistir el snapshot completo en `checkout_saga`, migración V19, con versión optimista, plazo y una restricción única por pedido.
- Añadir `StartCheckout` para un pedido PENDING existente e importe/moneda recibidos, sin precios, reserva síncrona ni caller HTTP; repetir una solicitud compatible devuelve su progreso sin otra reserva.
- Añadir `HandleCheckoutReply`: cargar, aplicar el dominio existente y confirmar SAGA, efectos locales y comandos remotos en una sola transacción.
- Crear `checkout_command_outbox`, propio de ordering y separado del historial de pedidos, y su relay a Inventario/Pagos con clave y orden por `sagaId`.
- Declarar en producción `ordering.checkout-replies` y su DLT; consumir con `checkout-orchestrator`, validación v1 y política común de fallos.
- Confirmar localmente PENDING → PAID con el total fijado en la SAGA y rechazar PENDING → REJECTED con motivo en SAGA y `OrderRejected` v1. Mantener PAYING → PAID y los contratos HTTP actuales.
- Registrar compensaciones atascadas mediante log ERROR estructurado tras commit, sin nueva tabla de alertas; la SAGA es la fuente durable.
- Probar los casos de uso y las fronteras, atomicidad, publicación, duplicados, respuestas tardías y conflicto optimista; integrar Inventario real y respuestas contractuales de Pagos emitidas por los IT.

## Capabilities

### New Capabilities

- `checkout-orchestration`: inicio idempotente, coordinación durable y transaccional, publicación de comandos, consumo de respuestas y observabilidad local del checkout.

### Modified Capabilities

- `order-event-publication`: ampliar la publicación atómica a `OrderRejected` y confirmar desde PENDING con importe fijado y origen real, conservando escenarios y publicación del flujo anterior.

## Impact

- Código de ordering: aplicación y puertos, agregado `Order`, eventos/mappers, persistencia, mensajería y configuración del orquestador. El dominio `ordering.domain.checkout` no cambia.
- PostgreSQL: dos tablas nuevas en V19, sin reescribir V18 ni migraciones publicadas, sin copiar motivos a `orders`.
- Kafka: dos destinos de comandos existentes y nuevo consumidor de las seis respuestas; no llamadas en memoria a Inventario ni acceso a datos de Pagos.
- Documentación: actualizar `docs/events.md` y el C4 con evidencia de código; actualizar el mapa protegido mediante tarea PERSONA antes de implementar tablas y relaciones.
- Tareas PERSONA detalladas en el diseño: mapa de contextos, bases comunes de integración, SchemaIT V19, dueños de tablas y propiedades. No añadir dependencias ni alterar manejadores protegidos.
- Verificación de implementación: IT remotos de ordering, identity e Inventario; Verify `--fast`, nunca `--full` en este encargo.

## Non-goals

- No HTTP 202, retirada de `/confirmation`, cancelación 409 de compras en curso ni retirada de la reserva síncrona: change 4b.
- No búsqueda de vencidos, job, caso de uso de timeout o relanzamiento administrativo: change 5 y posteriores. Persistir plazos no los activa.
- No reinicio real del orquestador, historia de pasos, exposición de motivos en read models ni vista de soporte: change 6. La consulta de atascadas se difiere hasta definir esa vista.
- No integración contra el participante real de Pagos en estos IT ni afirmaciones sobre cobros reales basadas en respuestas simuladas.
- No tocar `handle-stock-shortage-after-payment`, changes ya aplicados, contratos protegidos, specs principales ni archivos archivados; no sincronizar ni archivar.
