# Spec Delta

## MODIFIED Requirements

### Requirement: Creación con precios disponibles y lecturas autónomas
Crear SHALL requerir precios antes de persistir: actuales de Catálogo o, si Catálogo no responde, el último precio conocido de cada línea con una antigüedad máxima de 15 minutos. Sin precio utilizable SHALL rechazar sin pedido ni compra nuevos ni cambios de stock. La respuesta SHALL indicar el uso del último precio conocido con `pricesFromCache: true` y SHALL omitir el campo cuando los precios son actuales. La ausencia de nombres SHALL seguir siendo tolerable si hay precios. Las lecturas SHALL seguir disponibles sin Catálogo.

#### Scenario: Crear pedido con catálogo caído y último precio en cache
- **WHEN** CUSTOMER crea por el gateway con Catálogo caído y el último precio conocido de cada línea tiene menos de 15 minutos
- **THEN** recibe HTTP 202 con id/status PENDING/lines, Location, ETag `"1"` y `pricesFromCache: true`; crea pedido y compra y no modifica stock

#### Scenario: Crear pedido con catálogo caído
- **WHEN** CUSTOMER crea por el gateway con Catálogo caído y sin último precio conocido de alguna línea
- **THEN** recibe HTTP 503, type `https://api.master-acdc.dev/problems/catalog-unavailable`, Retry-After `1`; no crea pedido ni compra y no modifica stock

#### Scenario: Crear pedido con catálogo caído y precio en cache caducado
- **WHEN** CUSTOMER crea por el gateway con Catálogo caído y el último precio conocido de alguna línea con 15 minutos o más de antigüedad
- **THEN** recibe HTTP 503, type `https://api.master-acdc.dev/problems/catalog-unavailable`, Retry-After `1`; no crea pedido ni compra y no modifica stock

#### Scenario: Consultar pedidos con catálogo caído
- **WHEN** CUSTOMER consulta por el gateway detalle propio y listado PENDING con Catálogo caído y vistas completas
- **THEN** ambas respuestas son HTTP 200 con formato y alcance existentes; pedido y stock no cambian

#### Scenario: Circuito abierto crea con precio en cache sin esperar timeouts
- **WHEN** el circuito de Catálogo está abierto y CUSTOMER crea con el último precio conocido de cada línea con menos de 15 minutos
- **THEN** recibe HTTP 202 con `pricesFromCache: true` sin esperar los timeouts de precios ni de nombres; crea pedido y compra, no modifica stock y tolera la ausencia de nombres

#### Scenario: Circuito abierto informa Retry-After del tiempo de apertura
- **WHEN** el circuito de Catálogo está abierto y CUSTOMER crea sin último precio conocido vigente
- **THEN** recibe HTTP 503, type `https://api.master-acdc.dev/problems/catalog-unavailable`, con `Retry-After` igual al tiempo que el circuito sigue abierto; no crea pedido ni compra y no modifica stock

## ADDED Requirements

### Requirement: Errores de precios 4xx no activan el precio en cache
Cuando Catálogo rechaza la consulta de precios con un 4xx, la creación SHALL conservar su contrato sin usar el último precio conocido ni degradar a 503, por muchas veces que se repita.

#### Scenario: 404 product-not-found repetido no usa el precio en cache
- **WHEN** CUSTOMER crea con un producto desconocido y Catálogo responde 404 `product-not-found` repetidamente
- **THEN** cada intento responde HTTP 422, type `https://api.master-acdc.dev/problems/payment-price-unavailable`; no crea pedido ni compra y no modifica stock

#### Scenario: Otro 4xx repetido no usa el precio en cache
- **WHEN** CUSTOMER crea y Catálogo responde un 4xx distinto de `product-not-found` repetidamente
- **THEN** cada intento responde HTTP 500, type `https://api.master-acdc.dev/problems/catalog-call-failed`; no crea pedido ni compra y no modifica stock
