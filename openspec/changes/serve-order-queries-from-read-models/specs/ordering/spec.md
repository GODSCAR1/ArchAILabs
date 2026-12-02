# Spec Delta

## MODIFIED Requirements

### Requirement: Listado de pedidos por estado

GET `/api/orders?status=<estado>` SHALL exigir `order:read-own` o `order:read-any` y filtrar en la consulta por cliente de la cuenta, salvo `order:read-any`. SHALL responder 200 sin paginar con resúmenes id/customerName/lineCount/totalUnits de vistas completas visibles coincidentes, eventualmente consistentes. Los requisitos de estado obligatorio, válido y exacto siguen vigentes tras autorizar. El nombre del cliente SHALL ser el capturado en el snapshot.

#### Scenario: Pedidos PAID listados con nombre y métricas
- **GIVEN** las vistas de los pedidos han alcanzado los eventos de confirmación
- **WHEN** CUSTOMER consulta PAID con pedidos propios y ajenos PAID
- **THEN** responde HTTP 200 solo con propios, id/customerName/lineCount/totalUnits correctos, sin cambiar pedidos ni stock

#### Scenario: Lectura global de pedidos por estado
- **GIVEN** las vistas han alcanzado los eventos de confirmación
- **WHEN** SUPPORT o ADMIN sin cliente asociado consulta PAID
- **THEN** responde HTTP 200 con todos los pedidos PAID y sus métricas, sin cambiar pedidos ni stock

#### Scenario: Cliente sin pedidos visibles
- **WHEN** CUSTOMER consulta PAID y solo existen vistas completas de pedidos ajenos PAID
- **THEN** responde HTTP 200 con [], sin cambiar pedidos ni stock

### Requirement: Detalle de pedido limitado por propiedad

GET `/api/orders/{id}` SHALL exigir permiso de lectura antes de consultar y devolver HTTP 200 con id/status/lines sin customerId para vistas completas visibles. La consulta SHALL limitar por cliente salvo `order:read-any`. Sin `minVersion`, id inválido, vista ausente o incompleta, o pedido ajeno SHALL producir el mismo 404 con type `https://api.master-acdc.dev/problems/order-not-found`. El detalle SHALL ser eventualmente consistente.

#### Scenario: Detalle propio y lectura global
- **GIVEN** una vista completa del pedido
- **WHEN** CUSTOMER consulta su pedido o SUPPORT/ADMIN consulta cualquier pedido existente
- **THEN** responde HTTP 200 con id/status/lines sin customerId, sin modificar pedidos ni stock

#### Scenario: Detalle ajeno o inexistente
- **WHEN** CUSTOMER consulta sin minVersion un pedido ajeno, inexistente o un id no UUID
- **THEN** responde HTTP 404 con type `https://api.master-acdc.dev/problems/order-not-found`; pedidos y stock no cambian

## REMOVED Requirements

### Requirement: Nombres actuales en el detalle del pedido

**Reason**: El detalle se reproduce desde nombres capturados; ya no consulta el catálogo actual.

**Migration**: Mantener `productName` y `catalogAvailable` en el JSON, con la semántica del requisito «Nombres capturados en el detalle del pedido». Los consumidores no deben interpretar `catalogAvailable` como disponibilidad actual de Catálogo. Sustituir los escenarios de consulta remota por escenarios de snapshot.

## ADDED Requirements

### Requirement: Nombres capturados en el detalle del pedido

GET `/api/orders/{id}` SHALL conservar `productName` por línea y `catalogAvailable`. Los nombres SHALL proceder del snapshot de creación o importación y no cambiar con Catálogo. `catalogAvailable` SHALL ser true si todas las líneas tienen nombre capturado, false si falta alguno. Un nombre ausente SHALL representarse como null, conservando los demás. Estas lecturas SHALL no modificar pedidos ni stock.

#### Scenario: Detalle conserva nombres aunque cambie Catálogo
- **GIVEN** una vista completa con todos los nombres capturados
- **WHEN** cambia el nombre de un producto en Catálogo y el propietario consulta el detalle
- **THEN** responde HTTP 200 con los nombres capturados y `catalogAvailable: true`, sin contactar con Catálogo; pedido y stock no cambian

