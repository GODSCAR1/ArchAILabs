# Spec Delta

## Purpose

Publicar el reembolso hacia el topic de integración como un sexto tipo, en orden con el resto de versiones y con identidad estable, en lugar de conservarlo sin publicar.

## MODIFIED Requirements

### Requirement: Publicación atómica del evento de integración
El sistema SHALL registrar, en la misma transacción que confirma cada transición del pedido, un evento durable con identidad estable y mensaje de integración completo para los seis tipos del contrato, incluido el reembolso. El mensaje SHALL validar contra su esquema y la identidad SHALL no cambiar entre reintentos. Una confirmación sin importe, o un reembolso sin líneas, SHALL revertir la transacción sin confirmar el pedido.

#### Scenario: Confirmación publica un registro válido contra el esquema
- **WHEN** un propietario confirma un pedido PENDING y la pasarela autoriza
- **THEN** queda exactamente un evento durable de confirmación con clave igual al pedido y un mensaje de integración que valida contra su esquema
- **AND** el stock reservado no cambia

#### Scenario: Reembolso publica un registro válido contra el esquema
- **WHEN** un usuario autorizado reembolsa un pedido PAID o SHIPPED
- **THEN** queda exactamente un evento durable de reembolso con clave igual al pedido y un mensaje de integración que valida contra su esquema
- **AND** el stock no cambia

#### Scenario: Fallo al registrar el evento revierte el pedido
- **WHEN** falla el guardado de la transacción después de intentar registrar el evento de una transición
- **THEN** no queda ningún registro publicable de esa operación
- **AND** pedido, versión, historial y stock permanecen como antes de la transición

#### Scenario: Importe ausente revierte la confirmación
- **WHEN** la confirmación no lleva importe
- **THEN** la transacción se revierte sin registrar un evento de integración
- **AND** el pedido permanece en el estado anterior y el stock no cambia

#### Scenario: Reembolso sin líneas revierte la transacción
- **WHEN** el reembolso no lleva líneas
- **THEN** la transacción se revierte sin registrar un evento de integración
- **AND** el pedido permanece en el estado anterior y el stock no cambia

## REMOVED Requirements

### Requirement: Reembolso conservado sin publicar
**Reason**: el reembolso ahora se traduce a un mensaje de integración y lo publica el relay como cualquier otra transición, de modo que la vista de ventas puede revertir la venta.
**Migration**: `OrderIntegrationEventMapper` deja de devolver `null` para `OrderRefunded` y produce un sobre con `type` `OrderRefunded`, `fromStatus`, `toStatus` REFUNDED y líneas. Las filas históricas de reembolso con `message` nulo se conservan sin publicar (no se backfillean).
