# Tasks

La implementación queda bloqueada en el grupo 1 hasta que una persona aplique los cambios de zona protegida descritos en `design.md`. El agente escribe el controlador de fallback, el decorador del bulkhead y los tests; no toca `GatewayRoutes.java`, la `application.yaml` del gateway, los `application*` ni las propiedades `resilience4j.*`.

## 1. Zona protegida (petición a la persona)

- [x] 1.1 Una persona aplica a las rutas del gateway (propiedades y `GatewayRoutes.java`) el filtro `CircuitBreaker` por servicio, el `Retry-After` del 429 por cupo y la subida del read-timeout a 7 s, y añade las propiedades `resilience4j.circuitbreaker.*` y `resilience4j.bulkhead.*` de producción según `design.md`. Verificación: `openspec validate gateway-circuit-breakers --strict` y rutas con el filtro presentes; el agente se detiene aquí si no se aplican.

## 2. Fallback del gateway

- [x] 2.1 Implementar el controlador `/fallback/unavailable`: 503 `service-unavailable` (o 504 `gateway-timeout` para timeout, distinguiendo por la excepción del circuito) con ProblemDetail y `Retry-After` (`1` s para fallo de transporte suelto; `wait-duration-in-open-state` para circuito abierto), nunca un 200 vacío. Verificación: test unitario `GatewayFallbackTest` con los casos timeout/conexión/circuito abierto.

## 3. Circuitos del gateway (tests E2E con WireMock)

- [x] 3.1 Con Pedidos caído, la ruta responde 503 con ProblemDetail y `Retry-After`, el circuito queda abierto y Catálogo sigue respondiendo. Verificación: `GatewayCircuitBreakerIT` `@DisplayName("Fallo de Pedidos no corta el catálogo")`.
- [x] 3.2 Un 4xx y un 503 de negocio pasan intactos y no abren el circuito. Verificación: `GatewayCircuitBreakerIT` `@DisplayName("Respuesta 4xx del servicio no abre el circuito")` y `@DisplayName("Respuesta 503 de negocio no abre el circuito")`.
- [x] 3.3 Circuitos independientes: catálogo abierto no corta pedidos. Verificación: `GatewayCircuitBreakerIT` `@DisplayName("Circuitos separados por servicio")`.
- [x] 3.4 El timeout responde 504 con `Retry-After` y el servicio caído responde 503 con `Retry-After` al abrirse el circuito. Verificación: `GatewayCircuitBreakerIT` `@DisplayName("Timeout responde 504 con Retry-After")` y `@DisplayName("Servicio caído responde 503 con Retry-After y abre el circuito")`.
- [x] 3.5 Una persona añade la aserción de cabecera `Retry-After` a los tests protegidos del rate limiter (`GatewayProxyIT`: `@DisplayName("Petición 61 del mismo sujeto se limita")` y `@DisplayName("Login 11 de la misma IP se limita")`); el agente no los edita (zona protegida). Verificación: esos tests en verde tras el cambio del 429.
- [x] 3.6 Una respuesta de 3 s (por debajo del read-timeout de 7 s y del TimeLimiter de 8 s) llega intacta y no abre el circuito. Verificación: `GatewayCircuitBreakerIT` `@DisplayName("Respuesta de 3 s pasa sin abrir el circuito")`.

## 4. Bulkhead de creación de pedido

- [x] 4.1 Implementar el decorador de entrada web del bulkhead de semáforo sobre la creación de pedido (máx. concurrencia, `maxWaitDuration 0`, fallback que lanza la excepción de capacidad). Verificación: test unitario del decorador con el puerto de aplicación; no tocar `domain` ni `application`.
- [x] 4.2 Mapear la excepción de capacidad a HTTP 503 `checkout-capacity-exceeded` con `Retry-After: 1` en el handler web. Verificación: test del handler `should_map_capacity_exceeded_when_bulkhead_is_full`.
- [x] 4.3 Con el bulkhead lleno, la petición extra se rechaza sin crear pedido ni reservar stock (CountDownLatch, sin `Thread.sleep`). Verificación: test de concurrencia `@DisplayName("Cupo de creación agotado se rechaza")`.
- [x] 4.4 El límite es global entre sujetos. Verificación: test `@DisplayName("El límite es global entre sujetos")`.

## 5. Integración

- [x] 5.1 Ejecutar los tests nuevos del gateway (`bash ./mvnw -B -f gateway/pom.xml verify`) y de Pedidos, y confirmar que cada escenario de las specs tiene su `@DisplayName` exacto en verde.

## Workflow follow-up

- Tras la revisión humana del PR, una persona archiva el change y actualiza `docs/lab-s25.md` con el resultado del paso 6 y 7.
