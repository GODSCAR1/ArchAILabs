# Spec Delta

## ADDED Requirements

### Requirement: Devolución con fallo de pasarela sin reintento en el consumidor

Un fallo pasajero de la pasarela al devolver (circuito abierto, límite de concurrencia lleno, timeout o 5xx) SHALL confirmar el comando sin emitir respuesta de anulación ni reintentarlo en el consumidor. El pago SHALL quedar en REFUNDING y el coordinador SHALL reenviar RefundPayment al vencer el plazo de devolución, retomando la llamada con la misma clave `refund-{sagaId}`. El fallo SHALL no ir al canal de fallos ni bloquear el consumo de otros comandos.

#### Scenario: Devolución fallida queda en REFUNDING sin responder
- **WHEN** la devolución falla por circuito abierto, límite de concurrencia lleno, timeout o 5xx
- **THEN** el comando se confirma sin emitir respuesta de anulación y el pago queda en REFUNDING
- **AND** no va al canal de fallos ni se reintenta en el consumidor

#### Scenario: Devolución reenviada retoma la llamada con la misma clave
- **WHEN** el pago está en REFUNDING y se reenvía RefundPayment para la misma saga
- **THEN** retoma la llamada de devolución con la clave `refund-{sagaId}`
- **AND** queda una sola devolución registrada en la pasarela

#### Scenario: Devolución fallida no bloquea el siguiente cobro
- **GIVEN** el circuito de la pasarela está abierto
- **WHEN** una devolución falla y a continuación llega un CapturePayment de otra saga
- **THEN** la captura se procesa respondiendo PaymentUnavailable en menos de un segundo, sin esperar a la devolución
- **AND** el pedido y el stock permanecen sin cambios

### Requirement: Devolución absorbida deja rastro y rechazo 4xx no se absorbe

Al absorber un fallo pasajero, Payments SHALL registrar un WARN con el `sagaId` y la causa, sin cuerpo remoto ni datos personales. Un rechazo 4xx de la pasarela al devolver NO SHALL absorberse: SHALL seguir la política de fallos inesperados del consumidor.

#### Scenario: Devolución absorbida registra el aviso
- **WHEN** la devolución se absorbe y el pago queda en REFUNDING
- **THEN** se registra un WARN con el `sagaId` y la causa del fallo

#### Scenario: Devolución rechazada con 4xx no se absorbe
- **WHEN** la pasarela rechaza la devolución con un 4xx
- **THEN** el fallo no se trata como pasajero y sigue la política de inesperados del consumidor
- **AND** el pago queda en REFUNDING esperando el reenvío del coordinador

## REMOVED Requirements

### Requirement: Devolución con fallo de pasarela reintentable

**Reason**: El reintento indefinido en el consumidor bloquea el único hilo de consumo y retrasa cobros que deberían fallar rápido; la SAGA ya reintenta la devolución de forma acotada por `refund-timeout`.

**Migration**: Reemplazado por «Devolución con fallo de pasarela sin reintento en el consumidor».
