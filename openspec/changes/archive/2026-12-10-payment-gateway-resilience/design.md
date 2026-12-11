# Design

## Context

El participante de Pagos (`payments-service`) consume `CapturePayment` y `RefundPayment` de `payments.checkout-commands` y responde por `ordering.checkout-replies` (outbox + relay, entrega al menos una vez). Hoy `PaymentGatewayAdapter` captura las excepciones del cliente HTTP y las traduce a `CaptureOutcome` **dentro del mismo método**, y `TransactionalCapturePayment`/`TransactionalRefundPayment` envuelven todo el comando (incluida la llamada a la pasarela) en una única transacción. Consecuencias medidas en la línea base (lab S25 paso 1): la conexión queda `idle in transaction` mientras la pasarela tarda 30 s, y un resultado «no lo sé» no emite respuesta, de modo que la SAGA espera su `payment-timeout` de 30 s y el checkout falla a los ~60 s.

La pasarela simulada ya es HTTP con `Idempotency-Key` (`capture-{sagaId}` y `refund-{sagaId}`) y selecciona el resultado por importe. Su p99 medido es 3–4 ms y la concurrencia real del listener es 1 (`CONCURRENCY = 1`). Ver `proposal.md` para la motivación.

## Goals / Non-Goals

**Goals:**
- Que la llamada a la pasarela ocurra fuera de la transacción y protegida por retry + circuit breaker + bulkhead.
- Que un fallo de la pasarela falle rápido y con motivo claro, sin cobros duplicados.
- Que los valores de resiliencia se deriven de la medición y respeten un presupuesto ≪ 30 s.

**Non-Goals:**
- No tocar `ordering` fuera del checkout (el adaptador de catálogo, la respuesta de creación y el bulkhead de `POST /api/orders` son de otros agentes).
- No tocar el gateway.
- No decidir el mecanismo de evolución del `reason` en `api/events` (petición a la persona).
- No escribir migraciones ni propiedades `resilience4j.*` (zona protegida, petición a la persona).

## Decisions

### 1. La cadena vive en un bean anotado; la traducción, fuera de la cadena

Las anotaciones de Resilience4j solo actúan sobre métodos públicos llamados a través del proxy AOP desde otro bean. Hoy la traducción ocurre dentro del propio método del adaptador, así que las anotaciones nunca verían un fallo. Se separa en dos beans, ambos en `infrastructure.adapters.out.gateway`:

- **Bean invocador anotado** (método público que lanza): llama al cliente HTTP sin capturar y deja propagar `HttpServerErrorException` (5xx), `HttpClientErrorException` (4xx) y `ResourceAccessException` (conexión/timeout). Anotado `@Retry` + `@CircuitBreaker` + `@Bulkhead`, instancia `paymentGateway`, en ese orden (de fuera hacia dentro).
- **Bean que implementa el puerto** (`PaymentGateway`): invoca al bean anotado y traduce el resultado o la excepción a `CaptureOutcome` **fuera de la cadena**.

Alternativa descartada: anotar el propio `capture()` del puerto. Se rechaza porque el método anotado debe lanzar (no traducir) y porque la auto-invocación eludiría el proxy.

### 2. Clasificación explícita de excepciones

- `@Retry`: `retryExceptions` = 503, 500/502/504, errores de conexión y timeouts (`ResourceAccessException`); `ignoreExceptions` = 4xx, `CallNotPermittedException`, `BulkheadFullException`. Reintentar es seguro por la `Idempotency-Key`.
- `@CircuitBreaker`: `recordExceptions` = los mismos 5xx + conexión/timeout; `ignoreExceptions` = 4xx y `BulkheadFullException` (los rechazos de capacidad no abren el circuito).
- `@Bulkhead`: no registra fallos; solo limita la concurrencia.

### 3. Resultado «no lo sé» tras agotar reintentos (contexto por llamada)

