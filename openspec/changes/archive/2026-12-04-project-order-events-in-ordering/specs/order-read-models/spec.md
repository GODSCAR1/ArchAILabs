# Spec Delta

## MODIFIED Requirements

### Requirement: Consumo recuperable por vista

Cada vista SHALL consumir los eventos de su grupo de consumidores del topic desde el principio, sin progreso durable propio: el offset confirmado del grupo es su único progreso. Un mensaje no deserializable o rechazado SHALL ir al topic de fallos sin bloquear la partición. La entrega al menos una vez SHALL ser absorbida por la idempotencia de la proyección, de modo que repetir un evento ya aplicado SHALL no duplicar su efecto. La proyección SHALL no borrar el historial de origen.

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

### Requirement: Pausa y reconstrucción independientes

El sistema SHALL poder detener las proyecciones sin detener los comandos y recuperarlas al reanudar el consumo de sus grupos. SHALL permitir reconstruir una vista en un destino nuevo consumiendo el topic desde el principio, y reconstruir un destino vaciado reiniciando su grupo desde el principio, con la pasada legada para los eventos que no están en el topic. Reprocesar el topic sin vaciar el destino SHALL no cambiar su contenido. Las reconstrucciones SHALL producir el mismo contenido lógico.

#### Scenario: Cinco comandos durante una parada se recuperan
- **GIVEN** las proyecciones detenidas
- **WHEN** se completan cinco comandos válidos y se reanuda el consumo de los grupos
- **THEN** las vistas no cambian durante la parada y después reflejan todos los eventos de esos comandos
- **AND** la recuperación no vuelve a ejecutar sus efectos sobre pedidos ni stock

#### Scenario: Reconstrucción de resúmenes en un destino v2
- **WHEN** se inicia una proyección nueva de resúmenes hacia un destino nuevo consumiendo el topic desde el principio
- **THEN** al alcanzar el mismo evento que la original ambas contienen los mismos documentos y valores
- **AND** la original sigue disponible y conserva su progreso independiente

#### Scenario: Reconstrucción del detalle tras vaciado y reinicio
- **WHEN** se detiene la proyección de detalle, se vacía su destino, se reinicia su grupo desde el principio y se reanuda
- **THEN** al consumir el mismo evento anterior a la parada se obtiene el mismo contenido lógico que antes del vaciado, incluidos nombres, versiones e historial

#### Scenario: Reprocesar el topic sin vaciar no cambia la vista
- **WHEN** se reinicia el grupo desde el principio sin vaciar el destino y se reanuda
- **THEN** las vistas quedan idénticas a las de antes del reprocesado
- **AND** pedido y stock no cambian

## ADDED Requirements

### Requirement: Fuentes disjuntas de proyección

La pasada de reconstrucción legada SHALL procesar únicamente los eventos del historial que no fueron publicados en el topic, y el consumidor SHALL procesar únicamente lo que llega por el topic. Un mismo pedido con eventos en ambas fuentes SHALL converger al mismo resultado que si se hubieran procesado en orden, sin duplicar ni perder eventos.

#### Scenario: Un pedido con eventos en ambas fuentes converge sin duplicar
- **GIVEN** un pedido con un evento anterior a la publicación (fuera del topic) y otro posterior (en el topic)
- **WHEN** se ejecuta la pasada legada y se consume el topic
- **THEN** ambas vistas quedan completas con el estado y la versión correctos
- **AND** no se duplica el historial ni las líneas, y pedido y stock no cambian
