# Proposal

## Why

La pasarela de pagos de `payments-service` vive hoy dentro del proceso (`FakePaymentGateway` + la tabla `payments.fake_gateway_operation`). Para medir la línea base de resiliencia del lab S25 (paso 1) hace falta que el cobro sea una llamada HTTP real a una pasarela externa simulada (WireMock detrás de Toxiproxy); con la pasarela en el proceso no existe la dependencia lenta que se quiere reproducir.

## What Changes

- Sustituir `FakePaymentGateway` (y `FakePaymentGatewayBehavior`) por un adaptador HTTP que implemente el puerto `PaymentGateway` **sin cambiar su firma** (`capture`, `refund`), sobre un cliente `@HttpExchange` del grupo `spring.http.serviceclient.payment-gateway`. `spring-boot-starter-restclient` (lo añade la persona) deja que Boot aplique la base URL y los timeouts del grupo.
- Definir el contrato HTTP de la pasarela simulada: captura y devolución, cabecera `Idempotency-Key` con las claves que ya usa el repo (`capture-{sagaId}`, `refund-{sagaId}`) y respuestas por importe que conservan el comportamiento actual (aprobado 10.00, rechazado 20.00 como 400 de tarjeta rechazada, sin respuesta 30.00, cobrado sin respuesta 40.00).
- Añadir los stubs de WireMock en `docker/payment-gateway-mock/mappings/` (los monta `compose.yaml`).
- Migrar a WireMock los tests que dependen de `FakePaymentGateway` o de `fake_gateway_operation` (en `payments-service` y en la raíz, p. ej. `CheckoutPaymentsParticipantIT`), demostrando un único cargo por el journal de WireMock. **No** se borra la tabla `fake_gateway_operation` (expandir/contraer: se retira en un PR aparte).
- Dejar la llamada a la pasarela **dentro** de la transacción y **sin** timeouts explícitos, retry ni circuit breaker: es la línea base "sin protección" que se arregla en el change 2.
- Añadir el script de carga `bench/k6-resilience.js` y el runner `bench/run-resilience.sh` para el homelab, y la tabla del paso 1 en `docs/lab-s25.md`.

## Capabilities

### New Capabilities

- `payment-gateway`: contrato HTTP de la pasarela de pagos externa simulada (operaciones de captura y devolución idempotentes por `Idempotency-Key` y selección del resultado por importe).

### Modified Capabilities

- `payments-checkout`: el requisito "Simulación configurable por importe" deja de depender de la configuración local `payments.fake-gateway.*` y pasa a la pasarela externa simulada; la selección por importe y sus valores iniciales (10.00, 20.00, 30.00, 40.00) se conservan.

## Impact

- `payments-service`: puerto `PaymentGateway` (sin cambio de firma), nuevo cliente y adaptador HTTP, cambios en el ensamblado de `PaymentCheckoutConfiguration`, borrado de `FakePaymentGateway` y `FakePaymentGatewayBehavior`.
- Tests: `payments-service` (IT del participante y unitarios de la pasarela) pasan de leer `payments.fake_gateway_operation` a leer el journal de WireMock. En la raíz, `CheckoutPaymentsParticipantIT` se adapta, pero `CheckoutPaymentsLedger` (el oráculo monetario que lee `fake_gateway_operation`) y `CheckoutFailurePathsSupport` son zona protegida (`scripts/protected-tests.txt`): el cambio exacto que necesitan se pide a una persona en `design.md` y `tasks.md`.
- Infraestructura: stubs de WireMock (`docker/payment-gateway-mock/mappings/`), script y runner de carga (`bench/`), registro del lab (`docs/lab-s25.md`).
- `compose.yaml`, `docker/toxiproxy/` y la propiedad `spring.http.serviceclient.payment-gateway.base-url` ya están listos (change 0). El starter `spring-boot-starter-restclient` lo añade la persona; el change no edita `pom.xml`. La tabla `payments.fake_gateway_operation` y las propiedades `payments.fake-gateway.*` quedan como deuda a retirar por una persona en un PR aparte (zona protegida `application*` y migraciones).

## Non-goals

- No se añade resiliencia: sin timeouts explícitos, sin retry, sin circuit breaker, sin bulkhead, y la llamada sigue dentro de la transacción (eso es el change `payment-gateway-resilience`).
- No se retira la tabla `payments.fake_gateway_operation` ni las propiedades `payments.fake-gateway.*`; el agente no edita `pom.xml` (la persona añade `spring-boot-starter-restclient`), ni `application*`, `compose.yaml`, `IntegrationTest*`, `scripts/`, `docs/adr/` ni los guardianes `CheckoutPaymentsLedger`/`CheckoutFailurePathsSupport` (`scripts/protected-tests.txt`).
- No se cambia la SAGA ni el puerto `PaymentGateway`; no se toca la API HTTP de autorizaciones.
- No se rellena la tabla de medidas del paso 1: la línea base la mide Oscar con el script de carga en el homelab; este change entrega el script, el runner y la tabla vacía.
