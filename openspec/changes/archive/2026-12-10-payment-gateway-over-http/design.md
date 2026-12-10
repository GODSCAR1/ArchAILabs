# Design

## Context

`payments-service` simula la pasarela en el proceso con `FakePaymentGateway` (clase `final` en `infrastructure.adapters.out.gateway`) y la tabla `payments.fake_gateway_operation`, que guarda cada movimiento en la transacción del comando y deduplica por `idempotency_key`. El puerto de salida es `PaymentGateway` (`capture(UUID sagaId, BigDecimal total, String currency) : CaptureOutcome` y `refund(...) : void`) y `CaptureOutcome` es `APPROVED | DECLINED | NO_RESPONSE | CAPTURED_NO_RESPONSE`. `CapturePaymentService`/`RefundPaymentService` invocan el puerto desde dentro de la transacción de `TransactionalCapturePayment`/`TransactionalRefundPayment`, y el agregado `Payment` decide el estado a partir del `CaptureOutcome` y solo vuelve a llamar a la pasarela si `needsGatewayCapture()`/`needsGatewayRefund()`.

El change 0 ya dejó en `compose.yaml` los servicios `payment-gateway-mock` (WireMock 3.13.1, montando `docker/payment-gateway-mock` en `/home/wiremock`) y `toxiproxy` (proxy `payment_gateway` → `payment-gateway-mock:8080`), y la propiedad `spring.http.serviceclient.payment-gateway.base-url=${PAYMENTS_GATEWAY_URL:http://localhost:8089}` en `application.properties`. En Compose, `PAYMENTS_GATEWAY_URL=http://toxiproxy:9091`. `payments-service/pom.xml` trae `spring-boot-starter-webmvc` (con `@HttpExchange`/`@ImportHttpServices`), `spring-boot-starter-restclient` (lo añade la persona para que Boot aplique `spring.http.serviceclient.payment-gateway.*`) y `wiremock-standalone` en test.

El patrón de cliente HTTP a seguir es el de ordering con catalog: interfaz `@HttpExchange` + DTOs propios + registro con `@ImportHttpServices(group = "payment-gateway", types = ...)` + un adaptador que implementa el puerto de salida.

## Goals / Non-Goals

**Goals:** sustituir la pasarela en proceso por una llamada HTTP a la pasarela simulada, sin cambiar el puerto `PaymentGateway` ni el comportamiento observable del participante (mismos `CaptureOutcome`, mismos estados, misma idempotencia por saga). Dejar lista la medición de la línea base (paso 1) con el script de carga. Una sola fuente de stubs (los JSON de compose) y un oráculo monetario definido.

**Non-Goals:** ninguna protección (timeouts explícitos, retry, circuit breaker, bulkhead, sacar la llamada de la transacción) — eso es `payment-gateway-resilience`. No se retira `fake_gateway_operation` ni `payments.fake-gateway.*`. No se toca `compose.yaml`, `docker/toxiproxy/`, `pom.xml`, `application*`, `IntegrationTest*`, `scripts/` ni `docs/adr/`, ni los guardianes `CheckoutPaymentsLedger`/`CheckoutFailurePathsSupport` (`scripts/protected-tests.txt`).

## Decisions

### 1. Contrato HTTP de la pasarela simulada

- **Captura**: `POST /payments`, cabecera `Idempotency-Key: capture-{sagaId}`, cuerpo `{"amount": "<decimal-string>", "currency": "<moneda del comando>"}` (en este repo, `COP`; el participante de la SAGA envía la moneda del pedido). El importe viaja como **cadena decimal** (no número JSON) para conservar la escala y hacer determinista el matching de WireMock (`matchesJsonPath("$.amount") equalTo "10.00"`). Alternativa descartada: número JSON, que pierde la escala y hace frágil la igualdad.
- **Devolución**: `POST /payments/{sagaId}/refunds`, cabecera `Idempotency-Key: refund-{sagaId}`, cuerpo `{"amount": "<decimal-string>", "currency": "<moneda del comando>"}`.

### 2. Mapeo del adaptador (semántica de fallos)

La pasarela HTTP real solo distingue "sin cargo seguro" de "no lo sé" por cómo y cuándo falla la llamada:

| Señal en el cliente HTTP | `CaptureOutcome` | Cargo |
|---|---|---|
| `200` | `APPROVED` | sí |
| `400` (tarjeta rechazada) | `DECLINED` | no |
| `503` (contrato: «no procesada») | `NO_RESPONSE` | no |
| conexión rechazada o timeout de conexión (la petición no salió) | `NO_RESPONSE` | no |
| read timeout, respuesta vacía, conexión cortada, `500`/`502`/`504`, respuesta inesperada (la petición salió) | `CAPTURED_NO_RESPONSE` | sí (se asume) |

