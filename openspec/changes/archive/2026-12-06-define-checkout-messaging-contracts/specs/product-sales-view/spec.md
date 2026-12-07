# Spec Delta

## MODIFIED Requirements

### Requirement: Eventos ajenos ignorados

El sistema SHALL ignorar los eventos cuyo tipo no proyecta, incluidos los de pago, sin alterar la vista ni enviarlos al topic de fallos. OrderRefunded SHALL proyectarse como reversión de la venta y OrderRejected SHALL proyectarse como liberación de la reserva, no como tipos desconocidos.

#### Scenario: Los eventos de pago no cambian la vista
- **WHEN** llega un evento de inicio o de abandono de pago
- **THEN** la vista de ventas y reservas queda sin cambios
- **AND** el evento no va al topic de fallos

#### Scenario: Un tipo desconocido no cambia la vista
- **WHEN** llega un evento con un tipo que el sistema no proyecta
- **THEN** la vista de ventas y reservas queda sin cambios
- **AND** el evento no va al topic de fallos

## ADDED Requirements

### Requirement: Rechazo libera la reserva proyectada

Catálogo SHALL interpretar OrderRejected v1 como liberación de las cantidades reservadas por OrderPlaced, cualquiera que sea su motivo. SHALL mantener las unidades vendidas, sin consultar otros servicios ni cambiar stock real. La liberación SHALL aplicarse una sola vez por producto y eventId y conservar la suma conmutativa existente ante desorden, sin imponer un suelo al saldo.

#### Scenario: Rechazo libera la reserva de la vista
- **GIVEN** una creación que reservó dos unidades de un producto en la vista
- **WHEN** llega su rechazo con esas dos unidades, incluido el motivo INSUFFICIENT_STOCK
- **THEN** la vista queda con cero unidades reservadas y las vendidas no cambian
- **AND** el rechazo no va al DLT ni modifica el pedido o el stock real

#### Scenario: Rechazo duplicado libera una sola vez
- **WHEN** el mismo OrderRejected se entrega dos veces o se procesa concurrentemente
- **THEN** cada producto registra una única aplicación y una sola liberación de su cantidad
- **AND** las unidades vendidas, el pedido y el stock real quedan sin cambios

#### Scenario: Rechazo anterior a creación converge en la vista
- **WHEN** se procesa OrderRejected y después OrderPlaced del mismo pedido con las mismas líneas
- **THEN** la suma termina con cero unidades reservadas y las unidades vendidas quedan sin cambios
- **AND** no se pierde la liberación aunque el saldo intermedio sea negativo
- **AND** pedido y stock real quedan sin cambios

### Requirement: Contrato de rechazo aceptado sin datos personales

El consumidor de Catálogo SHALL aceptar el ejemplo canónico OrderRejected v1 y campos adicionales compatibles, proyectando solo productos, cantidades e identidad/fecha del evento. SHALL mantener la exclusión del identificador y nombre del cliente y no requerir importe para liberar la reserva.

#### Scenario: Catálogo acepta el ejemplo de rechazo
- **WHEN** se deserializa el ejemplo canónico OrderRejected con campos adicionales
- **THEN** se obtiene una liberación con los productos y cantidades originales, sin requerir importe
- **AND** no se mapean datos personales y el pedido y stock real quedan sin cambios
