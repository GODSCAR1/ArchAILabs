# Design

## Context

El gateway (variante Server MVC, `spring-cloud-starter-gateway-server-webmvc`) enruta a ordering-service (`/api/orders/**`, `/api/auth/**`, `/api/products/*/reservations`, `/api/admin/**`, `/api/users/**`), catalog-service (`/api/products/**`) y payments-service (`/api/payments/**`). Hoy traduce fallos de transporte con `GatewayTransportProblems` (504 timeout / 503 conexión) y limita por usuario en `/api/orders/**` y por IP en el login (`GatewayRoutes.normalizeLimit`), pero sigue llamando a un servicio caído y no limita la concurrencia de entrada del checkout.

La dependencia `spring-cloud-starter-circuitbreaker-resilience4j` ya está en `gateway/pom.xml`; `resilience4j-spring-boot4` (2.4.0) y `spring-boot-starter-aspectj` ya están en el `pom.xml` raíz. Zona protegida: `GatewayRoutes.java`, `gateway/src/main/resources/application.yaml`, los `application*` de todos los servicios y las propiedades `resilience4j.*` de producción; esos cambios los aplica una persona.

Véase `proposal.md` para la motivación.

## Goals / Non-Goals

**Goals:**
- Un circuito por servicio en el gateway (ordering, catalog, payments) con fallback `/fallback/unavailable` correcto (503/504 + ProblemDetail + `Retry-After`, nunca 200 vacío).
- Clasificar el fallo: transporte/timeout abren el circuito; respuestas HTTP rápidas no.
- Límite de concurrencia (semáforo) sobre la creación de pedido en Pedidos, que no agote el pool.
- Completar el 429 del rate limiter con `Retry-After`.

**Non-Goals:**
- No reintentos en el gateway (los reintentos de negocio viven en los adaptadores de los servicios).
- No circuit breaker ni bulkhead en los adaptadores de salida de payments/catalog (changes 2 y 3).
- No fallback de precios con cache (change `catalog-prices-fallback`, en paralelo): no tocar `CatalogClient`, `CatalogOrderAmountCalculator` ni `pricing`.

## Decisions

### 1. Circuito por servicio y dónde se declara el filtro

Un circuito por servicio enrutado: `ordering` (pedidos, auth/login, identidad y reservas), `catalog` y `payments`. El filtro `CircuitBreaker` de Spring Cloud Gateway Server MVC se declara así (referencia oficial):

- Propiedades (bajo `spring.cloud.gateway.server.webmvc.routes`): `filters: [{ name: CircuitBreaker, args: { name: <servicio>, fallbackUri: forward:/fallback/unavailable } }]`.
- Java DSL: `CircuitBreakerFilterFunctions.circuitBreaker("<servicio>", "/fallback/unavailable")` (método estático importado).

Las rutas en propiedades son `inventory-reservations` (→ ordering), `catalog` (→ catalog), `payments` (→ payments) e `identity` (→ ordering); las rutas en Java (`GatewayRoutes`) son `orders`, `login` y `auth` (las tres → ordering). El filtro se añade a cada una con el circuito de su servicio.

### 2. Qué abre el circuito (y cómo encaja con `GatewayTransportProblems`)

El filtro `CircuitBreaker` (Server MVC) envuelve la llamada al destino y registra como fallo **solo las excepciones** que lanza esa llamada; **no** abre el circuito por código HTTP salvo que se configure `statusCodes`. Decisión: **no** configurar `statusCodes`. Consecuencias:

- Errores de transporte y timeouts (que llegan como excepciones, p. ej. `ResourceAccessException` envolviendo `ConnectException`/`HttpTimeoutException`/`SocketTimeoutException`) **sí** cuentan y abren el circuito.
- Una respuesta HTTP rápida del servicio (4xx, 401, 429 o un 503 de negocio como `catalog-unavailable`) **no** es una excepción: se devuelve intacta y **no** abre el circuito. Esto conserva el requisito «Transparencia de respuestas del servicio» de `gateway-edge`.

Encaje con `GatewayTransportProblems`: al estar el filtro en todas las rutas, la excepción de transporte se registra en el circuito y, al existir `fallbackUri`, se reenvía a `/fallback/unavailable`; `GatewayTransportProblems.handleTransport` deja de alcanzarse para rutas protegidas. El controlador de fallback pasa a ser el único punto que convierte transporte/circuito en ProblemDetail. Para conservar la distinción 504/503 existente, el controlador inspecciona la excepción que el filtro deja en el atributo de petición (`CIRCUITBREAKER_EXECUTION_EXCEPTION_ATTR`): timeout → 504 `gateway-timeout`; conexión o circuito abierto (`CallNotPermittedException`) → 503 `service-unavailable`. El `Retry-After` depende de la causa: con el circuito abierto, `wait-duration-in-open-state` (el máximo que seguirá abierto); con un fallo de transporte suelto, `1` s. `GatewayTransportProblems` conserva el handler de 404 (`NoResourceFoundException`); el handler de `ResourceAccessException` queda como defensa residual (p. ej. si alguna ruta futura no lleva filtro). El controlador declara un handler por método HTTP (GET, POST, PUT, PATCH y DELETE) porque el forward conserva el método de la petición original.

