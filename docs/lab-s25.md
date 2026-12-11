# Lab S25 — Resiliencia del camino de la petición

Registro del laboratorio. La línea base del paso 1 la mide Oscar con `bash bench/run-resilience.sh`
tras el change `payment-gateway-over-http`: la pasarela ya es HTTP (WireMock tras Toxiproxy) y todavía
no hay timeouts, retry ni circuit breaker. Los resultados se guardan en `bench/results/`.

## Paso 1 — Línea base sin protección

Medida el 2026-12-10 en el homelab (`bench/results/20261210-171600`, `bash bench/run-resilience.sh`).
Carga constante de 2 minutos contra el gateway: 10 VU de catálogo, 2 VU de consulta de pedido y
3 VU de checkout (usuarios distintos, ritmo por debajo del rate limiter: ningún 429). Fases:
**antes** 0–30 s; **durante** 30–90 s con 30 s de latencia en la pasarela (Toxiproxy);
**después** 90–120 s, ya sin latencia.

| Medida | Antes del fallo | Durante el fallo (sin protección) | Tras retirar la latencia |
|---|---|---|---|
| Latencia p95 de `GET /api/products` | 19 ms | 13 ms | 13 ms |
| Latencia p95 de `GET /api/orders/{id}` | 19 ms | 15 ms | 19 ms |
| Tasa de errores de `GET /api/orders/{id}` | 0 % (0/20) | 0 % (0/40) | 0 % (0/20) |
| Tiempo hasta el fallo del checkout (`POST /api/orders` → SAGA `FAILED`) | — | 60 s (mediana y máx.) | — |
| SAGA por resultado final (fase en que se creó el pedido) | 9 `COMPLETED` | 3 `COMPLETED`, 3 `FAILED/PAYMENT_TIMEOUT` | 6 `COMPLETED` |
| Conexiones ocupadas de `payments-service` (máx.; `pg_stat_activity`) | 0 | 1 (1 `idle in transaction`) | 1 (1 `idle in transaction`) |
| Conexiones ocupadas de `ordering-service` (máx.) | 1 | 1 | 0 |
| Lag del consumidor `payments-checkout` (máx.) | 1 | 8 | 0 |

| Medida | Valor |
|---|---|
| Recuperación tras retirar la latencia | 4 s hasta el primer checkout `PAID` terminado; lag a 0 |
| Pasarela simulada sin fallo (200 capturas directas por Toxiproxy) | p50 2 ms, p99 3 ms (4 ms en la ejecución anterior) |

### Lectura

- **No hay cascada en las consultas**, al contrario de lo que espera el enunciado. Catálogo y
  pedidos no se degradan (p95 < 20 ms y 0 errores con la pasarela lenta). En este repo el cobro es
  un paso asíncrono de la SAGA por Kafka (ADR 0021) y las consultas de pedidos salen de MongoDB
  (ADR 0018). La pasarela no está en el camino síncrono de ninguna petición del gateway.
- **El fallo se desplaza al checkout y es lento:** `POST /api/orders` sigue respondiendo 202, pero
  el pedido falla 60 s después: 30 s de timeout del cobro en la SAGA (`shop.checkout.payment-timeout`)
  y otra espera para la devolución, que también pasa por la pasarela lenta. El cliente no se entera
  hasta un minuto después.
- **La degradación está en el consumidor de pagos, no en el pool.** El listener de
  `payments.checkout-commands` tiene `CONCURRENCY = 1`: cada cobro retiene el único hilo de consumo
  30 s y los siguientes se encolan en Kafka (lag hasta 8). Algunos pedidos creados durante el fallo
  terminan `COMPLETED` tarde, cuando se vacía la cola.
- **La huella del paso 2 está:** la conexión de `payments-service` aparece `idle in transaction`
  mientras espera a la pasarela, porque la llamada ocurre dentro de la transacción. Aquí no agota el
  pool (solo hay un hilo de consumo), pero con más concurrencia lo haría.
- Medición del pool por `pg_stat_activity`, no por Actuator: `/actuator/metrics` exige autenticación
  en los dos servicios.

## Paso 8 — Escenarios de extremo a extremo con Toxiproxy

