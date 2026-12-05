# Spec Delta

## MODIFIED Requirements

### Requirement: Recuperación y progreso independiente

La proyección SHALL tener progreso independiente por el offset de su grupo de consumidores, con pausa y reanudación del consumo. Un fallo reconocido de infraestructura de almacenamiento o broker SHALL impedir confirmar el offset, SHALL reintentarse sin límite con espera inicial de 500 ms, factor 2 y máximo 30 segundos, y SHALL no clasificarse como evento inválido ni enviarse al DLT. Los mensajes ilegibles, rechazos explícitos y fallos fatales técnicos de conversión, resolución de argumentos, enlace de métodos e incompatibilidad de tipos SHALL ir al DLT sin reintentos. La clasificación SHALL recorrer toda la cadena causal, dando prioridad a esos no reintentables y después a infraestructura; los demás SHALL ser inesperados. El reintento SHALL reparar escrituras parciales sin duplicar ventas. La reconstrucción SHALL reproducir el topic y la pasada legada y reproducir también las incidencias.

#### Scenario: Reintento repara una escritura parcial
- **GIVEN** una confirmación de 19.95 cuya contribución quedó guardada pero cuyo total diario no pudo actualizarse
- **WHEN** se reintenta tras recuperar el almacenamiento
- **THEN** el día termina con una venta de 19.95 y solo entonces se confirma el offset

#### Scenario: Fallo de progreso repite sin duplicar
- **GIVEN** una venta ya proyectada cuyo offset no pudo confirmarse
- **WHEN** vuelve a procesarse la confirmación
- **THEN** conserva un único pedido y su importe, y confirma el offset al recuperarse

#### Scenario: Fallo al registrar incidencia impide avanzar
- **WHEN** una confirmación sin importe no puede enviarse al topic de fallos por fallo de almacenamiento
- **THEN** no se confirma el offset ni modifica ventas, pedido o stock
- **AND** al recuperarse la envía una sola vez y continúa

#### Scenario: Dos consumidores coordinados conservan todas las ventas
- **WHEN** dos instancias intentan procesar simultáneamente el mismo topic con dos confirmaciones del mismo día
- **THEN** el resultado contiene ambos pedidos una sola vez y la suma exacta de sus importes

#### Scenario: Pausa y reconstrucción conservan el resultado
- **GIVEN** un historial con confirmaciones válidas, duplicadas, sin importe y eventos fuera de orden
- **WHEN** se pausa y drena la proyección, se reconstruye desde el topic con la pasada legada y se reanuda
- **THEN** durante la pausa no avanza y al finalizar reproduce los mismos totales e incidencias
- **AND** conserva el historial, el progreso de otras vistas, los pedidos y el stock

#### Scenario: Mongo caído no manda eventos al topic de fallos y al volver se proyectan
- **GIVEN** dos confirmaciones válidas del mismo día en la misma partición
- **WHEN** el almacenamiento de ventas diarias permanece indisponible durante más de cuatro intentos
- **THEN** no se confirma el offset ni se envía la confirmación al DLT ni se procesa la siguiente de esa partición
- **AND** la indisponibilidad no modifica pedido ni stock
- **WHEN** el almacenamiento se recupera
- **THEN** ambas ventas se contabilizan exactamente una vez y ninguna confirmación aparece en el DLT

## ADDED Requirements

### Requirement: Fallos inesperados de ventas diarias con presupuesto acotado

Ventas diarias SHALL permitir tres reintentos inesperados por registro, adicionales al intento inicial, con esperas de 100, 200 y 400 ms; después SHALL entregar al DLT antes de continuar. Su presupuesto SHALL ser independiente de las demás vistas, SHALL acumularse aunque cambie el tipo de fallo y SHALL no consumirse ni reiniciarse durante fallos de infraestructura ni reiniciarse si falla la entrega al DLT.

#### Scenario: Fallo inesperado de ventas diarias va al DLT tras tres reintentos y continúa la partición
- **GIVEN** una confirmación válida que falla inesperadamente antes de escribir y otra válida detrás en la misma partición
- **WHEN** la primera falla en el intento inicial y en los tres reintentos
- **THEN** se entrega al DLT tras las esperas de 100, 200 y 400 ms y después se contabiliza la siguiente
- **AND** la primera no añade ventas y el rechazo no modifica pedido ni stock
- **AND** resumen y detalle mantienen su procesamiento independiente

### Requirement: Entrega confirmada de inesperadas de ventas diarias

Una confirmación con presupuesto inesperado agotado SHALL seguir pendiente mientras el DLT no confirme su recepción. El consumidor SHALL reintentar la entrega sin límite, conservando origen, clave y contenido recuperable, sin confirmar el offset, avanzar su partición ni reiniciar el presupuesto agotado.

#### Scenario: DLT de ventas diarias indisponible conserva la inesperada agotada
- **GIVEN** una confirmación con tres reintentos inesperados agotados y otra válida detrás en la misma partición
- **WHEN** el topic de fallos no confirma la entrega
- **THEN** no se confirma el offset ni se procesa la siguiente confirmación
- **AND** se sigue intentando conservar la primera sin modificar pedido ni stock
- **WHEN** el topic de fallos vuelve a confirmar
- **THEN** conserva la confirmación con su origen, clave y contenido recuperable y se contabiliza la siguiente
