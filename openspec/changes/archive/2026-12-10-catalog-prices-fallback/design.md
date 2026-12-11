# Design

## Context

ordering calcula el importe de un pedido al crearlo llamando a catalog-service por `GET /internal/catalog/prices` (puerto `OrderAmountCalculator`, adaptador `CatalogOrderAmountCalculator` con el cliente HTTP del grupo `catalog`, read-timeout 2 s según ADR 0017 §5) y, a continuación, los nombres por `GET /internal/catalog/products` (puerto `FindProductNames`, adaptador `CatalogProductNamesAdapter`, mismo grupo HTTP). Hoy el puerto de precios devuelve `BigDecimal` y, si la llamada falla, el adaptador traduce: 4xx → `PaymentPriceUnavailableException` (404 `product-not-found`) o `CatalogCallFailedException` (resto), y timeouts/conexión/5xx → `CatalogUnavailableException`, que la capa web devuelve como 503 `catalog-unavailable` con `Retry-After: 1`. El adaptador de nombres traga hoy cualquier fallo y devuelve `Optional.empty()`. No hay cache de precios ni protección del circuito. Véase proposal.md para la motivación.

## Goals / Non-Goals

**Goals:** aceptar la creación con el último precio conocido (≤ 15 min) cuando Catálogo no responde, sin inventar ni mezclar precios, y que los 4xx sigan su contrato sin abrir circuito.

**Non-Goals:** no reintentar la llamada, no cachear stock ni decidir disponibilidad, no tocar gateway/payments-service/informe de ventas.

## Decisions

- **Value object de dominio para el importe con frescura.** Cambiar `OrderAmountCalculator.calculate` para devolver un value object de dominio puro `OrderAmount(BigDecimal total, boolean pricesFromCache)` en `ordering.domain.model`. El puerto deja de devolver `BigDecimal`. Alternativa descartada: devolver `BigDecimal` y transportar la frescura por un canal lateral (out-param/ThreadLocal) — ensucia el puerto y el dominio. Alternativa descartada: un enum de frescura — hoy un booleano es suficiente y más simple.

- **Recorrido de la bandera hasta la respuesta.** `OrderAmount` se propaga por `PreparedOrder` (nuevo campo `pricesFromCache`) → `OrderDetail` (nuevo campo) → `OrderResponse` (campo `pricesFromCache`) → `OrderWebMapper`. El DTO omite el campo cuando es `false` (`@JsonInclude(NON_DEFAULT)`): con precios actuales la respuesta conserva exactamente la forma anterior y «ausente» significa «al día». Los constructores de `OrderDetail` en cancelación y reembolso fijan `false`, así que esas respuestas tampoco lo emiten; solo es significativo en la creación 202. Alternativa descartada: un tipo de retorno nuevo específico de creación — más código sin ganancia, y `OrderDetail` ya es el resultado de aplicación compartido.

- **Circuito y fallback en el adaptador.** `@CircuitBreaker(name = "catalog", fallbackMethod = "fromCache")` sobre `calculate`. Clasificación por las excepciones de dominio que el propio adaptador produce: `ignoreExceptions` = `PaymentPriceUnavailableException`, `CatalogCallFailedException` (derivadas de 4xx; no cuentan ni activan fallback); `recordExceptions` = `CatalogUnavailableException` (timeouts, conexión y 5xx); un `CallNotPermittedException` (circuito abierto) va al fallback. Dos métodos `fromCache(List<OrderLine>, CatalogUnavailableException)` y `fromCache(List<OrderLine>, CallNotPermittedException)` comparten una lectura común de cache. Alternativa descartada: un único `fromCache(..., Throwable)` con `instanceof` — los dos métodos explícitos documentan la clasificación sin ramas.

- **Nombres en el mismo circuito.** `CatalogProductNamesAdapter.findByIds` también se anota con `@CircuitBreaker(name = "catalog", fallbackMethod = "noNames")`. Para que sus fallos cuenten, deja de tragar 5xx/timeouts/conexión y lanza `CatalogUnavailableException`; los 4xx siguen devolviendo `Optional.empty()` y no cuentan. El fallback `noNames(...)` devuelve `Optional.empty()` (nombres ausentes, ya tolerado por la spec) tanto para `CatalogUnavailableException` como para `CallNotPermittedException`. Con el circuito abierto, ninguna de las dos llamadas espera el timeout. Alternativa descartada: seguir tragando los fallos de nombres — el circuito nunca se abriría por esa ruta y seguiría esperando el timeout.

- **Retry-After según el estado del circuito, sin acoplar dominio ni application a resilience4j.** `CatalogUnavailableException` (dominio) gana un campo `int retryAfterSeconds` con valor por defecto 1. El `OrderExceptionHandler` escribe `Retry-After` con ese valor en lugar del literal `1`. El fallback ante `CallNotPermittedException` (circuito abierto) consulta el `CircuitBreaker` `catalog` vía `CircuitBreakerRegistry` (solo en infraestructura) y lanza `CatalogUnavailableException` con `retryAfterSeconds` igual al `waitDurationInOpenState` redondeado hacia arriba y con mínimo 1 s (nunca `0`: «reintenta ya» contra un circuito recién abierto solo añade presión); ante un fallo suelto reusa el valor por defecto (1 s). Alternativa descartada: leer el estado del circuito desde el manejador de errores web — metería resilience4j en la capa de entrada y acoplaría más capas.