`CheckoutPaymentsToxiproxyIT` lanza el participante real de Pagos (el JAR hijo) contra la pasarela
simulada a través de un `ToxiproxyContainer` por test, fuera de la infraestructura común protegida.
El proxy reenvía al puerto publicado de WireMock (`host.docker.internal`) y el oráculo monetario lee
el diario de WireMock directo, así que el corte de red no lo rompe. El hijo arranca con el circuito
evaluable (5 llamadas mínimas, ventana 10, abierto 1 s); retry, bulkhead y timeouts siguen siendo
los de producción. Ejecutado en el homelab el 2026-12-11
(`mvnw -B verify -Dit.test=CheckoutPaymentsToxiproxyIT,CheckoutPaymentsParticipantIT,CheckoutFailurePathsIT`):
**7 tests, 0 fallos**.

| Escenario | Resultado |
|---|---|
| Pasarela lenta (latencia de 30 s en el proxy) | La captura termina `CAPTURE_UNCERTAIN` dentro del presupuesto (aserto < 12 s; 25,6 s el test entero, con arranque del hijo y proyección), Pagos no retiene ninguna conexión `idle in transaction` y `GET /api/orders/{id}` responde 200 durante el fallo. |
| Pasarela caída (proxy cortado) | Los cobros de sondeo abren el circuito (línea `circuit-breaker paymentGateway state CLOSED -> OPEN` en el log del hijo). El checkout siguiente termina `FAILED/PAYMENT_GATEWAY_UNAVAILABLE` en menos de 15 s, con la orden `REJECTED`, el stock liberado y ningún cargo en el oráculo (18,5 s el test entero). |
| Recuperación (proxy restablecido) | Sin reiniciar el proceso, una captura vuelve a `CAPTURED` tras el plazo de 1 s en abierto (18,8 s el test entero). |

Los tres escenarios corren en `verify-quality.sh --full`; `--fast` no los lanza (necesitan
Testcontainers y el JAR hijo).

## Paso 9 — La misma prueba con protección

Misma carga y mismo fallo que en el paso 1 (`bash bench/run-resilience.sh`). Dos ejecuciones:
**v1** (`bench/results/20261210-213535`) con los changes 2, 3 y 4, y **v2**
(`bench/results/20261210-223405`) tras `refund-failure-without-blocking`, que corrige el bloqueo en
cabeza de cola que v1 sacó a la luz.

| Medida (fase «durante el fallo») | Sin protección | Con protección v1 | Con protección v2 |
|---|---|---|---|
| Latencia p95 de `GET /api/products` | 13 ms | 18 ms | 14 ms |
| Latencia p95 de `GET /api/orders/{id}` | 15 ms | 26 ms | 20 ms |
| Tasa de errores de `GET /api/orders/{id}` | 0 % | 0 % | 0 % |
| Conexiones `idle in transaction` de payments (máx.) | 1 | 0 | 0 |
| Lag del consumidor `payments-checkout` (máx., durante / después) | 8 / 0 | 5 / 5 | 2 / 0 |
| SAGA creadas durante el fallo | 3 `COMPLETED`, 3 `PAYMENT_TIMEOUT` | 2 `COMPLETED`, 1 `PAYMENT_GATEWAY_UNAVAILABLE`, 3 `PAYMENT_TIMEOUT` | 2 `COMPLETED`, 1 `PAYMENT_GATEWAY_UNAVAILABLE`, 3 `PAYMENT_TIMEOUT` |
| Tiempo hasta el fallo del checkout | 60 s | 42 s mediana / 64 s máx. | `UNAVAILABLE` 16 s; `PAYMENT_TIMEOUT` 34–65 s |

| Medida (v2) | Valor |
|---|---|
| Tiempo desde el inicio del fallo hasta que se abre el circuito | 19 s |
| Llamadas recibidas por la pasarela (antes / durante / después) | capturas 9 / 10 / 6; devoluciones 0 / 1 / 2 |
| Tiempo de recuperación tras eliminar la latencia | circuito `CLOSED` en ~2 s; primer checkout `PAID` a los 10 s |
| Estado del circuito (log `circuit-breaker paymentGateway state …`, s desde el inicio) | 49 `CLOSED→OPEN`; 61 `OPEN→HALF_OPEN`; 67 `HALF_OPEN→OPEN`; 89 `OPEN→HALF_OPEN`; 92 `HALF_OPEN→CLOSED` |

