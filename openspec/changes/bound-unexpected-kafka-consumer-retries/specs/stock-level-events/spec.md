# Spec Delta

## MODIFIED Requirements

### Requirement: Errores de stock aislados por topic

Los mensajes de stock ilegibles, con contrato no soportado o campos inválidos SHALL ir sin reintentos a `inventory.stock-levels-dlt`. SHALL conservarse también como no reintentables los fallos fatales técnicos de conversión, resolución de argumentos, enlace de métodos e incompatibilidad de tipos. Los fallos de infraestructura reconocidos SHALL reintentarse sin límite con espera exponencial inicial de 500 ms, factor 2 y máximo 30 segundos, nunca ir al DLT y conservar pendiente el evento en su partición. Catálogo SHALL declarar este DLT con seis particiones y conservar origen, clave y contenido recuperable. Los errores de Pedidos SHALL seguir en `ordering.order-events-dlt`. La clasificación SHALL recorrer toda la cadena causal: un fallo no reintentable prevalece sobre infraestructura; sin ninguno de ellos, el fallo SHALL ser inesperado.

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

## ADDED Requirements

### Requirement: Fallos inesperados de disponibilidad con presupuesto acotado

El consumidor SHALL permitir tres reintentos de fallos inesperados por registro, adicionales al intento inicial, con esperas de 100, 200 y 400 ms; al agotarlos SHALL enviar el evento al DLT de stock y continuar su partición. El presupuesto SHALL ser independiente del consumidor de ventas, SHALL acumularse aunque cambie el tipo de fallo y SHALL no consumirse ni reiniciarse durante fallos de infraestructura.

#### Scenario: Fallo inesperado de stock va al DLT tras tres reintentos y continúa la partición
- **GIVEN** un evento válido de disponibilidad que falla inesperadamente antes de escribir, seguido de otro válido en la misma partición
- **WHEN** el primero falla en el intento inicial y en sus tres reintentos
- **THEN** llega a `inventory.stock-levels-dlt` tras las esperas de 100, 200 y 400 ms, conservando origen, clave y contenido recuperable
- **AND** el siguiente evento se proyecta después de confirmar esa entrega
- **AND** el evento fallido no cambia disponibilidad, versión proyectada, pedido ni stock de Inventario

### Requirement: Entrega confirmada al DLT de stock

El consumidor SHALL conservar pendiente cualquier veneno o inesperada agotada mientras el DLT de stock no confirme su recepción. SHALL reintentar la entrega sin límite, sin confirmar el offset ni avanzar a mensajes posteriores de su partición y sin reiniciar el presupuesto agotado de inesperadas.

#### Scenario: DLT de stock indisponible conserva el evento y bloquea el avance
- **GIVEN** un veneno o un evento con reintentos inesperados agotados y otro válido detrás en la misma partición
- **WHEN** el DLT de stock no confirma la entrega
- **THEN** el offset no avanza y el evento posterior no se proyecta
- **AND** se sigue intentando conservar el evento en el DLT sin modificar pedido ni stock de Inventario
- **WHEN** el DLT vuelve a confirmar
- **THEN** conserva el evento con su origen, clave y contenido recuperable y el consumidor procesa el siguiente
