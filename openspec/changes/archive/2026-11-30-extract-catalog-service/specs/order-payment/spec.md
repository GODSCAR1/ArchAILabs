# Spec Delta

## MODIFIED Requirements

### Requirement: Entrega recuperable de confirmación
El sistema SHALL procesar las confirmaciones pendientes al menos una vez y aplicar al catálogo el stock actual de la fuente de inventario. La proyección SHALL actualizar e invalidar solo los productos cuyo stock cambió; una confirmación repetida con el mismo stock no SHALL forzar otra invalidación. El fallo SHALL dejar el evento disponible para otro intento. Una invalidación perdida se corrige por el TTL de L2, de hasta 11 minutos.

El relay y el job de reconciliación pueden escribir fuera de orden: el catálogo puede mostrar temporalmente stock anterior hasta que un evento posterior o la reconciliación vuelvan a proyectar el stock actual.

#### Scenario: Confirmación repetida es idempotente
- **WHEN** la misma confirmación se procesa dos veces sin cambios adicionales de inventario
- **THEN** el stock proyectado es idéntico al stock actual y no hay descuento adicional

#### Scenario: Fallo de proyección se recupera
- **WHEN** falla la proyección y posteriormente vuelve a estar disponible
- **THEN** la confirmación sigue pendiente hasta procesarse correctamente y termina reflejando el stock actual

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