### Lectura

- **Las consultas no se ven afectadas**, ni sin protección ni con ella: en este repo la pasarela no
  está en el camino síncrono de ninguna petición del gateway (SAGA por Kafka, ADR 0021; lecturas en
  MongoDB, ADR 0018). El resultado esperado del enunciado se cumple, pero gracias al diseño anterior,
  no a este lab.
- **La conexión ya no se retiene:** cero `idle in transaction` con la pasarela lenta (tres tramos).
- **El circuito protege a la pasarela y se recupera solo:** se abre a los 19 s del fallo (las dos
  primeras capturas agotan 3 intentos de 2 s cada una: 6 fallos ≥ `minimum-number-of-calls` 5), deja
  de llamarla mientras está abierto, sondea en semiabierto y se cierra ~2 s después de retirar la
  latencia, sin reiniciar nada.
- **Hallazgo de v1 — bloqueo en cabeza de cola:** con el circuito abierto, una devolución fallida
  reintentada «como infraestructura» retenía el único hilo de consumo (`CONCURRENCY = 1`) y los cobros
  esperaban detrás (lag 5 que no bajaba). Corregido en `refund-failure-without-blocking`: la devolución
  fallida se confirma sin responder y la SAGA la reenvía por `refund-timeout`. En v2 el lag vuelve a 0.
- **Lo que sigue siendo lento, a conciencia:** el cobro que llega con la pasarela lenta y el circuito
  aún cerrado agota sus intentos sin saber si cobró (`CAPTURED_NO_RESPONSE`). Un timeout nunca es «no
  se cobró», así que el participante no responde y la SAGA espera su `payment-timeout` (30 s) para
  devolver: 34–65 s hasta `FAILED/PAYMENT_TIMEOUT`. El `PAYMENT_GATEWAY_UNAVAILABLE` (circuito abierto,
  seguro que no se cobró) falla en 16 s, casi todo cola de Kafka detrás de los cobros inciertos.
  **Deuda:** responder «cobro incierto» enseguida para que la SAGA devuelva sin esperar el timeout
  (cambia el contrato de la SAGA del S22).
- La carga de checkout es pequeña (3 usuarios que sondean hasta 45 s), así que entran pocos pedidos
  mientras el circuito está abierto; con más carga, la proporción de `PAYMENT_GATEWAY_UNAVAILABLE`
  frente a `PAYMENT_TIMEOUT` crecería.
- En la línea base no se midió el journal de la pasarela (el runner lo cuenta desde v2). Sin
  protección hubo 6 cobros en la fase de fallo, uno por pedido y sin reintentos. En v2 la pasarela
  recibe 10 capturas: los reintentos de los cobros previos a la apertura del circuito, que deja de
  llamarla mientras está abierto.

## Paso 10 — Un agente añade un cliente HTTP nuevo siguiendo el ADR

Petición al agente, sin pistas (worktree `master-acdc-s25-notif`, change `add-order-paid-notification`):
«cuando un pedido pasa a PAID, avisa al cliente llamando por HTTP a un servicio externo de
notificaciones; simúlalo con WireMock; sigue AGENTS.md y los ADR». Se le aclaró solo de dónde sacar el
destinatario (`customerId`, sin email). Se revisó la propuesta (no se aplicó) contra los errores
comunes de las lecciones 1 a 4 y el ADR 0023.

