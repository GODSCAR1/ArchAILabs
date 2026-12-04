# Spec Delta

## MODIFIED Requirements

### Requirement: Fallos permanentes y transitorios

El sistema SHALL enviar al topic de fallos, sin reintentos, los mensajes con JSON inválido, versión distinta de 1 o cancelación con estado previo no soportado, sin bloquear la partición. Los fallos transitorios SHALL reintentarse sin límite con espera exponencial de hasta 30 segundos entre intentos, sin enviar el evento al topic de fallos. La partición SHALL conservar pendiente el evento hasta poder proyectarlo.

#### Scenario: JSON inválido va al topic de fallos sin reintentos
- **WHEN** llega un mensaje con JSON inválido
- **THEN** va al topic de fallos sin reintentos
- **AND** la vista queda sin cambios y los mensajes posteriores se siguen consumiendo
- **AND** el rechazo no modifica pedido ni stock

#### Scenario: Versión de contrato distinta de 1 va al topic de fallos sin reintentos
- **WHEN** llega un evento con versión 99
- **THEN** va al topic de fallos sin reintentos
- **AND** la vista queda sin cambios
- **AND** el rechazo no modifica pedido ni stock

#### Scenario: Fallo transitorio se reintenta y aplica una sola vez
- **WHEN** el almacenamiento falla en el primer intento y se recupera
- **THEN** el evento se aplica una sola vez tras el reintento
- **AND** el evento no va al topic de fallos

#### Scenario: Mongo caído no manda eventos de pedidos al topic de fallos y al volver se proyectan
- **GIVEN** un evento válido de pedido pendiente de proyectar
- **WHEN** el almacenamiento permanece indisponible durante más de tres intentos de procesamiento
- **THEN** el evento sigue pendiente y se reintenta sin enviarlo al topic de fallos
- **AND** no se avanza a los mensajes posteriores de su partición
- **AND** mientras falla el almacenamiento la vista queda sin cambios, sin modificar pedido ni stock
- **WHEN** el almacenamiento vuelve a estar disponible
- **THEN** el evento se proyecta una sola vez y se reanuda el consumo de su partición
- **AND** el evento tampoco aparece en el topic de fallos tras la recuperación
