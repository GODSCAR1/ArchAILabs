# Spec Delta

## MODIFIED Requirements

### Requirement: Inicio sobre pedido pendiente e importe recibido
El coordinador SHALL iniciar una compra sobre PENDING existente con sagaId, total y moneda fijados, tomar sus líneas y registrar una reserva en RESERVING_STOCK. SHALL no consultar precios ni reservar en memoria. La creación HTTP SHALL invocarlo en la misma transacción que crea el pedido y su evento; el caso de uso interno SHALL seguir admitiendo ids de pedido y compra distintos.

#### Scenario: Inicio durable solicita una reserva
- **GIVEN** un pedido PENDING sin reserva previa e importe válido
- **WHEN** se inicia su compra mediante el caso de uso interno o como parte de POST `/api/orders`
- **THEN** conserva RESERVING_STOCK, una solicitud durable de reserva con sus líneas y sagaId y el plazo inicial de diez segundos
- **AND** el inicio no modifica stock ni solicita cobro; la variante HTTP responde 202 con Location, sin esperar al participante

## REMOVED Requirements

### Requirement: Compatibilidad del flujo HTTP anterior
**Reason**: El paso 4b SHALL sustituir la compatibilidad temporal de 4a por creación con inicio de compra atómico y SHALL retirar la confirmación HTTP.
**Migration**: Usar POST `/api/orders` 202 y consultar Location. La reserva/captura viajan por mensajes; PENDING sin compra de versiones anteriores conserva solo su cancelación legada.
