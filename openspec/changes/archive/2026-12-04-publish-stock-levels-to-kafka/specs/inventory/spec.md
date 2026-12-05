# Spec Delta

## ADDED Requirements

### Requirement: Registro atómico del evento con cada cambio de saldo
Cada cambio real de `available` SHALL incrementar `stock_version` en uno y registrar, en la misma transacción, un evento durable en `inventory_stock_outbox` con saldo absoluto y nueva versión. Una escritura que no cambia `available` SHALL no incrementar la versión ni registrar evento.

#### Scenario: Reserva de pedido registra saldo y versión
- **GIVEN** un saldo de 10 y versión 4
- **WHEN** una reserva de pedido descuenta 3 unidades
- **THEN** saldo y versión quedan en 7 y 5, y se registra en la misma transacción un evento con saldo 7 y versión 5

#### Scenario: Reserva directa registra saldo y versión
- **GIVEN** un saldo de 10 y versión 4
- **WHEN** se reservan 3 unidades mediante el caso de uso de reserva directa
- **THEN** saldo y versión quedan en 7 y 5, y se registra en la misma transacción un evento con saldo 7 y versión 5

#### Scenario: Liberación registra saldo y versión
- **GIVEN** un saldo de 7 y versión 5
- **WHEN** se liberan 3 unidades
- **THEN** saldo y versión quedan en 10 y 6, y se registra en la misma transacción un evento con saldo 10 y versión 6

#### Scenario: Ajuste autorizado registra saldo y versión
- **GIVEN** un saldo de 0 y versión 6
- **WHEN** una escritura autorizada de Inventario fija el saldo en 12
- **THEN** saldo y versión quedan en 12 y 7, y se registra en la misma transacción un evento con saldo 12 y versión 7; no se crea ni modifica ningún pedido

#### Scenario: Escritura sin cambio no inventa versión
- **WHEN** se vuelve a escribir el saldo que ya tiene el producto
- **THEN** no cambia `stock_version` ni se registra un evento nuevo; pedido y stock permanecen iguales

### Requirement: Rollback del evento con el saldo
El saldo, su versión y el evento SHALL confirmarse o revertirse juntos. Si falla el registro del evento, SHALL revertirse la operación completa, incluidos sus efectos sobre el pedido. Un rechazo de negocio SHALL no registrar ningún evento.

#### Scenario: Fallo al registrar el evento revierte la reserva
- **WHEN** falla el registro durable del evento después de descontar stock al crear un pedido
- **THEN** revierte la creación del pedido, el saldo y la versión, y no queda un evento publicable de esa operación

#### Scenario: Fallo al registrar el evento revierte la liberación
- **WHEN** falla el registro durable del evento durante la liberación de una cancelación
- **THEN** ni la cancelación ni los saldos, versiones o eventos de la operación quedan confirmados

#### Scenario: Reserva de varias líneas fallida no deja eventos
- **WHEN** una reserva descuenta un primer producto y falla por insuficiencia en otro
- **THEN** todos los saldos y versiones conservan sus valores originales y no queda ningún evento de esa reserva
