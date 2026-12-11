# Proposal

## Why

Con la pasarela lenta, cuando la devolución falla (circuito abierto, bulkhead lleno o timeout), el participante de Pagos relanza `PaymentGatewayInfrastructureException` y la política del consumidor la reintenta sin límite. Con `CONCURRENCY = 1` eso bloquea el único hilo de consumo: los cobros que esperan detrás se encolan y sus pedidos terminan en `PAYMENT_TIMEOUT` en vez de fallar rápido con `PAYMENT_GATEWAY_UNAVAILABLE`. Es un bloqueo en cabeza de cola.

## What Changes

- Si la llamada de devolución falla, el participante confirma el mensaje SIN responder y SIN reintentarlo en el consumidor. El pago queda en `REFUNDING`. La SAGA ya reenvía `RefundPayment` al vencer `refund-timeout` (máx. 3 reintentos; después `COMPENSATION_STUCK` con alerta, lab S22); se verifica que ese camino existe y funciona en ordering.
- Un `RefundPayment` reenviado con el pago en `REFUNDING` retoma la llamada con la misma `Idempotency-Key` `refund-{sagaId}`: una sola devolución en el oráculo.
- Un fallo de la devolución nunca va al DLT ni bloquea el consumo de otros comandos. Con el circuito abierto, una devolución fallida seguida de un `CapturePayment` de otra saga se procesa enseguida (`PaymentUnavailable`).
- Observabilidad: payments-service registra cada transición de estado del circuito `paymentGateway` en el log, a nivel INFO, con el formato exacto `circuit-breaker paymentGateway state <DESDE> -> <HACIA>`.
- El escenario de spec «Devolución fallida se reintenta como infraestructura» deja de ser cierto y se reemplaza por escenarios que reflejan el nuevo comportamiento.

## Capabilities

### New Capabilities

(Ninguna.)

### Modified Capabilities

- `payments-checkout`: la devolución con fallo de pasarela deja de reintentarse como infraestructura en el consumidor; el comando se confirma sin responder, el pago queda `REFUNDING` y la SAGA reenvía la devolución.
- `payment-gateway`: el circuito `paymentGateway` registra en el log cada transición de estado con un formato exacto.

## Impact

- `payments-service`: `TransactionalRefundPayment` (config), `KafkaConsumerFailurePolicy` (deja de clasificar el fallo de devolución como infraestructura), eliminación de `PaymentGatewayInfrastructureException`, nuevo consumidor de eventos del `CircuitBreakerRegistry` para el log de transiciones y su cableado en `PaymentCheckoutConfiguration`.
- `payments-service` (tests): `KafkaConsumerFailurePolicyTest`, `KafkaConsumerFailureHandlingTest`, un nuevo test de formato del log y un nuevo IT del escenario «devolución fallida no bloquea el siguiente cobro».
- `ordering`: sin cambios de código; se confirma que el reenvío de `RefundPayment` por `refund-timeout` ya existe y funciona (spec `checkout-saga`, «Presupuesto de reintentos por compensación»).
- Sin cambios de contrato HTTP, de esquema de eventos ni de configuración protegida.

## Non-goals

- No se cambia la política de reintentos de la captura ni de los fallos de persistencia/infraestructura general: solo la devolución deja de reintentarse en el consumidor.
- No se sube `CONCURRENCY` del listener ni se modifican timeouts, retry, circuito o bulkhead (zona protegida).
- No se toca el coordinador de ordering: el reenvío por `refund-timeout` y el paso a `COMPENSATION_STUCK` ya existen.
- No se reintroduce un reintento acotado de la devolución dentro del consumidor ni un endpoint o comando nuevo.
