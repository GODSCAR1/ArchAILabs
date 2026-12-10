# Lab S25 — Resiliencia de la comunicación Gateway → Microservicios (Sección 43)

> Enunciado original del máster, más las adaptaciones a este repo al final (decididas por Oscar el 2026-12-10). Donde el enunciado y las adaptaciones choquen, mandan las adaptaciones.

En este laboratorio vas a hacer resiliente el camino completo de una petición: del gateway a los microservicios y de estos a sus dependencias. Empezarás midiendo cómo se comporta el sistema sin protección cuando una dependencia se degrada. Después aplicarás los patrones de esta sección, cada uno en el sitio que le corresponde, y repetirás la misma prueba para demostrar con números que un fallo de la pasarela de pagos ya no tumba el catálogo.

## Contexto

Tras la Sección 35 tienes un gateway que enruta a catalog-service, ordering-service y payment-service, con timeouts y un fallback básico. ordering-service llama a catalog-service para obtener precios y, a través de PaymentGatewayAdapter, a la pasarela de pagos externa (simulada con WireMock). Hoy, si la pasarela tarda 30 segundos en responder, las peticiones de pago se acumulan en ordering-service y este deja de responder también a las consultas de pedidos. Al final, el gateway devuelve errores en rutas que no tienen nada que ver con los pagos.

## Objetivos

- Reproducir y medir un fallo en cascada con una dependencia lenta.
- Proteger las rutas del gateway con circuit breaker y respuestas de fallback correctas.
- Aplicar la cadena retry + circuit breaker + bulkhead en los adaptadores de salida de ordering-service.
- Hacer idempotente el cobro para poder reintentarlo.
- Automatizar los escenarios de fallo como tests.
- Documentar la política de resiliencia con valores justificados.

## Requisitos previos

- Lecciones 1 a 4 de esta sección.
- Laboratorio de la Sección 35 terminado: gateway y tres servicios arrancando con docker compose.
- Suite de integración de la Sección 26 en verde.

## Pasos

### 1. Línea base: provoca la cascada

Añade Toxiproxy al `compose.yaml`, entre ordering-service y la pasarela simulada:

```yaml
toxiproxy:
  image: ghcr.io/shopify/toxiproxy:2.13.0
  ports:
    - "8474:8474"      # API de administración
    - "9091:9091"      # proxy hacia la pasarela
```

```bash
docker compose exec toxiproxy /toxiproxy-cli create -l 0.0.0.0:9091 -u payment-gateway-mock:8080 payment_gateway
```

Apunta la URL de la pasarela en ordering-service a `http://toxiproxy:9091`. Lanza una carga constante durante dos minutos (k6 o la herramienta que prefieras) con tres tipos de petición a través del gateway: consultar el catálogo, consultar un pedido y pagar un pedido. A los 30 segundos, añade latencia a la pasarela:

```bash
docker compose exec toxiproxy /toxiproxy-cli toxic add -t latency -a latency=30000 payment_gateway
```

Anota en `docs/lab-s25.md`:

| Medida | Antes del fallo | Durante el fallo (sin protección) |
|---|---|---|
| Latencia p95 de GET /api/products | | |
| Latencia p95 de GET /api/orders/{id} | | |
| Tasa de errores de GET /api/orders/{id} | | |
| Tiempo hasta el error de POST /api/orders/{id}/pay | | |
| Conexiones activas del pool de ordering-service | | |

Elimina la latencia (`toxic remove`) y anota cuánto tarda el sistema en volver a la normalidad.

### 2. Dependencias y timeouts

En ordering-service: `resilience4j-spring-boot4` 2.4.0, `spring-boot-starter-aspectj` y Actuator. Revisa que todos los clientes HTTP tienen timeout de conexión y de lectura (Sección 35). Comprueba también que la llamada a la pasarela se hace fuera de la transacción de base de datos; si no, cada pago lento retiene una conexión del pool. Esa es, casi siempre, la causa de que las consultas de pedidos fallaran en el paso 1.

### 3. La cadena en el adaptador de la pasarela

En PaymentGatewayAdapter (lección 4):

