# Lab S25 — Resiliencia del camino de la petición

Registro del laboratorio. La línea base del paso 1 la mide Oscar con `bash bench/run-resilience.sh`
tras el change `payment-gateway-over-http`: la pasarela ya es HTTP (WireMock tras Toxiproxy) y todavía
no hay timeouts, retry ni circuit breaker. Los resultados se guardan en `bench/results/`.

## Paso 1 — Línea base sin protección

Carga constante de 2 minutos contra el gateway; a los 30 s se añaden 30 s de latencia a la pasarela
con Toxiproxy y se retiran al terminar.

| Medida | Antes del fallo | Durante el fallo (sin protección) | Tras retirar la latencia |
|---|---|---|---|
| Latencia p95 de `GET /api/products` | | | |
| Latencia p95 de `GET /api/orders/{id}` | | | |
| Tasa de errores de `GET /api/orders/{id}` | | | |
| Tiempo hasta el error de `POST /api/orders` | | | |
| Conexiones activas del pool de `payments-service` | | | |
| Conexiones activas del pool de `ordering-service` | | | |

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
