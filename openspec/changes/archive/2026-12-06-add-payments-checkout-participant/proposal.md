# Proposal

## Why

payments-service solo autoriza por HTTP: aún no puede cobrar ni anular como participante durable del checkout. El paso 5 y parte del 6 del lab S22 necesitan compensaciones seguras y respuestas recuperables antes de conectar el orquestador.

## What Changes

- Consumir CapturePayment y RefundPayment de `payments.checkout-commands`, grupo `payments-checkout`.
- Conservar un pago con estado e identidad igual a sagaId, el importe fijado y la marca de anulación anticipada.
- Responder PaymentCaptured, PaymentDeclined y PaymentRefunded mediante outbox propio hacia `ordering.checkout-replies`, con clave sagaId.
- Hacer la anulación idempotente, conmutativa con la captura y sin rechazo por negocio; usar `capture-{sagaId}` y `refund-{sagaId}` frente a la pasarela simulada.
- Añadir una pasarela local persistente con comportamientos configurables por importe: aprobado, rechazado, sin respuesta y cobrado sin respuesta. Los dos últimos no bloquean el consumo ni emiten respuesta de captura.
- Declarar el topic de comandos y su DLT; aplicar localmente la política completa de fallos de `docs/events.md`.
- Probar las cuatro compensaciones exigidas, capturas aprobada/rechazada/duplicada, fallos de transporte, persistencia y compatibilidad HTTP.
- Documentar PaymentDeclined tras anulación previa como «no se cobró porque ya estaba anulado».

## Capabilities

### New Capabilities

- `payments-checkout`: participación durable de Pagos en el checkout, captura exacta, compensación, simulación de fallos y transporte recuperable de comandos y respuestas.

### Modified Capabilities

Ninguna. `payment-authorizations` sigue intacta. `order-event-publication` pertenece a Pedidos y solo sirve de referencia; no se amplía a Pagos. Los contratos pendientes de archivo de `define-checkout-messaging-contracts` se consumen sin modificarlos.

## Impact

- Implementación dentro de `payments-service/`: dominio, aplicación, adaptadores de mensajería/persistencia/pasarela y ensamblado.
- Migración aditiva V2 propia, esquema `payments`: pagos, movimientos de la pasarela simulada y outbox de respuestas; no se toca la V1 ni la secuencia de ordering.
- PERSONA: dependencias Kafka y Testcontainers Kafka en `payments-service/pom.xml`; configuración Kafka y `payments.fake-gateway.*` en `application.properties`; contenedor Kafka y preparación/limpieza de la base común de integración; actualización previa de propiedad e integración en el mapa de contextos.
- Documentación: `docs/events.md` y actualización mínima del mapa C4 para el participante, sin editar diagramas generados.
- Sin cambios incompatibles HTTP ni modificaciones de los cinco contratos v1 existentes.

## Non-goals

- Orquestador, `checkout_saga`, participante de Inventario y su outbox.
- API 202, cambios del pedido y retirada del endpoint de confirmación.
- Modificar el endpoint HTTP de autorizaciones, su seguridad, persistencia o regla de importe máximo.
- Reembolsos posteriores a una devolución del cliente, rotura de stock tras el cobro y hotspots abiertos del Event Storming.
- Declarar `ordering.checkout-replies` en producción; solo se crea desde la configuración común de test hasta que lo declare el orquestador.
- Una pasarela externa real, llamadas HTTP nuevas, módulo compartido de Kafka, nuevos contratos o implementación durante esta propuesta.
