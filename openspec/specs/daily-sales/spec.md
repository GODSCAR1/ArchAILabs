# daily-sales Specification

## Purpose
Mantener una vista interna reconstruible de ventas brutas diarias de Pedidos, con número de pedidos pagados e importe total, sin duplicar ventas durante reintentos.

## Requirements

### Requirement: Importe fijado en la confirmación durable

Las nuevas confirmaciones SHALL conservar el importe fijado del intento de pago mediante un campo opcional aditivo del evento. SHALL preservar los campos previos y la atomicidad entre confirmación y evento. Los consumidores existentes SHALL seguir aceptando confirmaciones sin importe.

#### Scenario: Confirmación conserva el importe fijado
- **GIVEN** un pedido con importe fijado de 25.30 y un precio posterior diferente
- **WHEN** se registra su pago autorizado
- **THEN** el evento durable de confirmación contiene 25.30 sin recalcular el precio y conserva todos los campos previos
- **AND** pedido y evento se confirman juntos; el stock reservado no cambia

#### Scenario: Consumidores anteriores admiten importe opcional
- **WHEN** se consumen confirmaciones con el importe nuevo y confirmaciones antiguas sin ese campo
- **THEN** las vistas de resumen y detalle y la publicación de stock conservan su comportamiento previo

### Requirement: Ventas diarias por fecha UTC del pago

La vista interna SHALL contar pedidos confirmados con importe válido y sumar exactamente sus importes fijados por día UTC del evento de confirmación, sin usar la fecha de creación ni la de procesamiento. SHALL mantener separados los días y no crear ventas para días sin confirmaciones válidas.

#### Scenario: Dos pedidos del mismo día suman sus ventas
- **WHEN** se proyectan dos pedidos distintos confirmados el mismo día con importes 10.10 y 20.20
- **THEN** ese día contiene dos pedidos pagados y un importe total exacto de 30.30

#### Scenario: Medianoche UTC separa las ventas
- **WHEN** se procesan el día 5 dos confirmaciones ocurridas el día 1 a las 23:59:59Z y el día 2 a las 00:00:00Z
- **THEN** cada venta pertenece al día UTC de su confirmación, con un pedido y su importe en cada día
- **AND** el día 5 no recibe ventas por procesarlas

### Requirement: Ventas brutas independientes de transiciones posteriores

La vista SHALL contabilizar únicamente confirmaciones de pago con importe. Creaciones, importaciones, inicios o abandonos de pago, cancelaciones y reembolsos SHALL no añadir ni restar ventas, cualquiera que sea su orden de llegada.

#### Scenario: Cancelación y reembolso no restan ventas
- **GIVEN** dos pedidos contabilizados con importes 12.00 y 18.00 el mismo día
- **WHEN** se procesa una cancelación del primero y un reembolso del segundo
- **THEN** el día conserva dos pedidos y 30.00, sin efectos adicionales sobre pedidos ni stock

#### Scenario: Eventos sin confirmación no crean ventas
- **WHEN** se procesan creación, importación de un pedido pagado, inicio y abandono de pago sin confirmación con importe
- **THEN** no se crean ventas ni se modifican pedidos o stock

### Requirement: Idempotencia y tolerancia al desorden

Cada pedido confirmado SHALL aportar una sola venta. La reproducción de eventos y su llegada fuera de orden SHALL converger al mismo resultado que el procesamiento único en orden, incluyendo una confirmación anterior a la creación o posterior a su reembolso.

#### Scenario: Confirmación duplicada cuenta una sola venta
- **WHEN** se procesa dos veces la misma confirmación de 19.95
- **THEN** su día conserva un pedido pagado y 19.95

#### Scenario: Confirmación y eventos antiguos llegan fuera de orden
- **WHEN** llega la confirmación de versión 3 antes del inicio de pago de versión 2 y la creación de versión 1
- **THEN** el día del pago contiene exactamente una venta por el importe confirmado

#### Scenario: Reembolso llega antes de la confirmación
- **WHEN** llega el reembolso de versión 4 y después la confirmación de versión 3 con importe 19.95
- **THEN** la vista contabiliza una venta bruta de 19.95 en el día de la confirmación

### Requirement: Confirmaciones incompletas con diagnóstico seguro

Las confirmaciones sin importe SHALL omitirse del cómputo y, consumidas desde el topic, SHALL ir al topic de fallos sin reintentos; en la pasada legada SHALL registrarse en el log y contarse al final de la pasada. El diagnóstico SHALL contener solo identificadores técnicos, código saneado y fecha. SHALL permitir continuar sin inventar importes ni consultar datos operativos del pedido. Un importe presente inválido SHALL rechazarse de forma equivalente.

#### Scenario: Confirmación histórica sin importe registra incidencia
- **WHEN** se consume una confirmación sin importe o con importe nulo, incluso repetida
- **THEN** no suma pedidos ni importe y el evento va al topic de fallos sin reintentos (o queda registrado una sola vez en el log de la pasada legada)
- **AND** permite procesar la siguiente confirmación válida sin consultar datos operativos ni alterar pedido o stock

#### Scenario: Importe inválido no altera ventas
- **WHEN** se consume una confirmación cuyo importe es negativo o no es un número decimal válido
- **THEN** el evento va al topic de fallos sin reintentos (o queda registrado en el log de la pasada legada) sin contenido del evento, no altera ventas, pedido ni stock y continúa con eventos posteriores

### Requirement: Recuperación y progreso independiente
La proyección SHALL avanzar con el offset de su propio grupo y SHALL clasificar sus fallos con la tabla común de `docs/events.md` (Clasificación): lo no reintentable va al DLT sin reintentos; la infraestructura se reintenta sin límite (500 ms, ×2, máx. 30 s), sin confirmar el offset ni ir al DLT; el resto es inesperado. El reintento SHALL reparar escrituras parciales sin duplicar ventas. La reconstrucción SHALL reproducir el topic, la pasada legada y las incidencias.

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

### Requirement: Fuentes disjuntas de proyección

La pasada de reconstrucción legada SHALL procesar únicamente los eventos del historial que no fueron publicados en el topic, y el consumidor SHALL procesar únicamente lo que llega por el topic. Un mismo pedido con eventos en ambas fuentes SHALL converger al mismo resultado que si se hubieran procesado en orden, sin duplicar ni perder eventos.

#### Scenario: Un pedido con eventos en ambas fuentes no duplica sus ventas
- **GIVEN** un pedido con un evento anterior a la publicación (fuera del topic) y una confirmación posterior (en el topic)
- **WHEN** se ejecuta la pasada legada y se consume el topic
- **THEN** la vista diaria contabiliza exactamente una venta por ese pedido con su importe
- **AND** pedido y stock no cambian

### Requirement: Fallos inesperados de ventas diarias con presupuesto acotado

Ventas diarias SHALL permitir tres reintentos inesperados por registro, adicionales al intento inicial, con esperas de 100, 200 y 400 ms; después SHALL entregar al DLT antes de continuar. Su presupuesto SHALL ser independiente de las demás vistas, SHALL acumularse aunque cambie el tipo de fallo y SHALL no consumirse ni reiniciarse durante fallos de infraestructura ni reiniciarse si falla la entrega al DLT.

#### Scenario: Inesperado de ventas diarias va al DLT tras 3 reintentos y sigue la partición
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