El traductor crea, por cada llamada, un objeto de contexto mutable y lo pasa como parámetro al bean anotado; este lo marca cuando el fallo **envió la petición** (todo salvo conexión rechazada y timeout de conexión) y relanza. No hay estado oculto (`ThreadLocal`): el contexto viaja como argumento y los reintentos reutilizan el mismo objeto, sin riesgo de arrastrarse a otro mensaje del hilo. Los aspectos de Resilience4j siguen viendo las excepciones. La traducción exterior decide con ese contexto **y** la excepción final:

| Final | petición enviada | Resultado |
|---|---|---|
| 200 | — | aprobado |
| 400 | — | rechazado (una sola llamada, circuito cerrado) |
| circuito abierto | no | pasarela no disponible |
| bulkhead lleno | no | capacidad excedida |
| circuito abierto / bulkhead lleno | sí | incierto (un intento previo pudo cobrar) |
| 5xx / timeout agotados | sí | incierto |
| solo conexión rechazada / timeout de conexión | no | sin respuesta (no salió) |

Así, un 503 como último intento tras otros fallos «enviados» es incierto, y un 200 posterior con la misma clave es definitivo. El contexto resuelve el borde en que el circuito o el bulkhead rechazan un **reintento** después de que un intento anterior ya envió la petición.

### 4. Fallback solo en la capa exterior

El fallback vive únicamente en `@Retry` (la capa exterior) y solo traduce los dos rechazos «seguro que no se cobró»: `CallNotPermittedException` → excepción de pasarela no disponible; `BulkheadFullException` → excepción de capacidad excedida, **solo cuando el contexto indica que ninguna petición se envió**. Este fallback aplica únicamente a la captura; en la devolución no hay «seguro que no se cobró» (ver decisión 10). Nunca se pone `fallbackMethod` en `@CircuitBreaker` ni `@Bulkhead`: se comerían la excepción y el retry no vería el fallo.

### 5. Tres tramos y estados de captura/refund en curso

`TransactionalCapturePayment`/`TransactionalRefundPayment` pasan a orquestar dos transacciones separadas alrededor de la llamada a la pasarela:

1. **Transacción 1** — `saveWithLock` (el bloqueo actual) + fijar el importe + marcar el pago **en curso** (`CAPTURING` para la captura, `REFUNDING` para la devolución); commit.
2. **Llamada a la pasarela sin transacción** (sin retener conexión).
3. **Transacción 2** — volver a bloquear/leer, registrar el resultado y encolar la respuesta (outbox) atómicamente; commit.

**Qué pasa si el proceso cae entre tramos:** el comando no se confirma y Kafka lo reenvía. En el reenvío, `saveWithLock` devuelve el pago `CAPTURING`/`REFUNDING`, se retoma la llamada a la pasarela **con la misma `Idempotency-Key`** y la pasarela devuelve el resultado original sin un segundo cargo. Por eso un reenvío no cobra dos veces: la deduplicación monetaria está en la frontera (clave), no en la transacción. La partición y el listener con `CONCURRENCY = 1` garantizan además que captura y devolución de una saga se procesan en orden.

### 6. Fallo rápido con motivo claro hacia la SAGA (opción 1 de Oscar)

Los dos resultados «seguro que no se cobró» se modelan como un resultado durable nuevo que emite una **respuesta `PaymentUnavailable` con `reason`** (`PAYMENT_GATEWAY_UNAVAILABLE` o `PAYMENT_CAPACITY_EXCEEDED`), espejo del patrón `StockRejected(reason)`. En `ordering`, la SAGA recibe `PaymentUnavailable` en `CAPTURING_PAYMENT` y pasa a `RELEASING_STOCK` **sin devolución** (no se cobró), conservando el motivo. Esto exige:

- **payments-service**: dos valores nuevos de resultado, un estado durable `UNAVAILABLE` con su `reason`, un evento de dominio nuevo y su traducción en el mapper de respuestas.
- **ordering (solo checkout)**: variante nueva de `CheckoutReply`, dos motivos nuevos en `CheckoutFailureReason`, un manejador en `CheckoutSaga`, y el caso correspondiente en el mapper de respuestas y en el validador del detalle.
- **contratos**: nueva respuesta `payment-unavailable.v1` y ampliación del vocabulario `reason` (ver decisiones 8 y 9).