- **Cache Caffeine de último precio conocido, con reloj.** En el adaptador, un `Cache<UUID, CachedPrice>` con `CachedPrice(String sku, long amount, Instant acquiredAt)`. Se rellena con cada respuesta correcta de catalog-service. La antigüedad se mide con el `Clock` inyectado (nunca con `expireAfterAccess` de Caffeine): un precio vale si `acquiredAt.plus(15 minutos).isAfter(clock.instant())`. Caffeine se usa solo como almacén acotado (`maximumSize`), no para decidir la caducidad de negocio. El fallback es todo-o-nada: si falta una línea o alguna está caducada, lanza `CatalogUnavailableException` y no crea pedido; nunca se inventa ni se mezcla un precio.

- **Clock en el adaptador.** `CatalogOrderAmountCalculator` recibe `Clock` además de `CatalogClient` y `OrderPricing`; `OrderingConfiguration.orderAmountCalculator` ya dispone del bean `Clock`.

- **Cache singleton y aislamiento de tests.** La cache Caffeine es un bean singleton compartido por todo el contexto de Spring, también entre IT. Cada IT de este change usa ids de producto nuevos (nunca cotizados antes en ese contexto) para que «sin cache» no dependa del orden de ejecución. El escenario de precio caducado se prueba en el test unitario del adaptador con un `Clock` propio avanzado, no avanzando un `Clock` compartido del contexto.

- **Propiedades del circuito (zona protegida; petición a la persona).** Valores de producción propuestos, derivados del read-timeout de 2 s de catálogo: `sliding-window-type: COUNT_BASED`, `sliding-window-size: 10`, `minimum-number-of-calls: 5`, `failure-rate-threshold: 50`, `slow-call-rate-threshold: 100`, `slow-call-duration-threshold: 1500ms` (menor que el timeout de 2 s para que las llamadas lentas se vean), `wait-duration-in-open-state: 30s`, `permitted-number-of-calls-in-half-open-state: 3`, `record-exceptions: CatalogUnavailableException`, `ignore-exceptions: PaymentPriceUnavailableException, CatalogCallFailedException`. Perfil de test con esperas cortas: `minimum-number-of-calls: 1`, `sliding-window-size: 2`, `wait-duration-in-open-state: 100ms`, `permitted-number-of-calls-in-half-open-state: 1`. Una persona (Claude) los fija en `application.properties` y el perfil de test; el agente se detiene en ese punto del apply.

- **Contrato aditivo.** `api/openapi.yaml` añade el campo opcional `pricesFromCache` a la respuesta 202 de POST `/api/orders` (también a cancelación y reembolso, que comparten `OrderResponse`), con descripción «presente y true solo cuando el importe sale del último precio conocido»; se regenera el contrato y se comprueba con oasdiff que es no-rompedor.

## Reglas de arquitectura

- Las anotaciones de `io.github.resilience4j` y el uso de Caffeine viven solo en `infrastructure.adapters.out.catalog`; `domain` y `application` no dependen de resiliencia ni de Caffeine. La regla de ArchUnit que lo comprueba es zona protegida y la escribe una persona en el change 5 con alcance de todos los paquetes adapter; no se escribe en este change.
- El puerto `OrderAmountCalculator` (en `domain.port`) y su value object de retorno `OrderAmount` son de dominio puro; la conversión y la frescura las transporta el adaptador, nunca al revés.
- ordering sigue consultando catalog-service solo por su API publicada desde infraestructura; no se tocan tablas, colecciones, entidades ni repositorios de otro contexto, ni se añaden puertos o fronteras nuevos.

## Risks / Trade-offs

- [Precio desactualizado aceptado] → negocio fija 15 minutos como tope; el campo `pricesFromCache: true` deja el caso observable y auditable.
- [Circuito mal calibrado] → los 4xx se ignoran y `slowCallDurationThreshold` es menor que el read-timeout, así el circuito solo abre por fallos reales; los valores definitivos los confirma una persona.
- [Cache evicta precios aún válidos] → se usa `maximumSize` para acotar memoria; un precio evictado solo provoca un 503, nunca un precio inventado.
- [Fallback no invocado por error de proxy] → el método anotado es público y se llama desde otro bean; se añade test de integración que cubre el camino real.

## Migration Plan

Cambio aditivo y local a ordering: no requiere migración de datos. Despliegue normal; el contrato HTTP añade un campo opcional, compatible con consumidores anteriores. Rollback = revertir el bean y las propiedades, sin datos persistentes nuevos.

## Open Questions

- Confirmación humana de los valores de producción del circuito (los propuestos arriba) y del nombre del campo aditivo `pricesFromCache`.
