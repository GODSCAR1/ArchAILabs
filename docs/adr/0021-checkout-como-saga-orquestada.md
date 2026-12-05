# ADR 0021 — El checkout es una SAGA orquestada por mensajes

- Estado: aceptado (lab S22, 2026-12-05; decisiones de Oscar Torrens durante la propuesta del change `specify-checkout-saga-domain`)
- Modifica: ADR 0015, punto 1 ("un pedido no nace sin reserva"), y ADR 0014, excepción de `InventoryFacade.reserve` como efecto síncrono. El resto de los dos sigue vigente, incluida la rotura de stock tras el cobro del ADR 0015 (`handle-stock-shortage-after-payment`).
- Evidencias: `docs/lab-s22-enunciado.md`, `openspec/changes/specify-checkout-saga-domain/design.md`, `ordering.domain.checkout`
- Relacionados: ADR 0013 (contextos), 0014 (integración), 0015 (reserva), 0017 (servicios), 0018 (CQRS), 0020 (stock por eventos)

## Contexto

- Hoy el checkout encadena una reserva síncrona en memoria (`CreateOrderService` → `InventoryFacade.reserve`) y una autorización HTTP posterior (`POST /api/orders/{id}/confirmation`). Si el pago se rechaza, la reserva se queda; si ordering-service se reinicia entre los dos pasos, nadie retoma la compra.
- Inventario es un módulo de ordering-service con la misma base de datos. payments-service es un servicio aparte que hoy solo autoriza por HTTP.
- El lab S22 pide una SAGA orquestada, persistente y recuperable, con comandos y respuestas por Kafka a través del outbox.

## Decisión

1. **Orquestación, no coreografía.** `CheckoutSaga` (`ordering.domain.checkout`, dominio puro) es el único sitio donde está el flujo: un `on(...)` por respuesta, timeout y relanzamiento; cada transición empieza comprobando el estado. El orquestador coordina; las reglas de stock y de pago las decide cada participante.
2. **Pasos:** crear el pedido en PENDING (compensable: rechazar) → reservar stock (compensable: liberar; 10 s) → **cobrar (pivote**: anular; 30 s) → confirmar el pedido (reintentable). Confirmar y rechazar son comandos locales que se aplican al pedido en la misma transacción que procesa la respuesta, sin estados propios.
3. **Estado persistido y comandos en la misma transacción.** La SAGA se guarda en `checkout_saga` (migración V19, con optimistic locking; la V18 es la tabla de reservas de inventario como participante, que llega antes) y sus comandos remotos salen por el outbox de ordering en la misma transacción. Nunca `KafkaTemplate.send` directo ni estado solo en memoria.
4. **Mensajes, no HTTP.** Comandos y respuestas son contratos versionados (reglas de `docs/events.md`), todos con `sagaId`, que es también la clave de partición. Un participante caído solo retrasa la SAGA.
5. **Inventario participa como si fuera remoto.** Recibe `ReserveStock`/`ReleaseStock` por Kafka y responde por su propio outbox; no llama a `ordering` ni se le llama en memoria para el checkout. Compromiso aceptado: con la misma base de datos bastaría una transacción local ("la mejor SAGA es la que no necesitas"). Se elige por el objetivo del lab y para dejar el módulo listo para extraerse.
6. **payments-service** añade Kafka, outbox, captura y anulación. La anulación usa la clave de idempotencia `refund-{sagaId}` y responde siempre, también al repetirse.
7. **Compensaciones:** idempotentes (entidad con estado, nunca `DELETE`), conmutativas con su acción (marca si llegan antes) y sin rechazo por negocio. Se ejecutan en orden inverso y solo sobre lo que llegó o pudo llegar a ejecutarse.
8. **Un timeout es "no lo sé".** Timeout de reserva → liberar. Timeout de cobro → anular (`REFUNDING_PAYMENT`) y después liberar. Cada compensación tiene tres reintentos; agotados, `COMPENSATION_STUCK` (no terminal) con alerta y relanzamiento administrativo, nunca un `UPDATE` manual. Un `PaymentCaptured` tardío no hace avanzar la SAGA, pero repite la anulación si la SAGA llegó a pedir el cobro.
9. **Pedido y API:** `POST /api/orders` crea el pedido en PENDING, fija el importe con los precios de ese momento, arranca la SAGA y responde 202 con `Location`. Se retira `POST /api/orders/{id}/confirmation` (cambio incompatible aceptado en oasdiff). Pedido confirmado = `PAID` (se conserva por contratos y vistas); se añade `REJECTED` con motivo, que se aplica cuando terminan las compensaciones. Mientras la SAGA está en curso el pedido sigue PENDING y no se puede cancelar (409, bloqueo semántico).
10. **Nueva lectura del ADR 0015, punto 1:** el pedido ya puede existir antes de la reserva, pero **no se confirma sin reserva**: un PENDING sin reserva confirmada termina REJECTED tras compensar. El historial del pedido sale de sus eventos en `ordering.order-events` (`Order` no es event-sourced).

## Consecuencias

- (+) Un cobro rechazado o un reinicio ya no dejan stock retenido ni compras huérfanas: la fila de `checkout_saga` dice en qué punto está cada compra.
- (+) El flujo se lee, se prueba y se dibuja en un solo sitio; añadir un paso (la factura del paso 10) toca el orquestador y el participante nuevo.
- (−) Más piezas: tabla de SAGA, topics de comandos y respuestas, outbox y relay en payments-service, y un job de timeouts.
- (−) Pérdida de aislamiento: hay pedidos PENDING con stock reservado y sin cobrar visibles; el cliente ve "procesando" tras el 202.
- (−) Cambios incompatibles de API y de estados: 201 → 202, retirada de `/confirmation`, `REJECTED` y `OrderRejected` v1 (consumidores antes que productores).
- (−) Inventario paga el coste de un participante remoto sin necesitarlo hoy.

## Alternativas

- **Coreografía por eventos:** descartada; el flujo tiene compensaciones y plazos, y repartido entre servicios no se puede leer ni consultar el estado de una compra.
- **Llamadas HTTP síncronas con reintentos:** descartada; un timeout obliga a adivinar si se cobró, y exige que todos los participantes estén arriba a la vez.
- **Transacción local con Inventario y solo el pago como paso remoto:** técnicamente suficiente con la base de datos compartida, descartada para el lab por el punto 5.
- **Pedido que solo nace con la reserva hecha (ADR 0015 literal):** descartada; obliga a reservar de forma síncrona antes de crear la SAGA y deja la reserva fuera de su control.