Un test garantiza que, para `PaymentUnavailable`, la SAGA **no llama a la pasarela para devolver**. Una respuesta `PaymentUnavailable` tardía, con la SAGA ya en `REFUNDING_PAYMENT` por timeout, se ignora por estado (igual que un `PaymentDeclined` tardío).

### 7. Valores de resiliencia (derivados de la medición)

Entradas: p99 de la pasarela 3–4 ms; concurrencia real 1; `payment-timeout` de la SAGA 30 s.

| Parámetro | Valor propuesto (producción) | Justificación |
|---|---|---|
| connect-timeout | 500 ms | techo para el `SYN`; la conexión local conecta en <1 ms |
| read-timeout | 2 s | ≫ p99 (4 ms); acota cada intento |
| slowCallDurationThreshold | 1 s | < read-timeout para que una llamada lenta que sí responde cuente como lenta |
| retry maxAttempts | 3 | 1 + 2 reintentos; el escenario transitorio 503→200 exige ≥2 |
| retry backoff | 200 ms, multiplicador 2, jitter ±50 % | esperas 200/400 ms con variación |
| circuit slidingWindowSize / minimumNumberOfCalls / failureRateThreshold | 10 / 5 / 50 % | abre tras degradación sostenida, no por un pico aislado |
| circuit waitDurationInOpenState | 10 s | recuperación medida 4 s; 30 s rechazaría medio minuto con la pasarela ya sana; mismo valor que los circuitos del gateway y de catálogo |
| bulkhead maxConcurrentCalls | 6 | concurrencia medida 1; como mucho 6 hilos de consumo si `CONCURRENCY` sube a las 6 particiones; más llamadas simultáneas serían un bug |

**Presupuesto de tiempo (peor caso):** 3 × (0,5 s + 2 s) + 0,2 s + 0,4 s (×1,5 de jitter) ≈ **8,4 s ≪ 30 s**. El timeout de la SAGA conserva ~21 s de margen.

El `maxConcurrentCalls = 20` del escenario de 25 simultáneos (20 en curso, 5 rechazados) se fija **solo en el perfil de test**; producción no se dimensiona para que pase un test.

Estas propiedades de producción y del perfil de test (esperas reducidas: `waitDurationInOpenState`, backoff cortos y `maxConcurrentCalls = 20`) son **zona protegida: petición a la persona**. Las dependencias (`resilience4j-spring-boot4` 2.4.0, `spring-boot-starter-aspectj`, Actuator) ya están en `payments-service/pom.xml`.

### 8. Evolución del vocabulario `reason` en `api/events` (petición a la persona)

El enum `reason` es cerrado y aparece en tres contratos publicados: `order-checkout-progressed.v1`, `order-checkout-progressed.v2` y `order-rejected.v1`. Ampliarlo con `PAYMENT_GATEWAY_UNAVAILABLE` y `PAYMENT_CAPACITY_EXCEEDED` es aditivo (no quita ni renombra valores). Consumidores: el detalle de ordering valida el vocabulario en `OrderSupportEventMapper` (se actualiza en este change); resumen, ventas diarias y ventas de Catálogo ignoran `OrderCheckoutProgressed`, y Catálogo ignora el motivo de `OrderRejected`. Por la regla de evolución compatible (AGENTS.md / `docs/events.md`), se **acepta** la ampliación aditiva sobre las versiones actuales (v2 de progreso y v1 de rechazo, sin versión nueva), actualizando el validador de detalle en el mismo cambio. La edición de `api/events/` (incluido el nuevo `payment-unavailable.v1.{schema,example}.json`) es zona protegida: la escribe la persona cuando el apply se detenga.

### 9. Migraciones (petición a la persona)

