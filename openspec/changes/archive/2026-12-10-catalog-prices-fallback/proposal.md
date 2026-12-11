# Proposal

## Why

Hoy, si catalog-service no responde, POST `/api/orders` rechaza con 503 `catalog-unavailable` aunque el precio de cada línea se conozca de segundos antes. Un fallo transitorio de Catálogo tumbaría la creación de pedidos pese a que el precio reciente es suficientemente fiable para aceptar la compra.

## What Changes

- Proteger la consulta de precios de ordering a catalog-service con un cortacircuitos y un fallback que usa el último precio conocido por producto, guardado en una cache local.
- Meter también la consulta de nombres (`FindProductNames`) en el mismo circuito, con fallback «sin nombres» (ya tolerado): con el circuito abierto, ninguna de las dos llamadas espera timeouts.
- Aceptar la creación del pedido con el último precio conocido cuando Catálogo no responde y todas las líneas tienen precio en cache con menos de 15 minutos de antigüedad; la respuesta lo indica con un campo aditivo `pricesFromCache`.
- Si falta el precio de alguna línea o alguno está caducado, rechazar con HTTP 503, type `https://api.master-acdc.dev/problems/catalog-unavailable`, sin crear pedido ni compra ni modificar stock. `Retry-After` vale `1` ante un fallo suelto, y el tiempo que el circuito sigue abierto cuando la causa es el circuito abierto. Nunca se inventa ni se mezcla un precio.
- Conservar la clasificación de los 4xx: `404` `product-not-found` → 422 `payment-price-unavailable`; el resto de 4xx → 500 `catalog-call-failed`. Los 4xx no cuentan en el circuito ni activan el fallback.

## Capabilities

### New Capabilities

Ninguna.

### Modified Capabilities

- `ordering`: la creación de un pedido puede usar el último precio conocido (antigüedad ≤ 15 minutos) cuando Catálogo no responde, e indicarlo en la respuesta con `pricesFromCache`; el rechazo sin precio utilizable se conserva.

## Impact

Pedidos (adaptadores de precios y de nombres, puertos `OrderAmountCalculator` y `FindProductNames`, flujo de creación y respuesta de POST `/api/orders`), contrato HTTP `api/openapi.yaml` (campo aditivo `pricesFromCache`) y configuración de resiliencia `resilience4j.circuitbreaker.instances.catalog.*` (zona protegida). La regla de ArchUnit de resiliencia la escribe una persona en el change 5. No cambia catalog-service, payments-service, gateway ni el informe de ventas.

## Non-goals

- No cachear stock ni decidir disponibilidad con la cache (solo precios).
- No reintentar la llamada a catalog-service (solo el fallback con cache); el retry es ajeno a este change.
- No proteger las rutas del gateway ni el bulkhead del informe de ventas (otros changes en paralelo).
- No inventar precios ni mezclar precios frescos y cacheados en un mismo pedido.
- No fijar en este artefacto los valores definitivos de producción del circuito: se proponen y los confirma una persona.