#### Scenario: Captura parcial conserva los nombres disponibles
- **GIVEN** una vista completa con nombre capturado en una línea y nombre ausente en otra
- **WHEN** el propietario consulta el detalle
- **THEN** responde HTTP 200 con el nombre disponible, null para el ausente y `catalogAvailable: false`; pedido y stock no cambian

#### Scenario: Pedido importado no inventa nombres de producto
- **GIVEN** una vista completa procedente de importación histórica
- **WHEN** un usuario autorizado consulta el detalle
- **THEN** responde HTTP 200 con `productName: null` en todas las líneas y `catalogAvailable: false`; pedido y stock no cambian

#### Scenario: Caída actual de Catálogo no altera nombres capturados
- **GIVEN** una vista completa con nombres capturados y Catálogo caído
- **WHEN** el propietario consulta el detalle
- **THEN** responde HTTP 200 con los mismos nombres e indicador que antes de la caída; pedido y stock no cambian

### Requirement: Versión mínima en consulta de detalle

GET `/api/orders/{id}` SHALL aceptar `minVersion` opcional como entero positivo. Para un alcance autorizado SHALL devolver HTTP 200 solo con una vista completa de versión igual o superior. Si la vista aún no existe, está incompleta o es anterior, SHALL devolver HTTP 503, type `https://api.master-acdc.dev/problems/order-projection-pending` y `Retry-After: 1`, sin devolver datos antiguos. La lectura SHALL no modificar pedido ni stock.

#### Scenario: Versión mínima alcanzada devuelve la vista
- **GIVEN** una vista completa y visible en versión 3
- **WHEN** su propietario consulta GET `/api/orders/{id}?minVersion=3`
- **THEN** responde HTTP 200 con esa vista, sin añadir campos al JSON y sin modificar pedido ni stock

#### Scenario: Vista ausente o retrasada solicita reintento
- **GIVEN** un UUID válido, un alcance de lectura autorizado y una vista ausente, incompleta o de versión 2
- **WHEN** se consulta GET `/api/orders/{id}?minVersion=3`
- **THEN** responde HTTP 503 con type `https://api.master-acdc.dev/problems/order-projection-pending` y `Retry-After: 1`, sin datos del pedido anterior
- **AND** pedido y stock no cambian

#### Scenario: Pagar y consultar inmediatamente no devuelve el estado anterior
- **WHEN** el propietario confirma un pedido y recibe HTTP 200 con ETag `"3"`, y consulta inmediatamente el detalle con `minVersion=3`
- **THEN** recibe HTTP 200 con PAID o HTTP 503 con type `https://api.master-acdc.dev/problems/order-projection-pending` y `Retry-After: 1`, nunca PENDING ni PAYING
- **AND** al ponerse al día la vista recibe HTTP 200 con PAID; las consultas no modifican pedido ni stock

#### Scenario: Versión mínima inválida se rechaza
- **WHEN** un usuario autorizado consulta el detalle con minVersion cero, negativo, no entero o fuera del rango soportado
- **THEN** responde HTTP 400 con type `https://api.master-acdc.dev/problems/invalid-order-min-version`
- **AND** pedido y stock no cambian

#### Scenario: Versión mínima no amplía la propiedad
- **GIVEN** una vista cuyo propietario ya es conocido y distinto del cliente autenticado
- **WHEN** CUSTOMER consulta ese detalle con minVersion superior a su versión
- **THEN** responde HTTP 404 con type `https://api.master-acdc.dev/problems/order-not-found`, sin revelar versión ni datos; pedido y stock no cambian

#### Scenario: Sin cliente asociado no se espera una proyección
- **WHEN** CUSTOMER sin cliente asociado consulta el detalle con minVersion válido
- **THEN** responde HTTP 404 con type `https://api.master-acdc.dev/problems/order-not-found`; pedido y stock no cambian
