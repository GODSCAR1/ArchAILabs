# Spec Delta

## ADDED Requirements

### Requirement: Llamada a la pasarela fuera de la transacción

La captura y la devolución SHALL llamar a la pasarela fuera de cualquier transacción de base de datos: primero se fija el pago en captura en curso, después se llama a la pasarela sin retener conexión, y por último se guardan el resultado y la respuesta pendiente. Una pasarela lenta SHALL no retener una conexión en transacción.

#### Scenario: La pasarela lenta no retiene la conexión
- **WHEN** la pasarela tarda en responder a una captura
- **THEN** la conexión de base de datos no queda retenida en transacción durante la espera
- **AND** el pago queda marcado en captura en curso antes de llamar a la pasarela

### Requirement: Captura en curso recuperable sin doble cobro

Si el proceso cae entre fijar la captura en curso y guardar el resultado, un reenvío del comando SHALL retomar la llamada con la misma clave `capture-{sagaId}` y no cobrar dos veces. Un 200 posterior con la misma clave SHALL ser definitivo.

#### Scenario: Reenvío del comando no cobra dos veces
- **WHEN** el proceso cae después de fijar la captura en curso y se reenvía el comando
- **THEN** la captura retoma la llamada con la misma clave y queda un único cargo
- **AND** no se duplica el movimiento monetario ni la respuesta

### Requirement: Respuesta de pasarela no disponible o capacidad excedida

Cuando la captura no se cobra por pasarela no disponible o por capacidad excedida, Pagos SHALL conservar el resultado durable y responder con una respuesta de indisponibilidad que lleva el motivo, sin cobrar. El participante SHALL no modificar el pedido ni el stock.

#### Scenario: Pasarela no disponible responde sin cobrar
- **WHEN** la captura falla por pasarela no disponible
- **THEN** se responde con motivo de pasarela no disponible y queda registrado que no se cobró
- **AND** el pedido y el stock permanecen sin cambios

#### Scenario: Capacidad excedida responde sin cobrar
- **WHEN** la captura falla por capacidad excedida
- **THEN** se responde con motivo de capacidad excedida y queda registrado que no se cobró
- **AND** el pedido y el stock permanecen sin cambios

### Requirement: Indisponibilidad repetida conserva su respuesta

Una captura por indisponibilidad repetida SHALL responder igualmente con su motivo durable sin nueva llamada a la pasarela, del mismo modo que una captura aprobada o rechazada repetida.

#### Scenario: Captura indisponible duplicada conserva el motivo
- **WHEN** se repite una captura previamente respondida por pasarela no disponible
- **THEN** se responde con el mismo motivo sin nueva llamada a la pasarela ni movimiento monetario
- **AND** el pedido y el stock permanecen sin cambios

### Requirement: Devolución con fallo de pasarela reintentable

Un fallo de la pasarela al devolver (circuito abierto, límite de concurrencia lleno o timeout) SHALL relanzarse como fallo de infraestructura, reintentado por la política del consumidor, y SHALL no ir al canal de fallos ni emitir una respuesta de anulación hasta que la pasarela confirme.

#### Scenario: Devolución fallida se reintenta como infraestructura
- **WHEN** la devolución falla por circuito abierto, límite de concurrencia lleno o timeout
- **THEN** el fallo se relanza como infraestructura y se reintenta sin agotamiento
- **AND** no va al canal de fallos ni se emite una respuesta de anulación prematura

### Requirement: Anulación de un pago no cobrado por indisponibilidad

RefundPayment sobre un pago no cobrado por pasarela no disponible o capacidad excedida SHALL responder sin llamar a la pasarela, conservando que no hubo cobro.

#### Scenario: Anulación de un pago no disponible no llama a la pasarela
- **WHEN** llega una anulación para un pago no cobrado por pasarela no disponible
- **THEN** se responde sin llamar a la pasarela ni producir movimiento monetario
- **AND** el pedido y el stock permanecen sin cambios
