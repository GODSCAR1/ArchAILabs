# Spec Delta

## ADDED Requirements

### Requirement: Creación y lectura independientes del catálogo
El sistema SHALL permitir crear, consultar el detalle y listar pedidos por estado aunque catálogo esté caído, manteniendo permisos, propiedad y validaciones existentes. La creación SHALL reservar contra Inventario sin consultar precios; el fallo de precios SHALL producirse al confirmar, no al crear. Una pasada fallida de reconciliación SHALL no interrumpir estas operaciones.

#### Scenario: Crear pedido con catálogo caído
- **GIVEN** catálogo está parado, una cuenta CUSTOMER con cliente asociado y un producto con stock suficiente en Inventario
- **WHEN** el cliente crea el pedido mediante POST `/api/orders` a través del gateway
- **THEN** recibe HTTP 201 con id, status PENDING y líneas sin customerId; reserva únicamente las unidades solicitadas y no necesita precios de catálogo

#### Scenario: Consultar pedidos con catálogo caído
- **GIVEN** catálogo está parado y existen pedidos propios y ajenos
- **WHEN** CUSTOMER consulta por el gateway GET `/api/orders/{id}` de un pedido propio y GET `/api/orders?status=PENDING`
- **THEN** ambas respuestas son HTTP 200, contienen solo pedidos visibles y conservan su formato; ningún pedido ni stock cambia