El 503 se trata aparte del resto de 5xx: es el código con el que el contrato declara explícitamente «no procesada, sin cargo». Cualquier otro fallo tras enviar la petición se trata como «no lo sé» → `CAPTURED_NO_RESPONSE`, que `Payment.recordCapture` marca `charged=true` y `needsGatewayRefund()` devuelve; la devolución es idempotente por `refund-{sagaId}`. La clasificación se hace por el tipo de excepción causa de `RestClient` (p. ej. `ConnectException`/connect timeout frente a `SocketTimeoutException`/`NoHttpResponseException`/`SocketException`), nunca por texto.

### 3. Cliente, adaptador e igualdad numérica

- Interfaz `PaymentGatewayClient` en `payments-service/.../infrastructure/adapters/out/gateway/` con `@PostExchange` y DTOs propios (`CaptureRequest`, `RefundRequest` y `@RequestHeader("Idempotency-Key")`), registrada con `@ImportHttpServices(group = "payment-gateway", types = PaymentGatewayClient.class)` en `PaymentCheckoutConfiguration`; sin interceptor de JWT (la pasarela no valida bearer).
- `PaymentGatewayAdapter` (`final`, implementa `PaymentGateway`) que **normaliza el importe a la escala de la moneda** (`total.setScale(2)`, la escala de COP/EUR) antes de enviarlo, para que `20.0` y `20.00` produzcan el mismo cuerpo `"20.00"` y caigan en el mismo stub. Traduce según la tabla del punto 2. El puerto sigue sin tipos técnicos.
- El bean `PaymentGateway paymentGateway(...)` de `PaymentCheckoutConfiguration` construye `new PaymentGatewayAdapter(client)`; se eliminan `fakePaymentGatewayBehavior` y la construcción de `FakePaymentGateway`. `capturePaymentUseCase`/`refundPaymentUseCase` conservan su firma.
- `spring-boot-starter-restclient` configura el grupo: `@ImportHttpServices(group = "payment-gateway", ...)` basta y `spring.http.serviceclient.payment-gateway.*` aplica la base URL y, en el change 2, `connect-timeout`/`read-timeout`, igual que ordering con `catalog`. `PaymentCheckoutConfiguration` no fija la base URL, no sustituye la request factory y no reemplaza los converters.
- Si WireMock no lee el cuerpo del `POST` por HTTP/2 (h2c), se fuerza HTTP/1.1 personalizando el `HttpClient` **a través del builder de Boot** (`ClientHttpRequestFactoryBuilder`/`HttpClient` customizer), sin sustituir la request factory que construye Boot, para que los timeouts del grupo sigan aplicándose. Un test con `read-timeout` corto y un stub con retardo demuestra que el timeout sigue vigente; si HTTP/1.1 no hace falta, no se añade.
- El converter de Jackson 3 solo se conserva si un test demuestra que sin él el cuerpo no se serializa; en ese caso se configura sin desplazar la request factory de Boot y se explica aquí. En la implementación, HTTP/1.1 sí es necesario para que WireMock lea el cuerpo; el converter propio no: el starter ya aporta el de Boot.

### 4. Stubs de WireMock: una sola fuente

- Los stubs viven solo en `docker/payment-gateway-mock/mappings/` (JSON). Por prioridad, emparejando el importe del cuerpo:

| Importe | Stub | Respuesta |
|---|---|---|
| `20.00` | `matchesJsonPath("$.amount") equalTo "20.00"` (prioridad 1) | 400 tarjeta rechazada |
| `30.00` | `equalTo "30.00"` (prioridad 2) | 503 no procesada |
| `40.00` | `equalTo "40.00"` (prioridad 3) | `fault: EMPTY_RESPONSE` (cobra y no responde) |
| resto | fallback (prioridad 10) | 200 aprobado |

La devolución es un stub único `POST /payments/{sagaId}/refunds` → 200. Los stubs no usan response templating, así que valen tanto en el contenedor de compose como en el contenedor de test (que arranca sin `--global-response-templating`).