- **payments-service `V3`**: ampliar el `CHECK` de estado de `checkout_payment` con `CAPTURING`, `REFUNDING` y `UNAVAILABLE`, y añadir una columna `reason` nullable con su `CHECK` (`PAYMENT_GATEWAY_UNAVAILABLE` / `PAYMENT_CAPACITY_EXCEEDED`).
- **ordering `V22`** (siguiente versión libre; `catalog-prices-fallback` y `gateway-circuit-breakers` no añaden migraciones, verificado): ampliar `chk_checkout_saga_reason` con los dos motivos nuevos.

Ambas son expandir (no se edita ni renombra nada publicado). Son zona protegida: las escribe la persona cuando el apply se detenga.

### 10. Devolución: el fallo se relanza como infraestructura

La devolución no usa el fallback «seguro que no se cobró»: un fallo de la pasarela al devolver (circuito abierto, límite de concurrencia lleno o timeout) SHALL relanzarse como una excepción que la política del consumidor clasifica como infraestructura admitida (reintento sin agotamiento), de modo que nunca vaya al DLT. No se emite respuesta de anulación hasta que la pasarela confirme, porque una devolución pendiente no se puede dar por hecha ni por imposible.

## Reglas de arquitectura (que comprobará ArchUnit)

- `domain` y `application` de payments-service no dependen de Resilience4j, Spring AOP, ni clientes HTTP (reglas existentes `domain_is_free_of_frameworks`, `application_is_free_of_frameworks`, `core_does_not_depend_on_http_clients`).
- Las anotaciones de `io.github.resilience4j` solo aparecen en paquetes `infrastructure.adapters.*` (nueva regla del paso 10 del enunciado).
- `infrastructure.adapters.out.gateway` sigue siendo el único lugar que conoce el cliente HTTP y la cadena; `config` conecta los beans por constructor, sin clases anónimas.
- payments-service no importa clases de `ordering`: produce `PaymentUnavailable` solo por su outbox hacia `ordering.checkout-replies`.
- En ordering solo cambia el dominio/adaptadores del checkout (respuestas); no se tocan el adaptador de catálogo ni la respuesta de creación.

## Risks / Trade-offs

- [Borde de circuito abierto en un reintento] → el contexto por llamada impide declarar «seguro que no se cobró» si un intento previo envió la petición; se reporta incierto.
- [Ampliación del `reason` rompe consumidores] → es aditiva; solo el detalle de ordering valida el vocabulario y se actualiza en el mismo cambio; la edición de `api/events` la decide y hace la persona.
- [El reenvío tras una caída depende de la clave idempotente] → la pasarela simulada ya deduplica por clave; el escenario del paso 4 lo demuestra con el journal como oráculo.
- [Un 200 posterior es definitivo] → la pasarela devuelve el resultado original ante clave repetida; el adaptador no lo reinterpreta.
- [Dos transacciones por comando] → más escrituras; aceptable porque el camino es asíncrono (Kafka) y la concurrencia real es 1.

## Migration Plan

1. Autorizar (persona) las ediciones protegidas: `api/events`, migraciones `V3`/`V22` y propiedades `resilience4j.*` (producción y test).
2. Implementar el dominio y los tres tramos en payments-service (estados nuevos, eventos, servicio y configuración) con sus unitarios.
3. Reestructurar el adaptador (bean anotado + traducción) y añadir los tests WireMock de la tabla.
4. Implementar la respuesta `PaymentUnavailable` en ordering (solo checkout) con su test de «no devolución».
5. Ejecutar los IT de `payments-service` y `ordering` (incluido `CheckoutFailurePathsIT`) antes de dar por terminado.

Despliegue expandir-contraer: primero los contratos/migraciones (aditivos), después el productor de `PaymentUnavailable`; la SAGA ignora respuestas desconocidas hasta que su consumidor las interprete. Rollback: detener el productor nuevo y conservar los motivos ya emitidos como rechazos con motivo (sin revertir efectos financieros).
