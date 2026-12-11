# Proposal

## Why

Si un servicio deja de responder, el gateway acumula peticiones contra él y, sin un cortocircuito, cada una espera hasta el read-timeout (5 s) mientras el resto de rutas se degrada por contención. Hoy el gateway solo traduce fallos de transporte (504/503) pero no deja de llamar a un servicio caído, y no existe límite de concurrencia sobre la entrada del checkout en Pedidos.

## What Changes

- Añadir un circuit breaker por servicio en las rutas del gateway (variante Server MVC): `ordering`, `catalog` y `payments`, con un fallback `/fallback/unavailable` que responde 503 (o 504 para timeout) con ProblemDetail y `Retry-After`, nunca un 200 vacío.
- Decidir qué abre el circuito: solo errores de transporte y timeouts del gateway; una respuesta rápida del servicio (4xx, 401, 429 o un 503 de negocio como `catalog-unavailable`) pasa intacta y NO abre el circuito.
- El gateway NO reintenta; se recalcula el peor caso real de `POST /api/orders` (dos llamadas secuenciales a catálogo, ≈ 5 s) y se propone subir el read-timeout del gateway para superarlo con margen.
- Añadir un límite de concurrencia (bulkhead de semáforo) sobre la creación de pedido en Pedidos, dimensionado para dejar libre la mayoría del pool de conexiones, que responde 503 con `Retry-After` cuando está lleno.
- Comprobar el rate limiter: hoy el 429 de `POST /api/orders` NO lleva `Retry-After`; añadirlo.

## Capabilities

### New Capabilities

- `gateway-circuit-breaker`: circuit breaker por servicio en el gateway, clasificación de fallo y fallback `/fallback/unavailable` con 503/504, ProblemDetail y `Retry-After`.

### Modified Capabilities

- `gateway-edge`: el 429 de rate limiting y los fallos de transporte (504/503) pasan a incluir la cabecera `Retry-After`.
- `ordering`: límite de concurrencia en la creación de pedido; cuando está lleno, `POST /api/orders` responde 503 con ProblemDetail y `Retry-After` sin crear pedido ni iniciar SAGA.

## Impact

- Gateway: `GatewayRoutes.java` (rutas en Java DSL), `application.yaml` (rutas en propiedades), un controlador nuevo `/fallback/unavailable` y las propiedades `resilience4j.circuitbreaker.*` de producción. Zona protegida: los cambios en rutas, `application.yaml` y propiedades `resilience4j.*` los aplica una persona.
- Pedidos: decorador de entrada web con el límite de concurrencia y el mapeo de la respuesta 503 con `Retry-After`; propiedades `resilience4j.bulkhead.*`.
- Sin cambios en `CatalogClient`, `CatalogOrderAmountCalculator` ni `pricing` (otro agente trabaja en paralelo en el fallback de precios de catálogo).

## Non-goals

- No reintentos en el gateway: los reintentos de negocio viven en los adaptadores de los servicios (lección 3), no en el proxy.
- No circuit breaker ni bulkhead en los adaptadores de salida de payments/catalog dentro de los servicios: eso es parte de los cambios 2 y 3 del lab.
- No fallback con precio en cache para catálogo (change `catalog-prices-fallback`, en paralelo).
- No cambios en `CatalogClient`, `CatalogOrderAmountCalculator` ni `pricing`.
- No decidir los valores finales de producción de `resilience4j.*`: se proponen en el design como petición a la persona (zona protegida).
