# Spec Delta

## ADDED Requirements

### Requirement: Nombres actuales en el detalle del pedido
GET `/api/orders/{id}` SHALL incluir `productName` en cada línea y `catalogAvailable` en el pedido, conservando los campos y controles de acceso existentes. Los nombres SHALL reflejar el catálogo actual y no modificar el pedido ni el stock.

#### Scenario: Detalle con nombres actuales
- **WHEN** un usuario autorizado consulta un pedido visible y Catálogo devuelve sus productos
- **THEN** responde HTTP 200 con el nombre actual de cada producto y `catalogAvailable: true`; pedido y stock no cambian

#### Scenario: Producto del pedido inexistente en Catálogo
- **WHEN** un usuario autorizado consulta un pedido visible y Catálogo responde sin uno de sus productos
- **THEN** responde HTTP 200 con `productName: null` en esa línea y `catalogAvailable: true`, conservando los nombres encontrados; pedido y stock no cambian

#### Scenario: Catálogo no disponible en el detalle
- **WHEN** un usuario autorizado consulta un pedido visible y Catálogo no responde
- **THEN** responde HTTP 200 con `productName: null` en todas las líneas y `catalogAvailable: false`; pedido y stock no cambian

#### Scenario: Detalle ajeno sigue protegido
- **WHEN** un cliente consulta un pedido ajeno
- **THEN** responde HTTP 404 con type `https://api.master-acdc.dev/problems/order-not-found`; pedido y stock no cambian