- **Una sola fuente en tests**: los IT de `payments-service` y de la raíz cargan los mismos `docker/payment-gateway-mock/mappings/*.json` en el WireMock (registrando cada `*.json` como `StubMapping` vía el cliente admin, p. ej. `importStubs`/`loadMappingsFrom`); **no** se duplican los stubs en Java. Se añade un test de contrato (`PaymentGatewayStubContractTest`) que carga esos JSON y verifica los cinco resultados por importe (10→200, 20→400, 30→503, 40→sin respuesta, otro→200): si los stubs de compose dejan de producir alguno, el test falla.

### 5. Migración de tests a journal

- Los helpers `movements`/`movementTotal`/`net` de `PaymentCheckoutITSupport` pasan a contar el journal (`wiremock().getAllServeEvents()` / `allServeEvents()`) filtrando por `Idempotency-Key` y método/path, en lugar de leer `fake_gateway_operation`. Un "único cargo" es una clave de idempotencia: los reintentos del comando reutilizan `capture-{sagaId}` y no suman cargos nuevos.
- El punto de la pasarela apunta al WireMock compartido registrando la propiedad dinámica `spring.http.serviceclient.payment-gateway.base-url` en `payments-service/.../TestcontainersConfiguration.java` (no protegido), igual que ya se hace con `shop.services.ordering`. Los stubs se cargan en un `@BeforeEach` de `PaymentCheckoutITSupport` (después del `cleanStores` de la base).
- **Raíz**: `CheckoutPaymentsParticipant.launch` añade `PAYMENTS_GATEWAY_URL` apuntando al WireMock de la raíz; `CheckoutPaymentsSupport` carga los mismos JSON sobre el WireMock de la raíz. `CheckoutPaymentsParticipantIT` migra sus aserciones a journal.
- **Unitarios**: se borran `FakePaymentGatewayTest` y `FakePaymentGatewayBehaviorTest`; se añade `PaymentGatewayAdapterTest` con un caso por causa (200, 400, 503, 500/502/504, conexión rechazada, timeout de conexión, respuesta vacía, reset, read timeout, respuesta inesperada) y la normalización de escala (20.0 vs 20.00). `PaymentCheckoutConfigurationTest` deja de comprobar los defaults `payments.fake-gateway.*`.

### 6. Oráculo monetario

Regla: **como mucho un cargo por clave `capture-{sagaId}`** (cuentan las capturas aprobadas y las que acaban en `CAPTURED_NO_RESPONSE`) **y una devolución por `refund-{sagaId}`**. Devolver una captura sin cargo (rechazada o `NO_RESPONSE`) no mueve dinero: no se llama a la pasarela. La idempotencia la garantiza el agregado (no vuelve a llamar a la pasarela) y la pasarela (clave repetida devuelve el resultado original).

**Petición a la persona (zona protegida):** `CheckoutPaymentsLedger.ledger(List<UUID> sagas)` lee hoy `payments.fake_gateway_operation` y devolverá `0.00` tras retirar `FakePaymentGateway`. Necesita pasar a construir el `Ledger` (captures/refunds: importe y conteo por saga) desde el journal de WireMock, extrayendo la saga de la cabecera `Idempotency-Key` (`capture-{sagaId}`/`refund-{sagaId}`) y el importe del cuerpo de la petición, **conservando la forma de `Ledger`/`Money`/`Movement`** para que `CheckoutFailurePathsSupport.captureWithoutResponse` y `CheckoutPaymentsParticipantIT` sigan funcionando. El constructor debe aceptar una vía de acceso al journal (p. ej. un cliente admin de WireMock); `CheckoutPaymentsParticipant` (editable) lo pasará. Se deja la tarea marcada como de la persona en `tasks.md`.

### 7. Script de carga y rate limiting

- **Fixtures** (patrón de `docker/verify-compose.sh`): se registran N usuarios cliente (el registro no está limitado), se registra un ADMIN y se promociona por SQL (`docker compose exec postgres psql -c "UPDATE user_account SET roles = ARRAY['ADMIN'] WHERE id = ..."`), se crea el producto a 10.00 (precio entero `10` COP) con el token del ADMIN y se inserta el stock por SQL (`INSERT INTO stock(product_id, available)`). Se usa la promoción por SQL (no el usuario de operaciones) porque es autocontenida y no necesita el hash de contraseña del operador.
- **Sin 429**: k6 sale de una sola IP. Los logins se hacen una sola vez en setup (N = 3–5 usuarios, espaciados ≥ 7 s para quedar por debajo de 10/min/IP; los tokens duran 15 min > 2 min de carga). Las peticiones de pedido (POST `+` sondeos `GET /api/orders/{id}` comparten el mismo bucket de 60/min por `orders:{sub}`) se ritman por usuario por debajo de 60/min (p. ej. un pedido cada ~6 s con 2–3 sondeos). La mayor parte de la carga es `GET /api/products`, público y sin límite.
- El runner (`bash bench/run-resilience.sh`) prepara fixtures, arranca `grafana/k6` en la red de compose, añade la latencia de 30 s con `toxiproxy-cli` a los 30 s y la quita al terminar, muestrea `hikaricp.connections.active` de `payments-service` y `ordering-service`, y **falla si aparece un 429** (umbral k6 sobre `http_req_failed`/check de estado 429 y grep en el summary). La tabla del paso 1 de `docs/lab-s25.md` se crea vacía; la rellena Oscar.

