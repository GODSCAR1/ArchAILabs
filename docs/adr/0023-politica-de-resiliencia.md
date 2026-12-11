# ADR 0023 — Política de resiliencia: dónde se reintenta, dónde se corta y con qué valores

- Estado: aceptado (lab S25, 2026-12-10; decisiones de Oscar Torrens durante el lab)
- Amplía: ADR 0017 §5 (timeouts y estrategia de fallo entre servicios) y ADR 0021 (respuesta nueva `PaymentUnavailable` del participante de Pagos). El resto de ambos sigue vigente.
- Evidencias: `docs/lab-s25-enunciado.md` (con sus adaptaciones), `docs/lab-s25.md` (medidas de los pasos 1 y 9), `bench/run-resilience.sh`, changes archivados `payment-gateway-over-http`, `payment-gateway-resilience`, `catalog-prices-fallback`, `gateway-circuit-breakers` y `refund-failure-without-blocking`
- Relacionados: ADR 0012 (hexagonal), 0017 (servicios y llamadas síncronas), 0018 (CQRS), 0021 (SAGA del checkout)

## Contexto

El lab S25 pide hacer resiliente el camino gateway → servicios → dependencias. En este repo la
pasarela de pagos no está en ningún camino síncrono del gateway: el cobro es un paso de la SAGA por
Kafka (ADR 0021) y las consultas de pedidos salen de MongoDB (ADR 0018). La línea base (paso 1) lo
confirma: con 30 s de latencia en la pasarela, catálogo y pedidos no se degradan. El fallo se
desplazaba al checkout (60 s hasta `FAILED`), al único hilo de consumo de pagos (lag 8) y a una
conexión retenida `idle in transaction` mientras se esperaba a la pasarela.

## Decisión

### 1. Dónde vive cada patrón

| Capa | Patrón | Instancia | Por qué ahí |
|---|---|---|---|
| Gateway | Circuit breaker por servicio, sin reintento | `ordering`, `catalog`, `payments` | Corta rápido a un servicio caído sin acumular peticiones; no reintenta porque un POST no es idempotente y los reintentos ya están en los adaptadores |
| ordering, entrada web | Bulkhead de semáforo en `POST /api/orders` | `checkout` | El pool de Hikari lo comparten comandos y SAGA; una ráfaga de checkouts no puede dejar sin conexiones a la SAGA |
| ordering → catalog | Circuit breaker + fallback al último precio conocido | `catalog` | Un fallo de catálogo no debe impedir comprar con un precio reciente; nunca se inventa un precio |
| payments → pasarela | Retry + circuit breaker + bulkhead | `paymentGateway` | La dependencia externa: única capa que reintenta, porque solo aquí hay `Idempotency-Key` |

**Solo reintenta el adaptador de la pasarela.** El gateway no reintenta; el adaptador de catálogo
tampoco: con el circuito abierto sirve el último precio conocido.

### 2. Orden de los aspectos y regla del fallback

- Orden, de fuera hacia dentro: `Retry ( CircuitBreaker ( Bulkhead ( llamada ) ) )`. Cada intento
  cuenta en el circuito; un rechazo del circuito o del bulkhead no se reintenta.
- **El fallback solo va en la capa exterior** (`@Retry`). Un `fallbackMethod` en `@CircuitBreaker` o
  `@Bulkhead` se come la excepción y el retry deja de verla.
- **El método anotado lanza; la traducción a resultado ocurre fuera de la cadena**
  (`PaymentGatewayInvoker` lanza y `PaymentGatewayAdapter` traduce). Las anotaciones solo actúan en
  métodos públicos llamados desde otro bean y con `spring-boot-starter-aspectj`. Las clases con
  anotaciones de Resilience4j no pueden ser `final` (proxy CGLIB).
- Clasificación explícita por instancia: se reintenta y registra lo transitorio (5xx y fallos de
  transporte: `HttpServerErrorException`, `ResourceAccessException`); se ignoran los 4xx de negocio y
  los rechazos de circuito y bulkhead. Nunca la configuración por defecto (que reintenta todo).