- `@Retry`, `@CircuitBreaker` y `@Bulkhead` con la instancia `paymentGateway`.
- Propiedades con `retryExceptions`, `recordExceptions` e `ignoreExceptions` explícitas. `CallNotPermittedException` y `BulkheadFullException` quedan fuera del retry; `BulkheadFullException` y los 4xx, fuera del circuito.
- El fallback solo en `@Retry`, con una sobrecarga por motivo, que traduce a `PaymentGatewayUnavailable` o `PaymentCapacityExceeded`.
- En el adaptador web, esas excepciones del núcleo se devuelven como 503 con ProblemDetail y Retry-After.

Los valores no se copian de la lección. Mide el percentil 99 de la pasarela simulada y la concurrencia del paso 1, y deriva de ahí `slowCallDurationThreshold`, `maxConcurrentCalls` y el timeout por intento.

### 4. Cobro idempotente

Añade la cabecera `Idempotency-Key` al cliente de la pasarela, derivada del identificador del pedido. Configura WireMock con un escenario: el primer `POST /payments` tarda más que el timeout de lectura y el segundo responde 200. Comprueba que las dos peticiones llevan la misma clave. Añade a la pasarela simulada un stub que, ante una clave repetida, devuelva el resultado original: así el test demuestra que hay un único cargo.

### 5. Fallback con datos en cache para el catálogo

ordering-service necesita los precios de catalog-service. Protege CatalogPricesAdapter con `@CircuitBreaker(name = "catalog")` y un fallback que lee el último precio conocido de la cache de la Sección 16:

- Si hay precio en cache, el pedido se crea y el resultado indica que el precio puede no estar actualizado.
- Si no lo hay, falla con `CatalogUnavailable`: no se inventa un precio.

Decide y documenta cuánto tiempo aceptas un precio en cache para crear un pedido (es una decisión de negocio, no técnica).

### 6. Circuit breaker en el gateway

Las rutas del gateway también necesitan protección: si ordering-service deja de responder, el gateway no debe acumular peticiones. Añade el filtro CircuitBreaker de Spring Cloud Gateway a cada ruta, con un circuito por servicio:

```yaml
routes:
  - id: ordering
    uri: http://ordering-service:8080
    predicates:
      - Path=/api/orders/**
    filters:
      - name: CircuitBreaker
        args:
          name: ordering
          fallbackUri: forward:/fallback/unavailable
```

El filtro necesita el starter de Spring Cloud CircuitBreaker con Resilience4j que corresponda a la variante del gateway que montaste en la Sección 35 (`spring-cloud-starter-circuitbreaker-reactor-resilience4j` para la variante WebFlux). El bloque `routes` va bajo el mismo prefijo de propiedades que ya usas. La configuración de cada circuito es la de Resilience4j, en `resilience4j.circuitbreaker.instances`.

El controlador de `/fallback/unavailable` devuelve un 503 con ProblemDetail y Retry-After. No devuelve un 200 con un cuerpo vacío.

Dos decisiones que debes justificar en el ADR:

- El gateway no reintenta las rutas de ordering-service: los reintentos ya están en el adaptador (lección 3).
- El timeout del gateway es mayor que el peor caso de ordering-service con reintentos (lección 4).

### 7. Límites de entrada

Comprueba que el rate limiter del gateway (Sección 35) responde 429 con Retry-After en `POST /api/orders`. Añade en ordering-service un `@Bulkhead` de semáforo al informe de ventas (o a la operación más pesada que tengas), dimensionado para dejar libres la mayoría de las conexiones del pool.

### 8. Escenarios automatizados

Convierte la tabla de la lección 4 en tests del adaptador con WireMock, y añade tests de extremo a extremo con el módulo de Toxiproxy de Testcontainers:

| Escenario | Resultado esperado |
|---|---|
| Fallo transitorio de la pasarela (503, 200) | Pago correcto, 2 llamadas, misma Idempotency-Key |
| Pasarela caída | El circuito se abre; los pagos siguientes fallan en menos de 100 ms con 503 |
| Pasarela lenta (latencia de 30 s) | Cada pago falla en menos del presupuesto de tiempo; GET /api/orders/{id} sigue respondiendo |
| Recuperación de la pasarela | Pagos correctos tras waitDurationInOpenState, sin reiniciar nada |
| Tarjeta rechazada (400) repetida 50 veces | Una llamada por pago; el circuito sigue cerrado |
| catalog-service caído, precio en cache | El pedido se crea |
| catalog-service caído, sin cache | 503, sin pedido creado |
| 25 pagos simultáneos con la pasarela lenta | 20 en curso, 5 rechazados con 503; el circuito no se abre por los rechazos |

