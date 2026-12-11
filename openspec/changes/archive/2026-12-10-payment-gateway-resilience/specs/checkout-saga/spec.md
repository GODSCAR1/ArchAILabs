# Spec Delta

## ADDED Requirements

### Requirement: Pago no cobrado por pasarela no disponible o capacidad excedida

Una respuesta de pago no cobrado por pasarela no disponible o por capacidad excedida, recibida en CAPTURING_PAYMENT, SHALL iniciar RELEASING_STOCK conservando su motivo, sin solicitar devolución. SHALL solicitar liberar la reserva inmediatamente y esperar su confirmación antes de rechazar el pedido.

#### Scenario: Pasarela no disponible libera stock sin devolución
- **WHEN** la SAGA recibe una respuesta de pago no cobrado por pasarela no disponible en CAPTURING_PAYMENT
- **THEN** pasa a RELEASING_STOCK con motivo de pasarela no disponible y no solicita devolución
- **AND** no se llama a la pasarela para devolver

#### Scenario: Capacidad excedida libera stock sin devolución
- **WHEN** la SAGA recibe una respuesta de pago no cobrado por capacidad excedida en CAPTURING_PAYMENT
- **THEN** pasa a RELEASING_STOCK con motivo de capacidad excedida y no solicita devolución
- **AND** no se llama a la pasarela para devolver

### Requirement: Motivos de indisponibilidad en el vocabulario de fallo

El vocabulario de motivos de fallo de la compra SHALL incluir pasarela no disponible y capacidad excedida, distintos del rechazo por tarjeta y del timeout. Un fallo por indisponibilidad SHALL rechazar el pedido conservando su motivo, sin tratarse como rechazo por tarjeta.

#### Scenario: Indisponibilidad no se confunde con rechazo por tarjeta
- **WHEN** el checkout falla por pasarela no disponible o capacidad excedida
- **THEN** el rechazo conserva el motivo de indisponibilidad, distinto del rechazo por tarjeta
- **AND** el pedido y el stock permanecen sin cambios hasta la confirmación de la liberación

### Requirement: Respuesta de indisponibilidad tardía se ignora

Una respuesta de pago no cobrado por pasarela no disponible o capacidad excedida recibida fuera de CAPTURING_PAYMENT SHALL ignorarse, en particular cuando la SAGA ya inició la devolución por timeout.

#### Scenario: Indisponibilidad tardía tras el timeout se ignora
- **WHEN** la SAGA ya está devolviendo por timeout y recibe una respuesta de pago no cobrado por indisponibilidad
- **THEN** la respuesta se ignora sin cambiar estado, motivo ni comandos
- **AND** no se solicita una liberación ni se duplica una devolución
