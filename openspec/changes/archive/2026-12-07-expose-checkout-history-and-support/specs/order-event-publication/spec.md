# Spec Delta

## MODIFIED Requirements

### Requirement: Orden por pedido

El publicador SHALL conservar el orden de versiones de transición del pedido y el orden durable entre registros de igual versión observada. SHALL no publicar un registro posterior mientras uno anterior del mismo pedido siga pendiente. Pendiente SHALL significar mensaje de integración existente y publicación no confirmada. La clave SHALL seguir siendo orderId. SHALL no reutilizar la versión de SAGA como versión del pedido.

#### Scenario: Eventos del mismo pedido en la misma partición y en orden
- **WHEN** un pedido produce varios eventos en versiones consecutivas y el publicador los publica
- **THEN** todos terminan en la misma partición, ordenados por versión del pedido

#### Scenario: Una versión posterior no adelanta a una anterior pendiente
- **WHEN** quedan pendientes dos versiones del mismo pedido y el publicador reclama trabajo
- **THEN** no se publica la versión posterior antes de que la anterior quede publicada

#### Scenario: Pasos con igual versión no se adelantan entre publicadores
- **GIVEN** dos pasos con igual versión observada de pedido y otro evento posterior del mismo pedido
- **WHEN** dos publicadores compiten y el primero mantiene reclamado el paso anterior
- **THEN** el segundo no publica ninguno de los posteriores de ese pedido, aunque pueda publicar otro pedido
- **AND** los tres se entregan en orden durable, sin cambiar pedido ni stock

## ADDED Requirements

### Requirement: Progreso publicable sin transición ficticia del pedido

Los pasos aceptados SHALL publicarse como OrderCheckoutProgressed desde el historial durable en la transacción del avance. La identidad y fecha SHALL fijarse una vez y conservarse en reenvíos. Registrar un paso SHALL no incrementar la versión del pedido. Un fallo de registro SHALL revertir el avance completo y dejarlo repetible.

#### Scenario: Paso confirmado se publica con identidad estable
- **WHEN** se registra un avance y el envío se confirma pero su marcado falla
- **THEN** el siguiente intento puede reenviar el mismo eventId, fecha y contenido, con orderId como clave
- **AND** no crea otro avance de SAGA ni cambia la versión del pedido o el stock

#### Scenario: Fallo de historia revierte avance y comandos
- **WHEN** falla el registro de uno de los pasos de una operación antes del commit
- **THEN** no queda ninguno de sus pasos, avances ni comandos confirmados
- **AND** pedido, historial previo y stock conservan el estado anterior y el reintento puede confirmar una sola operación completa
