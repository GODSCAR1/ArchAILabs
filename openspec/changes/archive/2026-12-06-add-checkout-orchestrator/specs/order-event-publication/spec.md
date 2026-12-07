# Spec Delta

## MODIFIED Requirements

### Requirement: Publicación atómica del evento de integración

El sistema SHALL registrar, en la misma transacción que confirma cada transición del pedido, un evento durable con identidad estable y mensaje de integración completo para los siete tipos del contrato, incluido el reembolso y el rechazo. El mensaje SHALL validar contra su esquema y la identidad SHALL no cambiar entre reintentos. Una confirmación sin importe, o un reembolso sin líneas, SHALL revertir la transacción sin confirmar el pedido.

#### Scenario: Confirmación publica un registro válido contra el esquema
- **WHEN** un propietario confirma un pedido PENDING y la pasarela autoriza
- **THEN** responde HTTP 200 y queda exactamente un evento durable de confirmación con clave igual al pedido y un mensaje de integración que valida contra su esquema
- **AND** el stock reservado no cambia

#### Scenario: Reembolso publica un registro válido contra el esquema
- **WHEN** un usuario autorizado reembolsa un pedido PAID o SHIPPED
- **THEN** responde HTTP 200 y queda exactamente un evento durable de reembolso con clave igual al pedido y un mensaje de integración que valida contra su esquema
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

#### Scenario: Rechazo local publica el contrato v1 existente
- **WHEN** la compra termina FAILED y se aplica el rechazo local del pedido PENDING
- **THEN** se confirma REJECTED con un solo evento OrderRejected v1, clave orderId y versión consecutiva
- **AND** payload contiene sagaId, motivo original, líneas, origen PENDING y destino REJECTED, sin datos personales
- **AND** el pedido conserva identidad y líneas y el stock no cambia por el efecto local

## ADDED Requirements

### Requirement: Confirmación conserva importe y origen reales

OrderConfirmed SHALL reflejar el origen real: PENDING para la compra orquestada y PAYING para la autorización HTTP anterior. La compra orquestada SHALL usar como fixedAmount el total fijado en su SAGA, sin recalcular ni redondear. SHALL conservar el contrato v1 y el resto de datos de la confirmación, sin fabricar un paso de pago iniciado.

#### Scenario: Confirmación orquestada conserva origen e importe
- **WHEN** se acepta el cobro de una compra orquestada con pedido PENDING
- **THEN** se registra un solo OrderConfirmed con fromStatus PENDING, toStatus PAID y fixedAmount igual al total de la compra
- **AND** la versión del pedido aumenta una sola vez y no se añade un evento de entrada en PAYING
- **AND** el stock reservado permanece sin cambios

#### Scenario: Confirmación HTTP conserva origen PAYING
- **WHEN** la autorización HTTP anterior completa su fase de pago
- **THEN** responde HTTP 200 y conserva OrderPaymentStarted seguido de OrderConfirmed con fromStatus PAYING y el importe fijado del intento
- **AND** mantiene sus versiones consecutivas y no modifica el stock