## Reglas de arquitectura

- `payments-service` sigue hexagonal: el puerto `PaymentGateway` y `CaptureOutcome` viven en `domain/port` y `domain/model` sin Spring/JPA/HTTP; `PaymentGatewayClient` y `PaymentGatewayAdapter` viven en `infrastructure/adapters/out/gateway`; el ensamblado (beans, `@ImportHttpServices`) en `infrastructure/config`. `domain` y `application` no dependen de `org.springframework..`, `java.net.http` ni tipos de cliente HTTP.
- El adaptador es un adaptador de salida a un servicio externo: no depende de otros adaptadores; `config` lo conecta al caso de uso por el puerto `PaymentGateway`. Se respeta `adapters_do_not_know_each_other` y `layers_only_point_towards_the_domain`.
- No hay llamadas entre módulos: la pasarela es un servicio externo, no un bounded context del repo; no cambia `docs/domain/context-map.md` ni añade puertos entre contextos.
- Los clientes HTTP (`PaymentGatewayClient`) son la única dependencia de infraestructura que conoce HTTP; `domain` y `application` siguen libres de `core_does_not_depend_on_http_clients`.

## Risks / Trade-offs

- [La llamada sigue dentro de la transacción] → un pago lento retiene una conexión del pool de Hikari (causa de la cascada del paso 1). Es intencional en esta línea base; se mide y se corrige en `payment-gateway-resilience`.
- [Distinción NO_RESPONSE vs CAPTURED_NO_RESPONSE] → depende de distinguir "conexión rechazada/timeout de conexión" de "read timeout/respuesta vacía/reset" en `RestClient` (tipo de excepción causa). Mitigación: test unitario por cada causa; si `RestClient` no expone la causa con claridad, se clasifica por tipo de excepción (`ConnectException` frente a `SocketTimeoutException`/`NoHttpResponseException`/`SocketException`).
- [Journal frente a tabla durable] → el journal se limpia en `cleanStores` y es por contenedor; los IT de reinicio (`PaymentCheckoutRestartIT`) leen el journal del contenedor compartido, que sobrevive al reinicio del JAR hijo pero no al del contenedor. Mitigación: no reiniciar el contenedor WireMock en esos tests; el cambio se documenta en `docs/lab-s25.md`.
- [Oráculo monetario protegido] → `CheckoutPaymentsLedger`/`CheckoutFailurePathsSupport` no los edita el agente; hasta que la persona aplique la petición, `CheckoutFailurePathsIT` (guardian) puede fallar en local. Mitigación: la tarea queda marcada como de la persona y el resto del change no depende de ella para sus propios tests.
- [Propiedades `payments.fake-gateway.*` muertas] → quedan en `application.properties` (protegido) sin uso; no rompen nada y se retiran con la tabla en un PR aparte.

## Migration Plan

1. Añadir el cliente y el adaptador HTTP (con la normalización de escala) y reensamblar `PaymentCheckoutConfiguration`; borrar `FakePaymentGateway`/`FakePaymentGatewayBehavior`.
2. Añadir los stubs de compose (única fuente) y el test de contrato que los verifica; migrar los IT a journal cargando esos JSON.
3. Añadir el script de carga y el runner (fixtures y ritmo sin 429); crear la tabla vacía de `docs/lab-s25.md`.
4. La persona aplica la petición sobre `CheckoutPaymentsLedger` y confirma `CheckoutFailurePathsIT` en verde.
5. Rollback: revertir el reensamblado y los stubs devuelve el participante a `FakePaymentGateway` (la tabla `fake_gateway_operation` se conserva intacta en todo el change).

## Open Questions

Ninguna que cambie specs, enfoque o tareas. La forma exacta de cargar los JSON en el contenedor de test (`importStubs` vs `loadMappingsFrom` vs `register(StubMapping.buildFrom(...))`) se confirma durante la implementación.