### 3. Semántica del fallo en el cobro: «seguro que no se cobró» frente a «no lo sé»

| Señal | Resultado | Qué hace la SAGA |
|---|---|---|
| 200 | `APPROVED` | sigue |
| 400 | `DECLINED` | libera stock |
| 503 de la pasarela, conexión rechazada, timeout de conexión (la petición no salió) | `NO_RESPONSE` | timeout y compensación |
| Circuito abierto o bulkhead lleno **sin ningún intento enviado** | `PaymentUnavailable` (`PAYMENT_GATEWAY_UNAVAILABLE` / `PAYMENT_CAPACITY_EXCEEDED`) | libera stock sin devolución, enseguida |
| Cualquier fallo tras enviar la petición (read timeout, respuesta vacía, reset, 500/502/504), o un rechazo de circuito/bulkhead después de un intento enviado | `CAPTURED_NO_RESPONSE` | se asume cobrado: devuelve tras `payment-timeout` |

Un timeout es «no lo sé», nunca «no se cobró». Un contexto por llamada
(`PaymentGatewayCallContext`) registra si algún intento llegó a enviarse.

### 4. La llamada a la pasarela, fuera de la transacción

Captura y devolución se parten en tres tramos: transacción 1 (fijar el pago `CAPTURING`/`REFUNDING`
con el bloqueo actual), llamada sin transacción y transacción 2 (resultado + outbox). Un reenvío del
comando retoma la llamada con la misma clave `capture-{sagaId}` / `refund-{sagaId}`: la deduplicación
monetaria está en la pasarela. `SagaGate` serializa los tres tramos por saga en memoria.
**Supuesto:** los comandos de una saga llegan siempre a la misma instancia (partición por `sagaId`);
si el caso de uso se invocara desde varias instancias fuera del listener, `SagaGate` no bastaría.

### 5. Una devolución fallida no bloquea el consumo

Si la devolución falla por algo pasajero (5xx, transporte, circuito abierto, bulkhead lleno), el
participante confirma el comando sin responder, deja el pago `REFUNDING` y registra un `WARN` con el
`sagaId`. La SAGA la reenvía al vencer `refund-timeout` (máx. 3; después `COMPENSATION_STUCK` con
alerta, ADR 0021). Un 4xx al devolver sigue la política de errores inesperados. Motivo (paso 9, v1):
reintentarla en el consumidor con `CONCURRENCY = 1` bloqueaba a los cobros que esperaban detrás.

### 6. Valores y su medida de origen

Medidas del paso 1 (`docs/lab-s25.md`): p99 de la pasarela 3–4 ms; concurrencia real de llamadas a
la pasarela 1 (`CONCURRENCY = 1`, 6 particiones); recuperación 4 s; timeout del cobro en la SAGA 30 s;
read-timeout de catálogo 2 s (ADR 0017).

| Instancia | Parámetro | Valor | Origen |
|---|---|---|---|
| `paymentGateway` | connect / read timeout por intento | 500 ms / 2 s | ≫ p99 (4 ms); acota cada intento |
| `paymentGateway` | `slow-call-duration-threshold` | 1 s | < read-timeout, o el circuito nunca vería llamadas lentas |
| `paymentGateway` | reintentos | 3 intentos, 200 ms × 2, jitter ±50 % | el transitorio 503→200 exige ≥ 2 |
| `paymentGateway` | ventana / mínimo / umbral | 10 / 5 / 50 % (fallos y lentas) | abre tras degradación sostenida, no por un pico |
| `paymentGateway` | `wait-duration-in-open-state` | 10 s | recuperación medida 4 s; 30 s rechazaría medio minuto con la pasarela sana |
| `paymentGateway` | bulkhead | 6, sin espera | concurrencia medida 1; máx. 6 hilos si `CONCURRENCY` sube a las 6 particiones |
| `catalog` | ventana / mínimo / umbral; lenta > | 10 / 5 / 50 %; 1,5 s | read-timeout de catálogo 2 s |
| `catalog` | `wait-duration-in-open-state` | 10 s | igual que el gateway; es el `Retry-After` de la 503 |
| `catalog` | antigüedad máxima del último precio | 15 min | decisión de negocio (Oscar) |
| `checkout` (bulkhead) | concurrentes | 4, sin espera | pool de Hikari 10: deja 6 libres para la SAGA |
| gateway (`ordering`, `catalog`, `payments`) | ventana / mínimo / umbral; abierto | 10 / 5 / 50 %; 10 s | ídem |
| gateway | read-timeout | 7 s (antes 5 s) | peor caso de `POST /api/orders`: 2 × (0,5 s + 2 s) a catálogo + transacción ≈ 5,3 s |
| gateway | TimeLimiter | 8 s | por encima del read-timeout; el de 1 s por defecto cortaría rutas legítimas |