El forward también pasa por la cadena de seguridad: Boot 4 registra el filtro de Spring Security para todos los *dispatcher types*, así que el reenvío interno a `/fallback/unavailable` se autenticaría y rompería el fallback de las rutas públicas (la ficha de catálogo es anónima). Por eso `GatewayFallbackSecurity` declara una cadena propia, de orden anterior y limitada a `/fallback/**`, que permite el acceso y exime de CSRF solo al dispatch `FORWARD`; las peticiones externas a esa ruta siguen pasando por CSRF. La ruta solo devuelve una constante 503, sin datos de negocio.

### 3. El gateway no reintenta; read-timeout > peor caso, y TimeLimiter por encima

El gateway no añade reintentos: la cadena retry + circuit breaker + bulkhead vive en los adaptadores de los servicios (lección 3), y reintentar en el proxy duplicaría efectos de escritura (POST no idempotente). Peor caso real de `POST /api/orders` con el circuito `catalog` de Pedidos todavía cerrado (catálogo lento, no caído): `PrepareOrderService` hace **dos llamadas secuenciales** a catálogo — precios (`CatalogClient.prices`) y nombres (`CatalogProductsClient.products`), ambas del grupo `catalog` con connect 500 ms y read 2 s — más la transacción local, despreciable. Peor caso ≈ 2 × (500 ms + 2 s) = **5 s** (≈ 4 s de lectura si el connect es rápido). El read-timeout actual del gateway, 5 s (ADR 0017 §5), **no** supera ese peor caso: está en el límite y el gateway podría agotar una compra legítima pero lenta. Se propone a la persona subirlo a **7 s** (5 s + 2 s de margen). El timeout del gateway sigue abriendo el circuito antes de que una ruta cuelgue indefinidamente. El retry de transporte del JDK HttpClient para GET/HEAD (máximo uno) permanece como está, por debajo del filtro.

Spring Cloud CircuitBreaker envuelve cada llamada en un `TimeLimiter` con **1 s por defecto**, que cortaría cualquier ruta legítima que tarde más (una respuesta de 3 s, por ejemplo). El único timeout del gateway es el read-timeout: se fija `resilience4j.timelimiter.instances.{ordering,catalog,payments}.timeout-duration` a **8 s**, por encima del read-timeout de 7 s, para que no se adelante. Un test (`GatewayCircuitBreakerIT`, `@DisplayName("Respuesta de 3 s pasa sin abrir el circuito")`) fija que una respuesta de 3 s llega intacta.

### 4. Rate limiter: 429 sin `Retry-After` (hoy), se añade

El 429 actual (`GatewayRoutes.normalizeLimit`) devuelve ProblemDetail sin cabecera `Retry-After`. Se añade `Retry-After` calculado desde el cupo real: el bucket repone el cupo **entero al final de cada minuto** (`refillIntervally`), así que el peor caso de espera es **un periodo completo** y el valor es el periodo en segundos, **`60`**, tanto para pedidos como para el login. Aplica a `/api/orders/**` y al login (misma `normalizeLimit`). Cambio en `GatewayRoutes.java` (protegido).

### 5. Bulkhead de semáforo sobre la creación de pedido

El «informe de ventas diarias» del enunciado **no existe como operación HTTP en este repo**: es una proyección interna por Kafka que escribe en MongoDB, sin endpoint (lab S21). El «export de admin» es una descarga de fichero desde disco, sin Hikari. Tras el S21, las lecturas de pedidos van a MongoDB; el pool de Hikari lo comparten los comandos y la SAGA (respuestas de checkout, timeouts, relays). La operación HTTP más pesada que consume Hikari es `POST /api/orders` (entrada del checkout: precios y nombres a catálogo fuera de transacción + transacción de reserva + `StartCheckout`).

Decisión: bulkhead de semáforo sobre la creación de pedido, en el adaptador web de entrada (`infrastructure.adapters.in.web`), **no** en `application` ni en `domain`. Un decorador (`BulkheadCreateOrderUseCase`) que implementa el caso de uso, recibe del registro el `Bulkhead` `checkout` y ejecuta la llamada con `executeSupplier`; con el semáforo lleno (`BulkheadFullException`) lanza `CheckoutCapacityExceededException`, que el handler web traduce a 503 `checkout-capacity-exceeded` + `Retry-After: 1`. El decorador va por dentro de la autorización, así que solo las creaciones permitidas consumen cupo. Se usa el `Bulkhead` del registro (no la anotación `@Bulkhead`): el decorador no es el bean superior de la cadena de autorización y así el límite se prueba como una unidad, sin depender del proxy AOP. `maxWaitDuration = 0` (semáforo: rechaza al instante cuando está lleno, sin cola). Dimensionado para dejar libre la mayoría del pool: con pool por defecto 10 (no configurado), `maxConcurrentCalls = 4` deja 6 libres (60 %) para la SAGA y el resto de comandos; el valor final se ajusta al tamaño real del pool en producción (propiedad protegida). Es distinto del rate limiter del gateway: este limita por usuario; el bulkhead limita la concurrencia global de checkouts y protege a la SAGA de una ráfaga.

