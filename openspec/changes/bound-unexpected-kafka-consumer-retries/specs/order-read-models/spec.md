# Spec Delta

## MODIFIED Requirements

### Requirement: Consumo recuperable por vista

Cada vista SHALL consumir los eventos de su grupo de consumidores del topic desde el principio, sin progreso durable propio: el offset confirmado del grupo es su único progreso. Un mensaje no deserializable o rechazado SHALL ir al topic de fallos sin reintentos ni bloquear la partición tras confirmar su entrega. SHALL conservarse como no reintentables los fallos fatales técnicos de conversión, resolución de argumentos, enlace de métodos e incompatibilidad de tipos. Los fallos de infraestructura reconocidos SHALL reintentarse sin límite, con espera inicial de 500 ms, factor 2 y máximo 30 segundos, nunca al DLT. La clasificación SHALL recorrer toda la cadena causal, dando prioridad a los no reintentables y después a infraestructura; los demás SHALL ser inesperados. La entrega al menos una vez SHALL ser absorbida por la idempotencia de la proyección, de modo que repetir un evento ya aplicado SHALL no duplicar su efecto. La proyección SHALL no borrar el historial de origen.

#### Scenario: Payload corrupto no bloquea el siguiente evento
- **WHEN** el grupo encuentra un evento ilegible seguido de otro válido
- **THEN** el evento ilegible va al topic de fallos sin reintentos
- **AND** el siguiente evento se proyecta y pedido y stock no cambian

#### Scenario: Fallo después de escribir permite reintento
- **WHEN** una vista se escribe correctamente pero no se confirma el offset de su grupo
- **THEN** el siguiente intento repite el evento sin duplicar historial y confirma el offset solo tras completar su aplicación

#### Scenario: Consumidores concurrentes no comparten un progreso
- **WHEN** dos grupos de proyección distintos consumen a la vez el mismo topic
- **THEN** cada grupo confirma sus propios offsets y avanza independientemente, sin compartir progreso con el otro

#### Scenario: Mongo caído no manda eventos al topic de fallos y al volver se proyectan
- **GIVEN** un evento válido para la vista de resumen o de detalle y otro posterior en su misma partición
- **WHEN** el almacenamiento permanece indisponible durante más de cuatro intentos de procesamiento de esa vista
- **THEN** su grupo conserva pendiente el primer evento, sin enviarlo al DLT ni confirmar su offset ni proyectar el siguiente
- **AND** la indisponibilidad no modifica pedido ni stock
- **WHEN** se recupera el almacenamiento
- **THEN** ambos eventos se proyectan sin duplicar efectos y ninguno aparece en el DLT

#### Scenario: Si el topic de fallos no acepta el mensaje, el offset no avanza y se reprocesa
- **GIVEN** un evento no reintentable o una inesperada agotada seguida de otro evento válido en la misma partición
- **WHEN** el topic de fallos no confirma la publicación
- **THEN** el grupo no confirma el offset ni procesa el siguiente evento y sigue intentando conservar el primero
- **AND** el fallo de entrega no modifica pedido ni stock
- **WHEN** el topic de fallos vuelve a confirmar
- **THEN** conserva origen, clave y contenido recuperable del evento y el grupo continúa con el siguiente

## ADDED Requirements

### Requirement: Fallos inesperados de vistas con presupuesto independiente

Cada grupo de resumen y detalle SHALL permitir tres reintentos inesperados por registro, adicionales al intento inicial, con esperas de 100, 200 y 400 ms, y después entregar al DLT antes de continuar. El presupuesto SHALL acumularse aunque cambie el tipo de fallo, SHALL no consumirse ni reiniciarse durante fallos de infraestructura y SHALL no compartirse entre grupos ni reiniciarse si falla el DLT.

#### Scenario: Fallo inesperado de resumen va al DLT tras tres reintentos y continúa la partición
- **GIVEN** un evento válido que falla inesperadamente en resumen antes de escribir y otro válido detrás en la misma partición
- **WHEN** resumen falla en el intento inicial y en los tres reintentos
- **THEN** su grupo entrega el primero al DLT tras las esperas de 100, 200 y 400 ms y después proyecta el siguiente
- **AND** el evento fallido no escribe su resumen ni modifica pedido ni stock
- **AND** detalle y ventas diarias conservan sus offsets y su procesamiento independientes

#### Scenario: Fallo inesperado de detalle va al DLT tras tres reintentos y continúa la partición
- **GIVEN** un evento válido que falla inesperadamente en detalle antes de escribir y otro válido detrás en la misma partición
- **WHEN** detalle falla en el intento inicial y en los tres reintentos
- **THEN** su grupo entrega el primero al DLT tras las esperas de 100, 200 y 400 ms y después proyecta el siguiente
- **AND** el evento fallido no escribe su detalle ni modifica pedido ni stock
- **AND** resumen y ventas diarias conservan sus offsets y su procesamiento independientes

#### Scenario: Los grupos no comparten el presupuesto de un mismo registro
- **WHEN** resumen y detalle encuentran fallos inesperados al procesar el mismo registro de origen
- **THEN** cada grupo dispone de sus tres reintentos y agota únicamente su propio presupuesto
- **AND** las entregas al DLT permiten identificar el grupo de origen y no modifican pedido ni stock
