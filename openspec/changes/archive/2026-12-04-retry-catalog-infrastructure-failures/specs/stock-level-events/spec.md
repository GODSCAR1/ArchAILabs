# Spec Delta

## REMOVED Requirements

### Requirement: Errores aislados por topic
**Reason:** Un fallo transitorio ya no agota sus reintentos hacia el DLT; el escenario "Agotamiento de reintentos de stock" deja de ser cierto.
**Migration:** Sustituido por "Errores de stock aislados por topic": el veneno sigue yendo al DLT sin reintentos y un fallo de infraestructura se reintenta sin límite, nunca al DLT.

## ADDED Requirements

### Requirement: Errores de stock aislados por topic

Los mensajes de stock ilegibles, con contrato no soportado o campos inválidos SHALL ir sin reintentos a `inventory.stock-levels-dlt`. Los fallos transitorios SHALL reintentarse sin límite, con espera exponencial de hasta 30 segundos, nunca ir al DLT y conservar pendiente el evento en su partición. Catálogo SHALL declarar este DLT con seis particiones y conservar origen, clave y contenido recuperable. Los errores de Pedidos SHALL seguir en `ordering.order-events-dlt`.

#### Scenario: JSON inválido de stock no bloquea el siguiente mensaje
- **WHEN** un mensaje ilegible precede a uno válido en la misma partición
- **THEN** el ilegible llega al DLT de stock conservando sus bytes y el válido se proyecta; el rechazo no cambia pedido, stock ni disponibilidad

#### Scenario: Mongo caído no manda eventos de stock al topic de fallos y al volver se proyectan
- **GIVEN** un producto existente y un evento válido de disponibilidad con versión más reciente
- **WHEN** el almacenamiento permanece indisponible durante más de tres intentos de procesamiento
- **THEN** el evento sigue pendiente y se reintenta sin enviarlo al topic de fallos
- **AND** no se avanza a los mensajes posteriores de su partición
- **AND** disponibilidad y versión proyectadas quedan sin cambios, sin modificar pedido ni stock de Inventario
- **WHEN** el almacenamiento vuelve a estar disponible
- **THEN** se proyectan conjuntamente el saldo y la versión del evento y se reanuda el consumo de su partición
- **AND** un duplicado no vuelve a aplicar el cambio
- **AND** el evento tampoco aparece en el topic de fallos tras la recuperación
