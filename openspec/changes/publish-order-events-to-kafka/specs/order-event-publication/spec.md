# Spec Delta

## Purpose

Publicar de forma durable y recuperable los eventos de Pedidos hacia el topic de integración, con orden por pedido, identidad estable y sin romper los lectores ni los efectos existentes.

## ADDED Requirements

### Requirement: Publicación atómica del evento de integración

El sistema SHALL registrar, en la misma transacción que confirma cada transición del pedido, un evento durable con identidad estable y mensaje de integración completo para los cinco tipos del contrato. El mensaje SHALL validar contra su esquema y la identidad SHALL no cambiar entre reintentos. Una confirmación sin importe o sin líneas SHALL revertir la transacción sin confirmar el pedido.

#### Scenario: Confirmación publica un registro válido contra el esquema
- **WHEN** un propietario confirma un pedido PENDING y la pasarela autoriza
- **THEN** queda exactamente un evento durable de confirmación con clave igual al pedido y un mensaje de integración que valida contra su esquema
- **AND** el stock reservado no cambia

#### Scenario: Fallo al registrar el evento revierte el pedido
- **WHEN** falla el guardado de la transacción después de intentar registrar el evento de una transición
- **THEN** no queda ningún registro publicable de esa operación
- **AND** pedido, versión, historial y stock permanecen como antes de la transición

#### Scenario: Importe ausente revierte la confirmación
- **WHEN** la confirmación no lleva importe
- **THEN** la transacción se revierte sin registrar un evento de integración
- **AND** el pedido permanece en el estado anterior y el stock no cambia

### Requirement: Reembolso conservado sin publicar

El sistema SHALL conservar el evento de reembolso en el historial con su identidad, sin mensaje de integración ni marca de publicación. SHALL no enviarse al topic en esta versión y SHALL no perderse.

#### Scenario: Reembolso no se publica pero se conserva
- **WHEN** un usuario autorizado reembolsa un pedido
- **THEN** el historial conserva el reembolso con su identidad y sin mensaje de integración
- **AND** no se publica ningún registro en el topic para ese reembolso

#### Scenario: El reembolso no bloquea la publicación de otras versiones
- **WHEN** un pedido conserva un reembolso sin mensaje de integración
- **THEN** el reembolso no se considera pendiente y no impide publicar otras versiones del mismo pedido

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