Compromiso: el bulkhead envuelve **toda** la creación, incluidas las dos llamadas a catálogo (fuera de transacción, pero dentro del decorador), así que con el catálogo lento el bulkhead también limita checkouts aunque el pool de Hikari esté libre. Es el coste de proteger a la SAGA de una ráfaga; se acepta porque las lecturas ya van a MongoDB y la contención real son la SAGA y los relays, y porque el rechazo es inmediato (sin cola).

## Reglas de arquitectura

- Las anotaciones de `io.github.resilience4j` viven solo en `infrastructure.adapters` (web, en Pedidos; filtros, en el gateway). `domain` y `application` no dependen de resilience4j, Spring ni Kafka.
- El decorador del bulkhead es un adaptador de entrada más: implementa el caso de uso y no recibe ni devuelve el agregado (usa el resultado de aplicación).
- El controlador de fallback vive en el paquete raíz del gateway (frontera sin dominio); no depende de módulos de negocio.
- No se añaden dependencias entre módulos: el gateway no toca `ordering`/`catalog`/`pricing`; Pedidos no toca `CatalogClient` ni `CatalogOrderAmountCalculator` (cambio paralelo).

## Risks / Trade-offs

- [Un 503 de negocio podría confundirse con un fallo real] → mitigado: no se configura `statusCodes`; solo excepciones abren el circuito. El test «Respuesta 503 de negocio no abre el circuito» lo fija.
- [Perder la distinción 504/503 al reenviar al fallback] → mitigado: el controlador de fallback distingue timeout de conexión/circuito abierto.
- [`GatewayTransportProblems.handleTransport` queda sin alcanzar] → mitigado: se conserva el handler como defensa residual y se documenta; no se elimina sin revisión.
- [Dimensionado del bulkhead sin medida] → mitigado: el valor de producción lo fija una persona sobre el tamaño real del pool; el valor propuesto (4/10) se documenta como punto de partida.
- [read-timeout del gateway (5 s) en el límite del peor caso] → mitigado: se propone subirlo a 7 s (petición a la persona, sección «Cambios en zona protegida»).
- [Los valores de `resilience4j.*` son zona protegida] → mitigado: el apply se detiene y pide a la persona aplicar los cambios exactos listados abajo.

## Cambios en zona protegida (petición a la persona)

El agente escribe adaptadores, el controlador de fallback, el decorador del bulkhead y los tests; **se detiene** y pide a una persona estos cambios exactos:

1. `gateway/src/main/resources/application.yaml`: añadir a cada ruta en propiedades el filtro `CircuitBreaker` con `name` de su servicio y `fallbackUri: forward:/fallback/unavailable` (inventory-reservations e identity → `ordering`; catalog → `catalog`; payments → `payments`).
2. `GatewayRoutes.java`: en `orders`, `login` y `auth`, añadir `.filter(circuitBreaker("ordering", "/fallback/unavailable"))` (import estático de `CircuitBreakerFilterFunctions.circuitBreaker`), y añadir al 429 de `normalizeLimit` un `Retry-After` de **`60`** segundos (un periodo de reposición del cupo).
3. `gateway/src/main/resources/application.yaml` (o el archivo de propiedades de resiliencia): añadir `resilience4j.circuitbreaker.instances.{ordering,catalog,payments}` con `sliding-window-size`, `minimum-number-of-calls`, `failure-rate-threshold`, `wait-duration-in-open-state` y `permitted-number-of-calls-in-half-open-state` (valores de producción decididos por la persona; propuesta inicial: ventana 10, mínimo 5 llamadas, 50 %, 10 s abierto, 3 en semiabierto), y `resilience4j.timelimiter.instances.{ordering,catalog,payments}.timeout-duration = 8s` (por encima del read-timeout de 7 s; el valor por defecto de 1 s cortaría rutas legítimas).
4. `src/main/resources/application.properties` (Pedidos): añadir `resilience4j.bulkhead.instances.checkout.max-concurrent-calls` (propuesta: 4) y tipo semáforo, sobre el tamaño real del pool.
5. `gateway/src/main/resources/application.yaml`: subir `spring.http.clients.read-timeout` de 5 s a **7 s** (peor caso 5 s + 2 s de margen).

## Migration Plan

Despliegue aditivo: añadir el filtro a las rutas y el controlador de fallback sin quitar `GatewayTransportProblems`; el comportamiento normal (200/4xx/5xx pasando) no cambia, y solo los fallos de transporte pasan a llevar `Retry-After` y a contar en el circuito. Rollback: quitar el filtro de las rutas (una persona) y el comportamiento vuelve al actual; el bulkhead se desactiva quitando la propiedad/el decorador sin pérdida de datos.

## Open Questions

- Valor final de `maxConcurrentCalls` del bulkhead y de los umbrales de cada circuito, a fijar por una persona sobre el tamaño real del pool y la carga medida (Docker no disponible ahora para medir).