En el perfil de test, reduce las esperas (`waitDuration`, `waitDurationInOpenState`) para que la suite no dependa de `Thread.sleep`.

### 9. Repite la prueba del paso 1

La misma carga y el mismo fallo. Completa la tabla con una tercera columna, «Durante el fallo (con protección)», y añade:

| Medida | Valor |
|---|---|
| Tiempo desde el inicio del fallo hasta que se abre el circuito | |
| Llamadas recibidas por la pasarela durante el fallo (antes / después) | |
| Tiempo de recuperación tras eliminar la latencia | |
| Estado del circuito a lo largo de la prueba (/actuator/circuitbreakerevents) | |

El resultado esperado: las consultas de catálogo y de pedidos no se ven afectadas, los pagos fallan rápido con un mensaje claro y el sistema se recupera solo.

### 10. Protege el loop

| Capa | Qué añades |
|---|---|
| Guide | ADR de la política de resiliencia (siguiente número libre): orden de aspectos, regla del fallback, tabla de valores con su medida de origen, presupuesto de tiempo, qué capa reintenta. Enlazado en AGENTS.md junto con la plantilla del adaptador |
| Verify (tests) | Los escenarios del paso 8 en `./verify-quality.sh --full`; los de WireMock, más rápidos, también en `--fast` |
| Verify (arquitectura) | Regla de ArchUnit: anotaciones de `io.github.resilience4j` solo en paquetes adapter |
| Verify (zona protegida) | Las propiedades `resilience4j.*` de producción: un agente no puede subir un timeout o desactivar un circuito para que pase un test |

Pide a un agente que añada un cliente HTTP nuevo (por ejemplo, un servicio de notificaciones) siguiendo el ADR, y revisa el resultado contra la lista de errores comunes de las lecciones 1 a 4. Anota en `docs/lab-s25.md` qué omitió.

## Criterios de evaluación

| Criterio | Peso |
|---|---|
| Línea base medida y comparación antes/después con los mismos parámetros | 20% |
| Cadena retry + circuit breaker + bulkhead con excepciones bien clasificadas y fallback en la capa externa | 25% |
| Cobro idempotente demostrado con un test | 15% |
| Circuit breaker y fallback del gateway con respuestas 503 correctas | 15% |
| Escenarios de fallo automatizados | 15% |
| ADR con valores justificados por medidas | 10% |

## Pistas

- Si el circuito no se abre con la pasarela lenta, falta el timeout de lectura o `slowCallDurationThreshold` es mayor que ese timeout.
- Si los reintentos no se ejecutan, busca un `fallbackMethod` en una anotación interna.
- Si las consultas de pedidos siguen fallando durante la caída de la pasarela, la llamada externa sigue dentro de una transacción o comparte un cupo con ellas.
- Si el circuito se abre con tarjetas rechazadas, los 4xx no están en `ignoreExceptions`.
- Si un test de concurrencia da resultados distintos en cada ejecución, usa un retardo fijo en WireMock y un `CountDownLatch` para lanzar todas las llamadas a la vez.
- Si la anotación parece no hacer nada, comprueba que el método es público, que se llama desde otro bean y que `spring-boot-starter-aspectj` está en el classpath.

## Referencias

Resilience4j (Getting started con Spring Boot) · Spring Cloud Gateway (CircuitBreaker filter) · Spring Cloud Circuit Breaker · Toxiproxy · Testcontainers (módulo Toxiproxy) · WireMock (Stateful behaviour, escenarios) · Grafana k6.

## Adaptaciones a este repo (decididas el 2026-12-10)

El enunciado supone una arquitectura que este repo ya no tiene: desde el lab S22 (ADR 0021) el cobro es un paso de la SAGA por Kafka, y no hay `POST /api/orders/{id}/pay` síncrono. Decisiones:

