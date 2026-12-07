# Spec Delta

## MODIFIED Requirements

### Requirement: Rechazo interpretado por resumen y detalle

Resumen y detalle SHALL aceptar OrderRejected v1 y conservar estado REJECTED, orderId, aggregateVersion y occurredAt. El detalle SHALL conservar también sagaId y motivo del rechazo y añadir historia con fecha del evento. Resumen SHALL no exponer motivo. SHALL no requerir importe ni alterar los datos capturados existentes.

#### Scenario: Rechazo actualiza resumen detalle e historial
- **GIVEN** un pedido con snapshot completo y estado PENDING en ambas vistas
- **WHEN** se consume su ejemplo OrderRejected con versión superior
- **THEN** ambas vistas muestran REJECTED con esa versión y el detalle añade una entrada con occurredAt
- **AND** detalle conserva sagaId y motivo original y se conservan cliente, nombres y métricas o líneas según la vista
- **AND** resumen no añade motivo ni sagaId; pedido y stock quedan sin cambios

## REMOVED Requirements

### Requirement: Consulta del estado rechazado sin exponer el motivo

**Reason**: Esta entrega expone el motivo proyectado del rechazo; conservar el nombre y escenario anteriores afirmaría lo contrario del comportamiento exigido.

**Migration**: Sustituir por «Consulta del estado rechazado con su motivo» y el escenario «Detalle de un pedido rechazado incluye su motivo». Actualizar el @DisplayName y las aserciones de la consulta, conservando propiedad, aislamiento de escrituras, campos previos y filtro de rechazados sin motivo en listados.

## ADDED Requirements

### Requirement: Consulta del estado rechazado con su motivo

La API SHALL seguir reconociendo REJECTED en estados y filtro de listado. El detalle completo rechazado SHALL añadir `rejectionReason` cuando esté registrado, sin exponer sagaId, versión ni historial al cliente. Los otros estados y los listados SHALL conservar su forma previa. SHALL mantener autorización, propiedad y lectura exclusiva de vistas.

#### Scenario: Detalle de un pedido rechazado incluye su motivo
- **GIVEN** una vista completa REJECTED visible para el usuario autenticado y con motivo registrado
- **WHEN** consulta GET `/api/orders/{id}`
- **THEN** responde HTTP 200 con status REJECTED, rejectionReason original y todos los campos previos
- **AND** no contiene sagaId, version ni history, no lee datos de escritura del pedido ni consulta Catálogo
- **AND** CUSTOMER ajeno sin lectura global recibe HTTP 404 con type `https://api.master-acdc.dev/problems/order-not-found`, sin revelar motivo ni progreso
- **AND** pedido y stock quedan sin cambios

#### Scenario: Listado acepta el filtro de rechazados
- **GIVEN** vistas completas REJECTED y PENDING visibles para el usuario autenticado
- **WHEN** consulta GET `/api/orders?status=REJECTED`
- **THEN** responde HTTP 200 con solo los resúmenes REJECTED visibles y la forma de respuesta existente
- **AND** no añade motivo ni sagaId y pedido y stock quedan sin cambios

### Requirement: Progreso y versiones independientes en detalle

El detalle SHALL conservar el historial de integración y el último progreso de compra. Su progreso SHALL avanzar solo por el par sagaVersion y stepIndex, nunca por versión del pedido. Eventos antiguos SHALL completar la historia sin retroceder progreso, estado o versión del pedido; duplicados SHALL no repetir entradas.

#### Scenario: Progreso desordenado completa historia sin retroceder
- **WHEN** se proyectan pasos nuevos, antiguos y duplicados de la misma SAGA, incluso con la misma versión observada del pedido
- **THEN** conserva cada evento una sola vez y el progreso de mayor sagaVersion y stepIndex
- **AND** un paso antiguo puede completar la historia sin cambiar el último progreso ni el estado, versión, líneas o nombres del pedido
- **AND** pedido y stock no cambian

#### Scenario: Progreso anterior al snapshot no entrega esqueletos
- **WHEN** llegan pasos y un rechazo antes de la creación y después llega la creación original
- **THEN** la vista permanece incompleta hasta completar el snapshot y entonces conserva progreso, motivo, historia y estado REJECTED sin duplicarlos
- **AND** la creación antigua no borra motivo ni progreso y pedido y stock no cambian

#### Scenario: Reconstrucción conserva motivo y pasos de recuperación
- **WHEN** se reproduce la historia conservada en un destino vacío y después se repite sin vaciar
- **THEN** el detalle converge a los mismos datos capturados, estado, versión, motivo, progreso e historia lógica
- **AND** pedido, comandos y stock no cambian por la reconstrucción

### Requirement: Cliente conserva estados y privacidad

El detalle público SHALL conservar PENDING durante procesamiento, PAID como confirmado y REJECTED al finalizar el rechazo. SHALL añadir solo el motivo de rechazo disponible, sin datos operativos de SAGA. Un cliente ajeno sin lectura global SHALL seguir recibiendo 404; la lectura global existente SHALL no cambiar.

#### Scenario: Cliente observa procesamiento confirmación y rechazo
- **WHEN** el propietario consulta GET `/api/orders/{id}` tras la aceptación 202 y tras proyectarse un resultado exitoso o fallido
- **THEN** cada lectura disponible responde HTTP 200 con PENDING, PAID o REJECTED según lo proyectado; solo REJECTED con motivo registrado añade rejectionReason
- **AND** las respuestas PENDING y PAID conservan exactamente sus campos previos, sin estados operativos ni historial; pedido y stock no cambian por leer

#### Scenario: Detalle ajeno no expone motivo ni progreso
- **WHEN** CUSTOMER sin lectura global consulta GET `/api/orders/{id}` de otro propietario rechazado
- **THEN** responde HTTP 404 con type `https://api.master-acdc.dev/problems/order-not-found`
- **AND** no revela motivo o SAGA y pedido y stock no cambian
