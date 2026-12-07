# order-event-publication Specification

## Purpose
Publicar de forma durable y recuperable los eventos de Pedidos hacia el topic de integración, con orden por pedido, identidad estable y sin romper los lectores ni los efectos existentes.

## Requirements

### Requirement: Publicación atómica del evento de integración

El sistema SHALL registrar, en la misma transacción que confirma cada transición del pedido, un evento durable con identidad estable y mensaje de integración completo para los siete tipos del contrato, incluido el reembolso y el rechazo. El mensaje SHALL validar contra su esquema y la identidad SHALL no cambiar entre reintentos. Una confirmación sin importe, o un reembolso sin líneas, SHALL revertir la transacción sin confirmar el pedido.

#### Scenario: Confirmación publica un registro válido contra el esquema
- **WHEN** un propietario confirma un pedido PENDING y la pasarela autoriza
- **THEN** responde HTTP 200 y queda exactamente un evento durable de confirmación con clave igual al pedido y un mensaje de integración que valida contra su esquema
- **AND** el stock reservado no cambia

#### Scenario: Reembolso publica un registro válido contra el esquema
- **WHEN** un usuario autorizado reembolsa un pedido PAID o SHIPPED
- **THEN** responde HTTP 200 y queda exactamente un evento durable de reembolso con clave igual al pedido y un mensaje de integración que valida contra su esquema
- **AND** el stock no cambia

#### Scenario: Fallo al registrar el evento revierte el pedido
- **WHEN** falla el guardado de la transacción después de intentar registrar el evento de una transición
- **THEN** no queda ningún registro publicable de esa operación
- **AND** pedido, versión, historial y stock permanecen como antes de la transición

#### Scenario: Importe ausente revierte la confirmación
- **WHEN** la confirmación no lleva importe
- **THEN** la transacción se revierte sin registrar un evento de integración
- **AND** el pedido permanece en el estado anterior y el stock no cambia

#### Scenario: Reembolso sin líneas revierte la transacción
- **WHEN** el reembolso no lleva líneas
- **THEN** la transacción se revierte sin registrar un evento de integración
- **AND** el pedido permanece en el estado anterior y el stock no cambia

#### Scenario: Rechazo local publica el contrato v1 existente
- **WHEN** la compra termina FAILED y se aplica el rechazo local del pedido PENDING
- **THEN** se confirma REJECTED con un solo evento OrderRejected v1, clave orderId y versión consecutiva
- **AND** payload contiene sagaId, motivo original, líneas, origen PENDING y destino REJECTED, sin datos personales
- **AND** el pedido conserva identidad y líneas y el stock no cambia por el efecto local

### Requirement: Orden por pedido

El relé SHALL publicar los eventos pendientes de un pedido en orden de versión y SHALL no publicar una versión posterior mientras una anterior siga pendiente. Un evento SHALL considerarse pendiente solo si tiene mensaje de integración y aún no ha sido publicado. La clave de partición SHALL ser el pedido, de modo que todas las versiones del mismo pedido vayan a la misma partición en orden.

#### Scenario: Eventos del mismo pedido en la misma partición y en orden
- **WHEN** un pedido produce varios eventos en versiones consecutivas y el relé los publica
- **THEN** todos terminan en la misma partición, ordenados por versión del pedido

#### Scenario: Una versión posterior no adelanta a una anterior pendiente
- **WHEN** quedan pendientes dos versiones del mismo pedido y el relé reclama trabajo
- **THEN** no se publica la versión posterior antes de que la anterior quede publicada

### Requirement: Entrega recuperable al menos una vez

El relé SHALL reclamar eventos pendientes sin bloquearse entre sí, SHALL esperar la confirmación del envío antes de marcar el evento como publicado y SHALL conservar la identidad en todos los reintentos. Si el broker no está disponible, el evento SHALL quedar pendiente y publicarse cuando vuelva. Un fallo después de enviar SHALL permitir reenviar sin cambiar la identidad.

#### Scenario: Broker no disponible deja el evento pendiente
- **WHEN** el relé intenta publicar y el broker no está disponible
- **THEN** el evento permanece pendiente, no se marca publicado y el pedido y el stock no cambian
- **AND** cuando el broker vuelve, el evento se publica con la misma identidad

#### Scenario: Fallo al marcar publicado permite reenviar
- **WHEN** el envío se confirma pero falla el marcado de publicado
- **THEN** el siguiente intento reenvía el evento conservando la misma identidad y sin duplicar su significado

### Requirement: Conservación del histórico y de los lectores existentes

Las filas existentes, incluidas las importadas de pedidos antiguos, SHALL conservarse y marcarse como publicadas sin reenviarse. Los lectores que consumen el historial SHALL seguir leyendo los datos anteriores sin cambios, y la entrega de confirmación de stock existente SHALL seguir funcionando.

#### Scenario: Migración marca las filas existentes como publicadas sin reenviarlas
- **GIVEN** eventos históricos e importados previos a esta versión
- **WHEN** se aplica la migración
- **THEN** todas las filas previas conservan su contenido y quedan marcadas como publicadas
- **AND** no se reenvían al topic

#### Scenario: Las proyecciones siguen leyendo el historial sin cambios
- **GIVEN** eventos históricos previos
- **WHEN** se reconstruyen las vistas de pedidos a partir del historial
- **THEN** producen el mismo contenido que antes, sin verse afectadas por la publicación

### Requirement: Contrato del productor verificado con eventos reales

La serialización de cada evento de integración real SHALL validar contra su esquema, y todos los ejemplos del contrato SHALL seguir validando. La verificación SHALL funcionar sin broker.

#### Scenario: Eventos reales serializados validan contra los esquemas
- **WHEN** se serializan los cinco eventos de integración reales con su identidad, orden e importe
- **THEN** cada uno valida contra su esquema y conserva los campos obligatorios
- **AND** todos los ejemplos existentes siguen validando

### Requirement: Confirmación conserva importe y origen reales

OrderConfirmed SHALL reflejar el origen real: PENDING para la compra orquestada y PAYING para la autorización HTTP anterior. La compra orquestada SHALL usar como fixedAmount el total fijado en su SAGA, sin recalcular ni redondear. SHALL conservar el contrato v1 y el resto de datos de la confirmación, sin fabricar un paso de pago iniciado.

#### Scenario: Confirmación orquestada conserva origen e importe
- **WHEN** se acepta el cobro de una compra orquestada con pedido PENDING
- **THEN** se registra un solo OrderConfirmed con fromStatus PENDING, toStatus PAID y fixedAmount igual al total de la compra
- **AND** la versión del pedido aumenta una sola vez y no se añade un evento de entrada en PAYING
- **AND** el stock reservado permanece sin cambios

#### Scenario: Confirmación HTTP conserva origen PAYING
- **WHEN** la autorización HTTP anterior completa su fase de pago
- **THEN** responde HTTP 200 y conserva OrderPaymentStarted seguido de OrderConfirmed con fromStatus PAYING y el importe fijado del intento
- **AND** mantiene sus versiones consecutivas y no modifica el stock
