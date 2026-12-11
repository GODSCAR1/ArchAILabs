# Proposal

## Why

La pasarela de pagos externa se llama dentro de la transacción del comando y sin protección: una degradación (latencia, caída) retiene la conexión `idle in transaction` y hace que el checkout falle lentamente (60 s hasta `FAILED` en la línea base del lab S25). El participante de Pagos debe volverse resiliente —retry + circuit breaker + bulkhead con cobro idempotente— y la captura debe salir de la transacción para que un fallo de la pasarela deje de degradar el camino del checkout.

## What Changes

- **Cadena de resiliencia en el adaptador de la pasarela** (instancia `paymentGateway`): `@Retry` (exterior, único con fallback) + `@CircuitBreaker` + `@Bulkhead`. El método anotado lanza y la traducción a resultado ocurre fuera de la cadena, de modo que las anotaciones ven los fallos reales.
- **Clasificación explícita**: reintenta 503, 500/502/504, errores de conexión y timeouts (seguro por la `Idempotency-Key`); nunca 400 ni los rechazos del circuito/bulkhead. El circuito registra lo mismo e ignora 4xx y `BulkheadFullException`.
- **Resultado «no lo sé» tras agotar reintentos**: si algún intento falló después de enviar la petición, el resultado es incierto (`CAPTURED_NO_RESPONSE`), aunque el último intento fuera conexión rechazada o 503. Un 200 posterior con la misma clave es definitivo.
- **Fallback por motivo**: circuito abierto → `PaymentGatewayUnavailable`; bulkhead lleno → `PaymentCapacityExceeded`. Ambos son «seguro que no se cobró».
- **Fuera de la transacción**: captura (y devolución) partidas en tres tramos —transacción 1 (fijar el pago en captura en curso, con el bloqueo actual), llamada a la pasarela sin transacción y transacción 2 (resultado y outbox). Un reenvío del comando no cobra dos veces gracias a `Idempotency-Key capture-{sagaId}`.
- **Fallo rápido con motivo claro hacia la SAGA** (decisión de Oscar): nueva respuesta `PaymentUnavailable` con `reason` (`PAYMENT_GATEWAY_UNAVAILABLE` o `PAYMENT_CAPACITY_EXCEEDED`), espejo del patrón `StockRejected`. La SAGA libera stock sin devolución y conserva el motivo. Implica ampliar el vocabulario cerrado `reason` de `order-checkout-progressed` (v1/v2) y `order-rejected` (v1): **cambio de contrato que puede romper consumidores** (ver `design.md`).
- **Valores de resiliencia derivados de la medición** (p99 3–4 ms, concurrencia 1, timeout de SAGA 30 s): timeouts por intento, `slowCallDurationThreshold`, reintentos con backoff+jitter, `maxConcurrentCalls` y `waitDurationInOpenState`, con presupuesto de tiempo ≪ 30 s. Las propiedades de producción y del perfil de test son zona protegida (petición a la persona).
- **Tests con WireMock** de los escenarios de la pasarela (transitorio 503→200, caída→circuito abierto, lenta→presupuesto, recuperación, 400×50, 25 simultáneos) y del escenario de cobro idempotente (primer POST lento, segundo 200, misma clave, un único cargo).

## Capabilities

### New Capabilities

Ninguna: la resiliencia del adaptador se incorpora a `payment-gateway`, que ya posee el contrato de la pasarela.

### Modified Capabilities

- `payment-gateway`: cadena retry + circuit breaker + bulkhead, clasificación de fallos y resultados derivados (incluidos los dos resultados «seguro que no se cobró»).
- `payments-checkout`: captura/devolución fuera de la transacción, estado de captura en curso, y nueva respuesta durable `PaymentUnavailable` para pasarela no disponible o capacidad excedida, con recuperación sin doble cobro.
- `checkout-saga`: respuesta `PaymentUnavailable` que libera stock sin devolución y conserva motivos nuevos (`PAYMENT_GATEWAY_UNAVAILABLE`, `PAYMENT_CAPACITY_EXCEEDED`).
- `checkout-messaging-contracts`: nuevo tipo de respuesta `PaymentUnavailable` con `payload.reason`.
- `order-events-contract`: ampliación del vocabulario `reason` de `OrderRejected` y `OrderCheckoutProgressed`.

## Impact

- **payments-service**: `PaymentGatewayAdapter`, puerto `PaymentGateway`, dominio de `Payment` (estado de captura en curso y respuesta de indisponibilidad), servicios y configuración de transacciones (tres tramos), excepciones de dominio nuevas, stubs de WireMock y tests.
- **ordering** (solo checkout): `CheckoutReply`, `CheckoutSaga`, mappers de respuestas y migración del `CHECK` de `checkout_saga.reason`.
- **Contratos protegidos** (`api/events/`): nuevo `payment-unavailable.v1.{schema,example}.json` y ampliación del `reason` de `order-checkout-progressed` y `order-rejected` (petición a la persona).
- **Propiedades protegidas**: `resilience4j.*` de producción y del perfil de test (petición a la persona).
- **Migraciones**: payments-service `V3` (estado `CAPTURING`/`UNAVAILABLE` en `checkout_payment`) y ordering `V22` (`CHECK` de `checkout_saga.reason`) — zona protegida, petición a la persona.
- No se tocan `ordering` fuera del checkout, ni el gateway, ni los cambios de `catalog-prices-fallback` y `gateway-circuit-breakers` (otros agentes).

## Non-goals

- No cambiar el contrato HTTP de la pasarela simulada ni los importes que seleccionan sus resultados.
- No reintentar en el gateway ni en otra capa: solo reintenta el adaptador.
- No cachear stock ni leer de caché para decidir un cobro.
- No cambiar la semántica de los modos sin respuesta ya existentes (`NO_RESPONSE`/`CAPTURED_NO_RESPONSE`) ni convertirlos en rechazo definitivo.
- No decidir el mecanismo exacto de evolución del `reason` en los contratos publicados (nueva versión vs aceptación explícita): queda como petición a la persona en `design.md`.

## Preguntas abiertas y bloqueos

Resueltas con Oscar (opción 1): nueva respuesta `PaymentUnavailable` + motivos nuevos. Quedan como peticiones a la persona (zona protegida) el detalle de la evolución del `reason` en `api/events/`, las migraciones de `checkout_saga` y de `checkout_payment`, y las propiedades `resilience4j.*`. No se implementa hasta que esas ediciones protegidas estén autorizadas.
