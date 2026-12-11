# Spec Delta

## ADDED Requirements

### Requirement: Transición del circuito registrada en el log

Payments SHALL registrar en el log, a nivel INFO, cada transición de estado del circuito `paymentGateway` con el formato exacto `circuit-breaker paymentGateway state <DESDE> -> <HACIA>`.

#### Scenario: El circuito registra sus transiciones de estado
- **WHEN** el circuito `paymentGateway` transita de estado, por ejemplo de CLOSED a OPEN
- **THEN** se registra una línea INFO con el texto exacto `circuit-breaker paymentGateway state CLOSED -> OPEN`
