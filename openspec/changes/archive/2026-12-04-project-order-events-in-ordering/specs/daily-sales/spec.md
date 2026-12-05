# Spec Delta

## MODIFIED Requirements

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

La proyección SHALL tener progreso independiente por el offset de su grupo de consumidores, con pausa y reanudación del consumo. Un fallo de almacenamiento SHALL impedir confirmar el offset y SHALL no clasificarse como evento inválido. El reintento SHALL reparar escrituras parciales sin duplicar ventas. La reconstrucción SHALL reproducir el topic y la pasada legada y reproducir también las incidencias.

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

## ADDED Requirements

### Requirement: Fuentes disjuntas de proyección

La pasada de reconstrucción legada SHALL procesar únicamente los eventos del historial que no fueron publicados en el topic, y el consumidor SHALL procesar únicamente lo que llega por el topic. Un mismo pedido con eventos en ambas fuentes SHALL converger al mismo resultado que si se hubieran procesado en orden, sin duplicar ni perder eventos.

#### Scenario: Un pedido con eventos en ambas fuentes no duplica sus ventas
- **GIVEN** un pedido con un evento anterior a la publicación (fuera del topic) y una confirmación posterior (en el topic)
- **WHEN** se ejecuta la pasada legada y se consume el topic
- **THEN** la vista diaria contabiliza exactamente una venta por ese pedido con su importe
- **AND** pedido y stock no cambian