1. **La pasarela externa la llama payments-service, no ordering-service.** Hoy `FakePaymentGateway` vive dentro de payments-service (en el mismo proceso, con la tabla `payments.fake_gateway_operation`). Se sustituye por un **`PaymentGatewayAdapter` HTTP** (puerto `PaymentGateway`, sin cambiar su firma salvo lo que exija la spec) hacia una **pasarela simulada con WireMock** (`payment-gateway-mock` en compose), con **Toxiproxy** en medio (`http://toxiproxy:9091`). El comportamiento por importe (aprobado, rechazado, sin respuesta, cobrado sin respuesta) pasa a stubs de WireMock. La cadena retry + circuit breaker + bulkhead (pasos 2–4) va en ese adaptador. No se deshace la SAGA.
2. **El antipatrón del paso 2 existe de verdad:** `TransactionalCapturePayment` envuelve toda la captura, así que la llamada a la pasarela ocurre dentro de la transacción. Se parte en tres tramos: transacción 1 (fijar el pago en estado de captura en curso, con el bloqueo actual), llamada a la pasarela **fuera** de transacción y transacción 2 (registrar el resultado y el outbox). Lo mismo en la devolución. Un reenvío del comando no puede cobrar dos veces: lo garantiza la `Idempotency-Key`.
3. **Idempotency-Key:** se conservan las claves que ya usa el repo, `capture-{sagaId}` y `refund-{sagaId}`, y viajan en la cabecera. El escenario del paso 4 (primer `POST` lento y segundo 200, misma clave, un único cargo) se hace sobre la captura.
4. **Qué significa cada fallback en un consumidor de Kafka** (aquí no hay respuesta HTTP al usuario):
   - `CallNotPermittedException` (circuito abierto) y `BulkheadFullException`: **seguro que no se llamó a la pasarela**. El fallback lanza `PaymentGatewayUnavailable` o `PaymentCapacityExceeded`, y el participante responde a la SAGA con un fallo con motivo explícito: falla rápido y la SAGA compensa.
   - Timeout o 5xx tras agotar los reintentos: **no se sabe si se cobró** (lección del S22: un timeout es «no lo sé», nunca un rechazo). Va por el camino `NO_RESPONSE` que ya existe, nunca como rechazo.
   - 4xx de negocio (tarjeta rechazada): `DECLINED`, sin reintento y sin contar en el circuito.
   - Los 503 con ProblemDetail y Retry-After del enunciado se aplican al **gateway** (paso 6) y a **`POST /api/orders` cuando catálogo no responde** (paso 5; `CatalogUnavailableException` ya devuelve 503 con `Retry-After`).
5. **Correspondencias de la tabla de medidas (pasos 1 y 9):**
   - «Pagar un pedido» = `POST /api/orders` (202) y sondeo de `GET /api/orders/{id}` hasta un estado final.
   - «Tiempo hasta el error del pago» = desde el 202 hasta que el checkout queda fallido.
   - «Conexiones activas del pool» = Hikari de **payments-service** (y, como control, el de ordering-service).
   - La cascada esperable ya no es en ordering, por la SAGA: hay que medirla y anotar lo que salga, aunque contradiga al enunciado.
