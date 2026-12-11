# Tasks

## 1. Devolución sin reintento en el consumidor

- [x] 1.1 Cambiar `TransactionalRefundPayment.refund` (infrastructure/config) para capturar solo los fallos pasajeros de la pasarela (`HttpServerErrorException | ResourceAccessException | CallNotPermittedException | BulkheadFullException`) y devolver `start.detail()` sin llamar a `complete`, dejando el pago en `REFUNDING`, sin publicar `PaymentRefunded` y registrando un WARN con el `sagaId` y la causa. Un `HttpClientErrorException` (4xx) NO se absorbe: propaga. Verifica con el test unitario de config con @DisplayName «Devolución fallida queda en REFUNDING sin responder» (método `should_leave_payment_refunding_without_reply_when_gateway_refund_fails`, que también comprueba el WARN) y con el test @DisplayName «Una devolución rechazada con 4xx no se absorbe» (método `should_propagate_when_gateway_refund_returns_client_error`).
- [x] 1.2 Eliminar `PaymentGatewayInfrastructureException` y su rama en `KafkaConsumerFailurePolicy.isInfrastructure`. Verifica ajustando `KafkaConsumerFailurePolicyTest` (la familia de infraestructura pasa de «ocho» a «siete») y retirando de `KafkaConsumerFailureHandlingTest` el test con @DisplayName «Devolución fallida se reintenta como infraestructura».

## 2. Observabilidad del circuito

- [x] 2.1 Crear `PaymentGatewayCircuitBreakerLogger` (package-private, infrastructure/config) que registre en INFO cada transición del circuito `paymentGateway` con el formato exacto `circuit-breaker paymentGateway state <DESDE> -> <HACIA>`, y cablearlo como `@Bean` en `PaymentCheckoutConfiguration`. Verifica con el test unitario con @DisplayName «El circuito registra sus transiciones de estado» (método `should_log_state_transition_with_exact_format_when_circuit_changes_state`) que captura la línea con un `ListAppender` de Logback.

## 3. Escenarios de integración del reenvío y el no-bloqueo

- [x] 3.1 Añadir el IT con @DisplayName «Devolución reenviada retoma la llamada con la misma clave»: una devolución que falla y se reenvía con el pago en `REFUNDING` retoma la llamada con `refund-{sagaId}` y deja una sola devolución en la pasarela.
- [x] 3.2 Añadir el IT con @DisplayName «Devolución fallida no bloquea el siguiente cobro»: con el circuito forzado abierto, una devolución fallida seguida de un `CapturePayment` de otra saga responde `PaymentUnavailable` en menos de 1 s desde que se envía el comando, sin DLT y con la saga fallida en `REFUNDING`.

## 4. Verificación

- [x] 4.1 Confirmar en ordering que el reenvío por `refund-timeout` existe y funciona sin cambios de código: `CheckoutSaga.on(CheckoutTimeout)` reenvía `RefundPayment` vía `retryCompensation(REFUND_PAYMENT, ...)` y los escenarios «Reintento de anulación de cobro» y «Anulación de cobro agota reintentos» de `checkout-saga` siguen en verde.
- [x] 4.2 Ejecutar `bash ./verify-quality.sh --fast` en la raíz y, en payments-service, los IT tocados con `bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=<Clase>`; corregir las causas de cualquier violación de ArchUnit, Checkstyle, SpotBugs o PMD que introduzca el cambio.
