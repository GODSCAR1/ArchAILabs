# Decisiones de PERSONA — 2026-12-08

Fuente: respuestas explícitas de Oscar en la conversación de propuesta. Sustituyen las preguntas
del esqueleto `add-checkout-invoice-step`, renombrado a `add-billing-participant`.

| Id | Decisión aprobada | Entrega |
|---|---|---|
| D1 | Módulo `billing` en ordering-service, participante Kafka con canal de comandos y outbox propios; sin llamadas en memoria ni persistencia compartida entre contextos (ADR 0014). | Este change |
| D2 | Factura simulada durable, no fiscal: id de factura, orderId, sagaId, importe, moneda e issuedAt. Facturación es dueña exclusiva. | Este change |
| D3 | `IssueInvoice` → `InvoiceIssued`, solo éxito, idempotencia por sagaId; sin rechazo de negocio ni respuesta de fallo técnico. | Este change |
| D4 | Reintentos ilimitados cada 30 s; WARN y retries observables desde el tercer vencimiento. Progreso solo al solicitar, al cruzar el umbral una vez y al emitir; no por cada reintento. Sin atasco ni endpoint nuevo. | Activación posterior; contrato/lectores preparados aquí |
| D5 | Pedido PAID mientras espera; SAGA COMPLETED al recibir InvoiceIssued. Detalle del cliente sin cambios, espera visible solo en soporte. | Activación posterior; lectores preparados aquí |
| D6 | OrderCheckoutProgressed v2; consumidores leen v1/v2 antes de activar productor v2. Contrato y ejemplo en api/events como propuesta PERSONA. | Contrato/lectores aquí; productor después |
| D7 | Migración nueva expandir para añadir plazo de factura de 30 s a política persistida de todas las filas, activas incluidas; no editar V19, reabrir COMPLETED ni facturar retroactivamente. | Solo segundo change |

ADR nuevo: siguiente número libre observado **0022**, «Facturación como participante de la SAGA»,
cita ADR 0021. ADR y actualización de context-map se proponen aquí para que PERSONA los aplique.
Recomprobar número antes de publicar el ADR.

## División autorizada

1. **add-billing-participant**: módulo, contratos, lectores v1/v2 y propuestas humanas. No activa
   el paso, no modifica CheckoutSaga, no produce v2 ni añade el plazo a checkout_saga.
2. **activate-checkout-invoice-step**: no se crea ahora. Incluirá primero los tests de transición
   del dominio desde su delta acordado; después SAGA/orquestador, productor v2, migración del
   plazo, timeouts, historial acotado e invariantes: COMPLETED tiene una factura, FAILED ninguna.

No hay autorización para implementar en esta conversación. Las propuestas de `person/` no son
ventanas de edición ni permisos para tocar sus destinos protegidos.
