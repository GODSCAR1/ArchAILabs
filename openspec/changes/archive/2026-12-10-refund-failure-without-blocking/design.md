# Design

## Context

El participante de Pagos procesa `payments.checkout-commands` con un listener de `CONCURRENCY = 1` (zona protegida). La devolución se ejecuta en `TransactionalRefundPayment` (config) en tres tramos: transacción 1 fija el pago en `REFUNDING` (`RefundPaymentService.start`), la pasarela se llama fuera de transacción y transacción 2 confirma (`RefundPaymentService.complete`, que publica `PaymentRefunded` por el outbox). Hoy `callGateway` relanza `PaymentGatewayInfrastructureException`, que `KafkaConsumerFailurePolicy` clasifica como infraestructura y reintenta sin límite, bloqueando el hilo único. Ver proposal.md (Why).

El coordinador de ordering ya reenvía `RefundPayment` al vencer `refund-timeout` (`CheckoutSaga.on(CheckoutTimeout)` → `retryCompensation(REFUND_PAYMENT, ...)`, máx. 3 reintentos y después `COMPENSATION_STUCK` con alerta). No hay cambio de código en ordering.

## Goals / Non-Goals

**Goals:**

- Que un fallo de la devolución no bloquee el consumo ni vaya al DLT: el comando se confirma, el pago queda `REFUNDING` y la SAGA reintenta.
- Que la devolución sea idempotente por `refund-{sagaId}` también al reintentarla la SAGA.
- Que cada transición del circuito `paymentGateway` quede en el log con un formato exacto.

**Non-Goals:**

- No se cambia la cadena retry/circuito/bulkhead ni `CONCURRENCY` ni timeouts (zona protegida).
- No se reintroduce un reintento acotado de la devolución dentro del consumidor.
- No se toca el dominio de pagos ni el de ordering (la transición `startRefund` → `REFUNDING` ya devuelve `needsGateway() = true` para un pago en `REFUNDING`, de modo que un reenvío retoma la llamada sin cambios de agregado).

## Decisions

### 1. Tragar solo los fallos pasajeros en `TransactionalRefundPayment`

`refund(...)` captura exactamente cuatro causas pasajeras — `HttpServerErrorException` (5xx), `ResourceAccessException` (timeout/transporte), `CallNotPermittedException` (circuito abierto) y `BulkheadFullException` (límite de concurrencia lleno) — y devuelve `start.detail()` sin llamar a `complete`. El pago queda `REFUNDING` (ya fijado por `start`), no se publica `PaymentRefunded` y el mensaje se confirma en el listener. Al absorber, registra un WARN con el `sagaId` y la causa (la excepción, que no arrastra el cuerpo remoto ni datos personales) para que la devolución pendiente no sea silenciosa. El reenvío posterior de la SAGA vuelve a `startRefund()`, que para `REFUNDING` devuelve `needsGateway() = true`, y reintenta la pasarela con la misma clave `refund-{sagaId}`.

Un 4xx al devolver (`HttpClientErrorException`) NO se absorbe: reintentar no arregla un rechazo del oráculo. Propaga y sigue la política de fallos inesperados de `KafkaConsumerFailurePolicy` (100, 200 y 400 ms y después DLT).

- **Alternativa descartada**: capturar `RestClientException`, la superclase de los 4xx y los 5xx. Absorbería también un rechazo de negocio y lo convertiría en una devolución pendiente que nunca se resolvería por sí sola.
- **Alternativa descartada**: tragar en `PaymentCheckoutListener`. El listener es un traductor sin reglas; la decisión de confirmar-sin-responder es del caso de uso, y dejarla en config conserva la frontera hexagonal.
- **Alternativa descartada**: reintento acotado en el consumidor (p. ej. 3 reintentos y luego confirmar). Añade estado y no aporta: la SAGA ya reintenta de forma durable y observable.

### 2. Eliminar `PaymentGatewayInfrastructureException`

Deja de lanzarse y su única función era marcar la devolución como infraestructura reintentable. Se borra la clase y la rama `isInfrastructure` de `KafkaConsumerFailurePolicy` que la reconocía. La clasificación de infraestructura queda para los fallos de persistencia, Kafka y Mongo, que siguen reintentándose.

- **Alternativa descartada**: conservar la clase y la clasificación "por si acaso". Sería código muerto y una rama que ya no protege nada.

### 3. Observabilidad del circuito con el event publisher del `CircuitBreakerRegistry`

