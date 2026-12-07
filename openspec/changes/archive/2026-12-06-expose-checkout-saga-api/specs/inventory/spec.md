# Spec Delta

## MODIFIED Requirements

### Requirement: Registro atómico del evento con cada cambio de saldo
Cada cambio real del saldo SHALL incrementar su versión y registrar conjuntamente un evento durable con saldo absoluto y nueva versión. No cambiar el saldo SHALL no producir versión ni evento nuevos. Las reservas de pedidos nuevos SHALL proceder de la compra asíncrona, no de su creación HTTP.

#### Scenario: Reserva de pedido registra saldo y versión
- **GIVEN** saldo 10 y versión 4, y un pedido aceptado previamente
- **WHEN** su solicitud asíncrona reserva 3 unidades
- **THEN** saldo y versión quedan en 7 y 5, con evento de saldo 7/versión 5 confirmado conjuntamente
- **AND** no vuelve a crear el pedido ni lo confirma antes del cobro

#### Scenario: Reserva directa registra saldo y versión
- **GIVEN** saldo 10 y versión 4
- **WHEN** una reserva directa autorizada descuenta 3 unidades
- **THEN** saldo y versión quedan en 7 y 5, con evento durable conjunto; ningún pedido cambia

#### Scenario: Liberación registra saldo y versión
- **GIVEN** saldo 7 y versión 5
- **WHEN** se liberan 3 unidades
- **THEN** saldo y versión quedan en 10 y 6, con evento durable conjunto

#### Scenario: Ajuste autorizado registra saldo y versión
- **GIVEN** saldo 0 y versión 6
- **WHEN** una escritura autorizada fija el saldo en 12
- **THEN** saldo y versión quedan en 12 y 7, con evento durable conjunto; ningún pedido cambia

#### Scenario: Escritura sin cambio no inventa versión
- **WHEN** se escribe otra vez el saldo actual
- **THEN** saldo y versión permanecen iguales y no aparece evento nuevo; ningún pedido cambia

### Requirement: Rollback del evento con el saldo
Saldo, versión, reserva de compra y su respuesta durable SHALL confirmarse o revertirse conjuntamente en Inventario. Su fallo SHALL no borrar el pedido aceptado anteriormente ni alterar su compra. La cancelación legada y su liberación SHALL seguir siendo atómicas. Un rechazo de reserva SHALL no registrar cambios de saldo.

#### Scenario: Fallo al registrar el evento revierte la reserva
- **GIVEN** un pedido PENDING ya aceptado y su compra esperando reserva
- **WHEN** falla registrar el evento de saldo al procesar la reserva asíncrona
- **THEN** se revierten saldo, versión, reserva y respuesta de esa operación; no queda evento publicable
- **AND** pedido PENDING y compra anterior se conservan para reentrega, sin solicitar cobro

#### Scenario: Fallo al registrar el evento revierte la liberación
- **WHEN** falla el evento de saldo durante la cancelación de un PENDING legado sin compra
- **THEN** ni cancelación ni saldos, versiones o eventos se confirman; pedido y stock quedan como antes

#### Scenario: Reserva de varias líneas fallida no deja eventos
- **WHEN** una reserva asíncrona se rechaza porque una línea no tiene unidades suficientes
- **THEN** saldos y versiones siguen iguales, sin evento de saldo parcial y con respuesta durable de rechazo
- **AND** el pedido aceptado no se borra; su rechazo lo aplica posteriormente el coordinador