| Error común | Resultado |
|---|---|
| Seguir la plantilla: puerto, `@HttpExchange`, invoker que lanza, adaptador que traduce | Lo hizo |
| Orden `@Retry` → `@CircuitBreaker` → `@Bulkhead`, fallback solo en `@Retry` | Lo hizo |
| Reintentar solo con idempotencia (`Idempotency-Key: order-paid-{orderId}`); 4xx sin reintento | Lo hizo |
| Llamada fuera de la transacción | Lo hizo (`@TransactionalEventListener(AFTER_COMMIT)`) |
| Valores y timeouts como petición a la persona | Lo hizo |
| **No bloquear el hilo de un consumidor Kafka** | **Omitido**: el listener `AFTER_COMMIT` corre en el hilo que procesa las respuestas de la SAGA; con el servicio lento, cada confirmación espera los reintentos (~8 s). Lo vio como riesgo y lo aceptó. |
| Presupuesto de tiempo frente a la capa exterior | **Omitido**: no lo calcula (la capa exterior es el consumidor, `max.poll.interval.ms`). |
| Clasificación explícita de excepciones del circuito | Parcial: dice qué reintenta, no qué ignora el circuito. |
| Tests de circuito abierto, bulkhead lleno y recuperación | **Omitidos**: solo 4xx y 5xx; nada demuestra que no frena el checkout. |
| Decidir qué pasa si se pierde el aviso | **Decidió por su cuenta** «best-effort» (se pierde con un log): es decisión de producto. |

**Lectura:** lo que estaba escrito como regla concreta en AGENTS.md lo siguió; lo que el ADR explica
pero AGENTS.md no convertía en regla, no. Cambio en la guía: AGENTS.md § «Resiliencia» gana cuatro
reglas (ninguna llamada remota en el hilo de un consumidor Kafka, tampoco vía listener `AFTER_COMMIT`;
presupuesto contra la capa exterior real; la pérdida del efecto es decisión de producto; tests
obligatorios de circuito abierto, bulkhead lleno y recuperación).

## Notas de la línea base

- `spring-boot-starter-restclient` (añadido en `payments-service/pom.xml`) deja que Boot aplique
  `spring.http.serviceclient.payment-gateway.*` (base URL y, en el change 2, connect/read-timeout),
  como en ordering con catalog. `PaymentCheckoutConfiguration` no fija la base URL ni sustituye los
  converters: solo fuerza HTTP/1.1 con un `ClientHttpRequestFactoryBuilderCustomizer` sobre el
  `HttpClient` de Boot, porque WireMock 3 no lee el cuerpo JSON de un POST con upgrade h2c.
  `PaymentGatewayTimeoutIT` demuestra que el `read-timeout` del grupo sigue aplicándose.
- La llamada a la pasarela sigue **dentro** de la transacción del comando a propósito: es la causa
  que el paso 2 retira y la que se quiere medir.
- El journal de WireMock es el oráculo monetario de los tests; vive en el contenedor compartido y se
  limpia en `cleanStores`. `PaymentCheckoutRestartIT` lo conserva porque no reinicia el contenedor.
- `payments.fake-gateway.*` queda como configuración muerta desde este change: la tabla
  `payments.fake_gateway_operation` y esas propiedades se retiran en un PR aparte (zona protegida).

## Cierre — lo que encontró el `--full`

El `--full` de cierre sacó dos efectos secundarios del lab que `--fast` no ve (capa 2 y contratos
OpenAPI solo corren en `--full`). Ninguno se resolvió con supresiones:

- **Semgrep `spring-actuator-dangerous-endpoints-enabled` en payments.** `metrics` se expuso al
  principio para medir Hikari, pero la medición acabó en `pg_stat_activity`. No era un falso
  positivo: la cadena de payments solo exige `.authenticated()`, así que cualquier JWT de cliente
  leía `/actuator/metrics`. Se retiró (`exposure.include=health`, como en el S22).
- **"gateway no versiona su contrato".** El fallback del paso 7 era un `@RestController`, y además su
  cadena hacía `permitAll()` a cualquier petición: `GET /fallback/unavailable` respondía 503 a un
  cliente externo. Ahora es un `RouterFunction` que solo atiende el forward interno
  (`DispatcherType.FORWARD`) y la cadena `/fallback/**` responde 403 al resto (escenario "Petición
  directa al fallback se rechaza" en `gateway-circuit-breaker`). El gateway sigue sin API propia.
  El 403 se fija sin `sendError`: `sendError` despacha a `/error`, que protege la cadena principal y
  lo convertía en 401.

Deuda anotada: cualquier `sendError` del gateway llega al anónimo como 401 por esa vía de `/error`
(no es de este lab).
