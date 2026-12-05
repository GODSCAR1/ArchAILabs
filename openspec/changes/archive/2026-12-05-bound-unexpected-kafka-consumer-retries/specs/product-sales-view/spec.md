# Spec Delta

## MODIFIED Requirements

### Requirement: Fallos permanentes y transitorios

El sistema SHALL enviar al topic de fallos, sin reintentos, los mensajes con JSON inválido, versión distinta de 1 o cancelación con estado previo no soportado, sin bloquear la partición tras confirmar su entrega. SHALL conservar como no reintentables los fallos fatales técnicos de conversión, resolución de argumentos, enlace de métodos e incompatibilidad de tipos. Los fallos de infraestructura reconocidos SHALL reintentarse sin límite con espera exponencial inicial de 500 ms, factor 2 y máximo 30 segundos entre intentos, sin enviar el evento al topic de fallos. La partición SHALL conservar pendiente el evento hasta poder proyectarlo. La clasificación SHALL recorrer toda la cadena causal: un fallo no reintentable prevalece sobre infraestructura; sin ninguno de ellos, el fallo SHALL ser inesperado.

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

#### Scenario: Mongo caído no manda pedidos al topic de fallos y al volver se proyectan
- **GIVEN** un evento válido de pedido pendiente de proyectar
- **WHEN** el almacenamiento permanece indisponible durante más de tres intentos de procesamiento
- **THEN** el evento sigue pendiente y se reintenta sin enviarlo al topic de fallos
- **AND** no se avanza a los mensajes posteriores de su partición
- **AND** mientras falla el almacenamiento la vista queda sin cambios, sin modificar pedido ni stock
- **WHEN** el almacenamiento vuelve a estar disponible
- **THEN** el evento se proyecta una sola vez y se reanuda el consumo de su partición
- **AND** el evento tampoco aparece en el topic de fallos tras la recuperación

## ADDED Requirements

### Requirement: Fallos inesperados de ventas con presupuesto acotado

El consumidor SHALL permitir tres reintentos de fallos inesperados por registro, adicionales al intento inicial, con esperas de 100, 200 y 400 ms; al agotarlos SHALL enviar el evento al DLT y continuar su partición. El presupuesto SHALL ser independiente por consumidor, SHALL acumularse aunque cambie el tipo de fallo y SHALL no consumirse ni reiniciarse durante fallos de infraestructura.

#### Scenario: Fallo inesperado de ventas va al DLT tras tres reintentos y continúa la partición
- **GIVEN** un evento válido que falla inesperadamente antes de escribir, seguido de otro válido en la misma partición
- **WHEN** el primer evento falla en el intento inicial y en sus tres reintentos
- **THEN** se entrega al DLT de pedidos tras las esperas de 100, 200 y 400 ms
- **AND** el segundo evento se proyecta después de confirmar esa entrega
- **AND** el evento fallido no modifica la vista, el pedido ni el stock

#### Scenario: Cambiar de fallo inesperado de ventas no reinicia los reintentos
- **WHEN** un mismo registro alterna distintos fallos inesperados sin alcanzar una proyección correcta
- **THEN** termina en el DLT al fallar por cuarta vez, sin obtener un presupuesto nuevo por cambiar el fallo
- **AND** el tratamiento del rechazo no modifica pedido ni stock

#### Scenario: Infraestructura intercalada en ventas conserva el presupuesto de inesperadas
- **GIVEN** un registro que ya ha fallado inesperadamente dos veces
- **WHEN** sufre una indisponibilidad de infraestructura durante más de cuatro intentos y después vuelve a fallar inesperadamente
- **THEN** durante la indisponibilidad sigue pendiente, sin ir al DLT ni avanzar su partición
- **AND** al volver los fallos inesperados usa la espera pendiente de 400 ms y el siguiente fallo inesperado agota el presupuesto
- **AND** no se modifican pedido ni stock por los reintentos o el rechazo

### Requirement: Entrega confirmada al DLT de ventas

El consumidor SHALL conservar pendiente cualquier veneno o inesperada agotada mientras el DLT no confirme su recepción. SHALL reintentar la entrega sin límite, sin confirmar el offset ni avanzar a mensajes posteriores de su partición; SHALL conservar origen, clave y contenido recuperable y SHALL no reiniciar el presupuesto agotado de inesperadas.

#### Scenario: DLT de ventas indisponible conserva el evento y bloquea el avance
- **GIVEN** un veneno o un evento con reintentos inesperados agotados y otro válido detrás en la misma partición
- **WHEN** el DLT no confirma la entrega
- **THEN** el offset no avanza y el evento posterior no se proyecta
- **AND** se sigue intentando conservar el evento en el DLT sin modificar pedido ni stock
- **WHEN** el DLT vuelve a confirmar
- **THEN** conserva el evento con su origen, clave y contenido recuperable y el consumidor procesa el siguiente