6. **Cache de precios (paso 5):** ordering no tiene cache de precios; la de la Sección 16 (lab S11) es la de la ficha en catalog-service. Se añade una **cache Caffeine local en ordering** de «último precio conocido», que se llena con cada respuesta correcta de catalog-service. **Antigüedad máxima aceptada para crear un pedido: 15 minutos** (decisión de negocio de Oscar). «CatalogPricesAdapter» = el adaptador de precios actual (`CatalogOrderAmountCalculator` / `CatalogClient`). El 404 `product-not-found` y el resto de 4xx no cuentan en el circuito `catalog` ni activan el fallback. Que el precio puede no estar actualizado se indica con un campo **aditivo** en la respuesta (compatible para oasdiff).
7. **Gateway WebMVC:** el gateway es la variante **Server MVC** (`spring-cloud-starter-gateway-server-webmvc`), así que el starter es `spring-cloud-starter-circuitbreaker-resilience4j` (sin `reactor`). El prefijo es `spring.cloud.gateway.server.webmvc.routes`. Las rutas `/api/orders/**` y `/api/auth/**` están en Java (`GatewayRoutes`, por el rate limiting), y ahí el filtro se añade con el DSL de Java. Un circuito por servicio: `ordering` (pedidos, reservas, identidad y auth), `catalog` y `payments`. Hay que comprobar en la referencia de Gateway Server MVC el nombre exacto de los argumentos del filtro. El read-timeout actual del gateway es de 5 s (ADR 0017 §5) y debe seguir siendo mayor que el peor caso de ordering-service.
8. **Paso 7:** el rate limiter del gateway ya existe (60/min en `/api/orders/**`). Se comprueba el 429 con `Retry-After`. El bulkhead de semáforo va en la operación más pesada de ordering: el informe de ventas diarias del lab S21 o el export de admin, según cuál resulte más pesado al medir.
9. **Zona protegida** (AGENTS.md): los `pom.xml`, los `application*`, `compose.yaml`, `GatewayRoutes.java`, la `application.yaml` del gateway, `docs/adr/` y `verify-quality.sh` **los edita Claude directamente**, no el agente. Eso incluye dependencias, propiedades `resilience4j.*` de producción, filtros del gateway, ADR y scripts. El agente escribe adaptadores, anotaciones, excepciones, el controlador de fallback, los stubs de WireMock, el script de k6 y los tests. Si necesita tocar algo protegido, se detiene y lo pide.
10. **Medición con k6 en el homelab** (imagen `grafana/k6` en la red de compose; script versionado en `bench/`). La línea base exige que la pasarela ya sea HTTP, así que el primer change (`payment-gateway-over-http`) sustituye `FakePaymentGateway` **sin ninguna protección**: la llamada sigue dentro de la transacción y no hay retry ni circuito. La medición se hace después de ese change.
11. Nombres reales del repo: adaptadores en `infrastructure.adapters.in.*` / `infrastructure.adapters.out.*`. El siguiente ADR libre es el **0023**. El registro del lab va en `docs/lab-s25.md`.

### Orden de trabajo

| # | Change / tarea | Quién | Pasos |
|---|---|---|---|
| 0 | Compose (Toxiproxy, `payment-gateway-mock`), dependencias | Claude | 1, 2 |
| 1 | `payment-gateway-over-http`: adaptador HTTP sin protección, stubs por importe, script k6 | Agente | 1 |
| — | Línea base en el homelab y medida del p99 de la pasarela simulada | Oscar | 1 |
| 2 | `payment-gateway-resilience`: fuera de la transacción, cadena, Idempotency-Key, tests WireMock | Agente (+ Claude: propiedades) | 2, 3, 4, 8 |
| 3 | `catalog-prices-fallback`: Caffeine 15 min, circuito `catalog` | Agente (+ Claude: propiedades) | 5, 8 |
| 4 | `gateway-circuit-breakers`: filtro por servicio, `/fallback/unavailable`, 429, bulkhead del informe | Agente (+ Claude: rutas, dependencias) | 6, 7 |
| 5 | Tests E2E con Toxiproxy, repetición de la carga, ADR 0023, protecciones del loop | Agente + Claude + Oscar | 8, 9, 10 |

Los changes 3 y 4 no dependen de la línea base: pueden ir en paralelo en otro worktree mientras se mide.

## Referencia de la lección 4 (para el agente)

- **Orden de los aspectos** (de fuera hacia dentro): `Retry ( CircuitBreaker ( Bulkhead ( llamada ) ) )`. Cada reintento pasa por el circuito y cuenta en él. Un rechazo del circuito o del bulkhead no se reintenta.
- **Fallback solo en la capa más externa** (`@Retry`). Un `fallbackMethod` en `@CircuitBreaker` o en `@Bulkhead` se come la excepción y el retry nunca ve el fallo.
- **Clasificación explícita** por instancia: `retryExceptions` (timeouts, errores de conexión, 5xx), `recordExceptions` (lo mismo para el circuito) e `ignoreExceptions` (4xx de negocio, `BulkheadFullException`, `CallNotPermittedException` en el retry).
- **Presupuesto de tiempo:** `intentos × timeout por intento + suma de esperas ≤ presupuesto`. El timeout de lectura por intento es menor que `slowCallDurationThreshold`, o el circuito nunca ve llamadas lentas. Cada capa exterior espera más que el peor caso de la interior.
- **Solo reintenta una capa:** el adaptador. El gateway no reintenta.
- **Reintentar exige idempotencia:** sin `Idempotency-Key`, un reintento tras un timeout puede cobrar dos veces.
- Las anotaciones solo funcionan en métodos públicos llamados desde otro bean (proxy de AOP) y con `spring-boot-starter-aspectj`.