**Presupuesto de tiempo.** Cobro: 3 × (0,5 s + 2 s) + 0,2 s + 0,4 s (×1,5 de jitter) ≈ 8,4 s ≪ 30 s
del `payment-timeout` de la SAGA. Cada capa exterior espera más que el peor caso de la interior:
gateway 7 s > ordering ≈ 5,3 s.

### 7. Respuestas al cliente

- 503 con ProblemDetail y `Retry-After` en el fallback del gateway (`/fallback/unavailable`, nunca un
  200 vacío), en `catalog-unavailable` y en `checkout-capacity-exceeded`; 504 `gateway-timeout` para
  el timeout del gateway.
- `Retry-After` es un entero de segundos redondeado hacia arriba, **mínimo 1**: con el circuito
  abierto vale `wait-duration-in-open-state`; para un fallo suelto, 1. El 429 del rate limiter vale
  60, porque el cupo se repone entero cada minuto (`refillIntervally`).
- `pricesFromCache: true` solo aparece cuando se usó el último precio conocido (ausente = al día).

### 8. Zona protegida

Las propiedades `resilience4j.*` y los timeouts de los clientes HTTP de producción (`application*`) son
zona protegida: un agente no sube un timeout ni desactiva un circuito para que pase un test. Excepción
documentada: el JAR de pagos que lanzan los guardianes de la SAGA (`CheckoutPaymentsParticipant`)
arranca con el circuito `paymentGateway` sin evaluarse (10 000 llamadas mínimas), porque esos tests
repiten a propósito el cobro sin respuesta para recorrer el camino de timeout; el circuito tiene sus
propios tests (`PaymentGatewayResilienceIT`). Retry, bulkhead y timeouts siguen siendo los de producción.

## Consecuencias

- Paso 9 (v2): cero `idle in transaction`; el circuito se abre 19 s después de empezar el fallo y se
  cierra solo ~2 s después de retirarlo; lag 2 durante el fallo y 0 después; consultas sin
  degradación.
- **Deuda:** un cobro con la pasarela lenta y el circuito aún cerrado termina en «no lo sé» y la SAGA
  espera 30 s para devolver (34–65 s hasta `FAILED`). Responder «cobro incierto» enseguida acortaría
  ese camino, pero cambia el contrato de la SAGA (ADR 0021).
- **Deuda:** la tabla `payments.fake_gateway_operation` y las propiedades `payments.fake-gateway.*`
  quedan muertas desde `payment-gateway-over-http`; se retiran en un PR de contraer.
- La pasarela recibe más llamadas que sin protección mientras el circuito está cerrado (reintentos);
  con el circuito abierto deja de recibirlas.

## Verificadores

`PaymentGatewayResilienceIT` y `PaymentGatewayAdapterTest` (cadena y semántica del cobro),
`PaymentCheckoutRefundFailureIT` (devolución sin bloqueo), `CatalogPricesFallbackIT`,
`GatewayCircuitBreakerIT`, `BulkheadCreateOrderUseCaseTest`, los tests de extremo a extremo con
Toxiproxy (paso 8) y la regla de ArchUnit «anotaciones de `io.github.resilience4j` solo en paquetes
`adapters`» (paso 10).
