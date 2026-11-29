# Spec Delta

## ADDED Requirements

### Requirement: Indisponibilidad de precios del catálogo
Si el servicio de precios falla o no responde a tiempo antes de fijar el importe, el sistema SHALL responder 503 con `Retry-After` y un problema propio de Pedidos, sin iniciar el intento de cobro ni modificar pedido o stock.

#### Scenario: Catálogo falla al consultar precios
- **WHEN** la consulta inicial de precios recibe un error 5xx o una conexión reiniciada
- **THEN** responde HTTP 503 con type `https://api.master-acdc.dev/problems/catalog-unavailable` y `Retry-After`; el pedido sigue PENDING, el stock no cambia y no se inicia el cobro

#### Scenario: Catálogo tarda demasiado en responder
- **WHEN** la consulta inicial de precios tarda 3 segundos
- **THEN** responde antes de 2,5 segundos con HTTP 503, type `https://api.master-acdc.dev/problems/catalog-unavailable` y `Retry-After`; el pedido sigue PENDING, el stock no cambia y no se inicia el cobro

#### Scenario: Falta precio en la respuesta del catálogo
- **WHEN** la respuesta de precios no incluye una línea del pedido
- **THEN** responde HTTP 422 con type `https://api.master-acdc.dev/problems/payment-price-unavailable`; el pedido sigue PENDING, el stock no cambia y no se inicia el cobro