Clase nueva `PaymentGatewayCircuitBreakerLogger` (package-private, `infrastructure/config`, estilo `SagaGate`): en su constructor obtiene el `CircuitBreaker` `paymentGateway` del `CircuitBreakerRegistry` inyectado y registra `getEventPublisher().onStateTransition(...)`, que registra con SLF4J a nivel INFO `circuit-breaker paymentGateway state <DESDE> -> <HACIA>` tomando `StateTransition.getFromState()`/`getToState()`. Se expone como `@Bean` en `PaymentCheckoutConfiguration`.

- No usa `@EventListener`: resilience4j tiene su propio bus de eventos, así que la regla `event_listeners_live_only_in_adapters` no aplica y no se introduce una dependencia de Spring en el dominio/aplicación.
- **Alternativa descartada**: `@EventListener` sobre `CircuitBreakerOnStateTransitionEvent`. Funciona, pero mezcla el bus de Spring con el de resilience4j y obliga a ubicar el oyente en `adapters`; el event publisher del registry es el mecanismo que pide el enunciado.

### 4. Estrategia de pruebas

- **Formato del log (unitario, sin Spring)**: `PaymentGatewayCircuitBreakerLoggerTest` construye el logger con `CircuitBreakerRegistry.ofDefaults()`, fuerza `transitionToOpenState()` y captura con un `ListAppender` de Logback la línea exacta `circuit-breaker paymentGateway state CLOSED -> OPEN` a nivel INFO.
- **No bloqueo (IT)**: nuevo IT en `PaymentCheckoutITSupport` con el circuito forzado abierto (`transitionToForcedOpenState()`); una devolución fallida seguida de un `CapturePayment` de otra saga responde `PaymentUnavailable` en menos de 1 s desde que se envía el comando, sin DLT y con la saga fallida en `REFUNDING`.
- **Actualización de unitarios**: `KafkaConsumerFailurePolicyTest` (la familia «ocho» pasa a «siete» y un 4xx de la pasarela se clasifica como inesperado) y `KafkaConsumerFailureHandlingTest` (se retira el test «Devolución fallida se reintenta como infraestructura»).
- **Traga el fallo pasajero (unitario, config)**: en `PaymentCheckoutConfigurationTest` (o test propio de `TransactionalRefundPayment`), un `gateway.refund` que lanza `HttpServerErrorException` deja el pago en `REFUNDING`, no publica respuesta, no lanza y registra un WARN con el `sagaId` y la causa. El mismo test comprueba que un `HttpClientErrorException` sí propaga y deja el pago en `REFUNDING`.

## Risks / Trade-offs

- [Si la pasarela nunca se recupera, la SAGA agota los 3 reintentos y queda `COMPENSATION_STUCK`] → Es el camino diseñado en lab S22 (alerta y relanzamiento solo ADMIN); la devolución no se pierde, queda observable y relanzable.
- [Una devolución que realmente se cobró pero no respondió puede reintentarse tras `refund-timeout`] → Idempotente por `refund-{sagaId}`: el oráculo (WireMock) no duplica la devolución.
- [Perdemos el reintento inmediato dentro del consumidor] → Aceptado: el reintento pasa a ser por la SAGA, con plazo de 30 s; a cambio ningún cobro espera detrás de una devolución rota.

## Reglas de arquitectura

Dependencias entre módulos que comprobará ArchUnit (todo el cambio vive en `payments-service`; no hay dependencias nuevas entre módulos):

- `PaymentGatewayCircuitBreakerLogger` y `TransactionalRefundPayment` dependen solo de `io.github.resilience4j.circuitbreaker`, `org.slf4j` y el dominio de pagos; no importan Spring en `domain`/`application` (`domain_is_free_of_frameworks`, `application_is_free_of_frameworks`).
- `PaymentCheckoutConfiguration` (config) puede inyectar el `CircuitBreakerRegistry` de resilience4j: es ensamblaje, no lógica de negocio (`layers_only_point_towards_the_domain`).
- La clase nueva es package-private y solo la instancia `config` (`adapter_classes_are_public_only_when_config_wires_them`); no usa `@EventListener` (`event_listeners_live_only_in_adapters`).
- `domain` y `application` de pagos no cambian, por lo que `core_does_not_depend_on_http_clients` sigue satisfecho (el cliente HTTP sigue en `adapters/out/gateway`).

## Migration Plan

- Despliegue de un solo servicio (`payments-service`); no hay migración de datos ni cambio de contrato. ordering no requiere redeploy.
- Rollback: revertir `TransactionalRefundPayment.refund` al comportamiento actual (relanzar) es trivial; el log del circuito no altera comportamiento.
