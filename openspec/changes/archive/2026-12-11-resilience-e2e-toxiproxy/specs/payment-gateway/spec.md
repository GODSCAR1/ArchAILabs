# Spec Delta

## ADDED Requirements

### Requirement: Resiliencia de extremo a extremo ante fallos de red reales

Ante un fallo de red real inyectado entre el servicio de pagos y la pasarela simulada (latencia o corte), la cadena de resiliencia del cobro SHALL sostener sus garantías de extremo a extremo: rendirse dentro del presupuesto de tiempo, fallar rápido sin cargo cuando el circuito se abre, y recuperarse sin reiniciar el proceso.

#### Scenario: La pasarela lenta se rinde dentro del presupuesto

- **WHEN** se introduce una latencia de red de 30 s entre el servicio de pagos y la pasarela
- **THEN** cada cobro se rinde dentro del presupuesto de tiempo, muy por debajo de los 30 s del plazo del cobro
- **AND** la consulta de un pedido sigue respondiendo 200 durante el fallo
- **AND** ninguna conexión del servicio de pagos queda retenida en transacción

#### Scenario: La pasarela caída abre el circuito y falla rápido sin cargo

- **WHEN** se corta la red entre el servicio de pagos y la pasarela y se crean checkouts
- **THEN** el circuito se abre y los checkouts siguientes terminan fallidos con motivo de pasarela no disponible en pocos segundos
- **AND** no se registra ningún cargo para esos checkouts
- **AND** el pedido queda rechazado y el stock queda liberado, sin devolución

#### Scenario: Recuperación tras restablecer la red

- **WHEN** se restablece la red y transcurre el plazo de espera en estado abierto
- **THEN** una nueva captura vuelve a ser correcta sin reiniciar el proceso
