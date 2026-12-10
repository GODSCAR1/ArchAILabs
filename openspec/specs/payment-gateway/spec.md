# payment-gateway Specification

## Purpose
Contrato HTTP de la pasarela de pagos externa simulada: operaciones de captura y devolución idempotentes por clave `Idempotency-Key` y selección del resultado por importe.

## Requirements

### Requirement: Captura HTTP idempotente
La pasarela SHALL exponer una operación de captura que recibe el importe y la moneda y la clave de idempotencia `capture-{sagaId}` en la cabecera Idempotency-Key. Ante una clave repetida con la misma operación e importe, SHALL devolver el resultado original sin registrar un segundo cargo.

#### Scenario: Captura aprobada responde 200
- **WHEN** se captura un importe distinto de los especiales con la clave `capture-{sagaId}`
- **THEN** la pasarela responde 200 y registra un único cargo para esa clave

#### Scenario: Captura rechazada responde 400
- **WHEN** se captura el importe de rechazo con la clave `capture-{sagaId}`
- **THEN** la pasarela responde 400 indicando tarjeta rechazada y no registra cargo

### Requirement: Devolución HTTP idempotente
La pasarela SHALL exponer una operación de devolución que recibe la clave `refund-{sagaId}` en la cabecera Idempotency-Key. Ante una clave repetida, SHALL devolver el resultado original sin registrar una segunda devolución.

#### Scenario: Devolución aceptada responde 200
- **WHEN** se devuelve un cargo existente con la clave `refund-{sagaId}`
- **THEN** la pasarela responde 200 y registra una única devolución para esa clave

### Requirement: Selección del resultado por importe
La pasarela SHALL seleccionar el resultado de la captura por importe, por igualdad numérica y no por escala decimal: 10.00 aprobado, 20.00 rechazado, 30.00 no procesada sin cargo y 40.00 cobro sin respuesta. Los demás importes SHALL aprobarse.

#### Scenario: Los cuatro importes seleccionan sus resultados
- **WHEN** se capturan 10.00, 20.00, 30.00, 40.00 y un importe distinto
- **THEN** se obtienen 200, 400, 503, sin respuesta HTTP y 200 respectivamente

#### Scenario: La captura no procesada responde 503 sin cargo
- **WHEN** se captura el importe 30.00 con la clave `capture-{sagaId}`
- **THEN** la pasarela responde 503 indicando no procesada y no registra cargo

#### Scenario: El cobro sin respuesta registra el cargo
- **WHEN** se captura el importe 40.00 y la pasarela cobra sin devolver respuesta HTTP
- **THEN** queda registrado un cargo para esa clave y no hay respuesta de captura
