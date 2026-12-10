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
