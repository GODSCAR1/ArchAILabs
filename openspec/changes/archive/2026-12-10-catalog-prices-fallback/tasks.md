# Tasks

## 1. Dominio y recorrido de la bandera

- [x] 1.1 Crear el value object de dominio `OrderAmount(total, pricesFromCache)` en `ordering.domain.model` y cambiar `OrderAmountCalculator.calculate` para devolverlo en lugar de `BigDecimal`. Verificar: compilan `domain` y `application`; los tests unitarios del puerto (`PrepareOrderServiceTest`, `CreateOrderServiceTest`) se adaptan y pasan.
- [x] 1.2 Propagar `pricesFromCache` por `PreparedOrder` y `OrderDetail` y construir `OrderDetail` con `false` en `RefundOrderService` y `CancelOrderService`. Verificar: compila `application`; `CreateOrderServiceTest` en verde.
- [x] 1.3 Añadir el campo aditivo `pricesFromCache` a `OrderResponse` y mapearlo en `OrderWebMapper`. Verificar: `OrderWebMapperTest` y `OrderControllerTest` en verde.
- [x] 1.4 Añadir a `CatalogUnavailableException` un campo `retryAfterSeconds` con valor por defecto 1 y hacer que `OrderExceptionHandler` escriba `Retry-After` con ese valor (sin resiliencia en `domain`/`application`). Verificar: test unitario del manejador y `OrderControllerTest` en verde.

## 2. Adaptadores de catálogo: circuito, cache y fallback

- [x] 2.1 Añadir a `CatalogOrderAmountCalculator` el `Clock`, la cache Caffeine de último precio por producto (valor con `sku`, `amount` y `acquiredAt`) y rellenarla con cada respuesta correcta de catalog-service. Verificar: test unitario del adaptador.
- [x] 2.2 Anotar `calculate` con `@CircuitBreaker(name = "catalog", fallbackMethod = "fromCache")` y añadir los fallback `fromCache(..., CatalogUnavailableException)` y `fromCache(..., CallNotPermittedException)` con lectura todo-o-nada (antigüedad ≤ 15 min medida con `Clock`; si falta o caduca una línea, `CatalogUnavailableException`). Ante `CallNotPermittedException`, lanzar con `retryAfterSeconds` = `waitDurationInOpenState` (vía `CircuitBreakerRegistry`, solo en infraestructura). Verificar: test unitario del fallback.
- [x] 2.3 Anotar `CatalogProductNamesAdapter.findByIds` con `@CircuitBreaker(name = "catalog", fallbackMethod = "noNames")`: lanzar `CatalogUnavailableException` en 5xx/timeout/conexión (los 4xx siguen devolviendo `Optional.empty()`) y el fallback `noNames` devuelve `Optional.empty()` para `CatalogUnavailableException` y `CallNotPermittedException`. Verificar: test unitario del adaptador de nombres.
- [x] 2.4 Probar el precio caducado (> 15 min) en el test unitario del adaptador con un `Clock` propio avanzado (sin `Thread.sleep` y sin tocar el `Clock` compartido del contexto). Verificar: test unitario en verde.
- [x] 2.5 Actualizar `OrderingConfiguration` para inyectar `Clock` y construir la cache (bean singleton). Verificar: arranca el contexto y `CatalogOrderAmountCalculatorTest` en verde.

## 3. Propiedades del circuito (petición a la persona)

- [x] 3.1 Solicitar a la persona los valores de producción y de test de `resilience4j.circuitbreaker.instances.catalog.*` (zona protegida, `application.properties`); proponer los del design. El agente se detiene aquí hasta que una persona los fije. Verificar: revisión humana.

## 4. Tests de integración con WireMock

- [x] 4.1 Escenario «catalog-service caído, precio en cache → el pedido se crea» con `@DisplayName("Crear pedido con catálogo caído y último precio en cache")`: WireMock con fallo de transporte y precio en cache → HTTP 202 con `pricesFromCache: true`. Verificar: test en verde.
- [x] 4.2 Escenario «catalog-service caído, sin cache → 503, sin pedido creado» con `@DisplayName("Crear pedido con catálogo caído")`: ids de producto nuevos (nunca cotizados antes en ese contexto, para no depender del orden) → 503 `catalog-unavailable`, sin pedido ni stock. Verificar: test en verde.
- [x] 4.3 Escenario «404 repetido sin abrir el circuito» con `@DisplayName("404 product-not-found repetido no usa el precio en cache")` y `@DisplayName("Otro 4xx repetido no usa el precio en cache")`: 404/4xx repetidos → 422 `payment-price-unavailable` / 500 `catalog-call-failed`, sin fallback. Verificar: test en verde.
- [x] 4.4 Escenario «circuito abierto crea sin esperar timeouts» con `@DisplayName("Circuito abierto crea con precio en cache sin esperar timeouts")`: circuito `catalog` abierto y precio en cache → 202 con `pricesFromCache: true` y sin llamar a nombres (no espera el timeout). Verificar: test en verde.
- [x] 4.5 Escenario «circuito abierto informa Retry-After» con `@DisplayName("Circuito abierto informa Retry-After del tiempo de apertura")`: circuito abierto y sin precio en cache → 503 `catalog-unavailable` con `Retry-After` = `waitDurationInOpenState`. Verificar: test en verde.

## 5. Contrato

- [x] 5.1 Añadir `pricesFromCache` al contrato, regenerar `api/openapi.yaml` y comprobar con oasdiff que es aditivo (no-rompedor). Verificar: gate de contratos de `verify-quality.sh --full`.

## 6. Verificación de cierre

- [x] 6.1 Ejecutar los IT de ordering que se toquen con `bash scripts/remote-run.sh` (o avisar si Docker/homelab no está disponible).

## Workflow follow-up

- Tras revisión humana y merge, una persona archiva el change (`openspec archive`) y sincroniza la spec principal; el agente no archiva ni sincroniza.
- La regla de ArchUnit de resiliencia (anotaciones `io.github.resilience4j` y Caffeine solo en adapters) la escribe una persona en el change 5, con alcance de todos los paquetes adapter; no es parte de este change.
