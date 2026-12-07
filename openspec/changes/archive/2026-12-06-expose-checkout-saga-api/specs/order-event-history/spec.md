# Spec Delta

## ADDED Requirements

### Requirement: Historial de compras y cancelaciones legadas
El sistema SHALL conservar un evento durable por creación y transición confirmada, identificador, versión consecutiva y fecha. Las compras nuevas SHALL pasar de PENDING a PAID o REJECTED sin fabricar transiciones PAYING. SHALL no borrar ni reescribir historial anterior.

#### Scenario: Crear confirmar y reembolsar produce versiones consecutivas
- **WHEN** CUSTOMER crea, se confirma la compra por respuesta aceptada del cobro y SUPPORT reembolsa
- **THEN** creación responde HTTP 202 y reembolso HTTP 200
- **AND** el historial contiene creación, confirmación y reembolso con versiones 1, 2 y 3; no hay confirmación HTTP ni evento nuevo de pago iniciado
- **AND** solo el participante reserva stock; confirmación y reembolso no lo modifican

#### Scenario: Cancelar un pedido pendiente registra su transición
- **GIVEN** un pedido legado PENDING sin compra asociada y evento de creación v1
- **WHEN** su propietario cancela
- **THEN** responde HTTP 200 y queda CANCELLED; conserva creación y cancelación v1/v2 y libera una sola vez

#### Scenario: Cancelación rechazada de PAID conserva el historial
- **GIVEN** pedido PAID tras compra completada, con creación v1 y confirmación v2
- **WHEN** el propietario intenta cancelar
- **THEN** responde HTTP 409, type `https://api.master-acdc.dev/problems/order-not-cancellable`
- **AND** conserva pedido, ambas versiones de historial, compra y stock; no añade cancelación ni libera

#### Scenario: Pago rechazado registra rechazo sin transiciones PAYING
- **WHEN** una compra aceptada con HTTP 202 recibe rechazo de cobro y completa su liberación
- **THEN** conserva creación v1 y añade rechazo v2, sin entrada ni salida PAYING
- **AND** el stock vuelve al inicial; no se borra pedido ni historial ni se solicita otra captura

### Requirement: Atomicidad del pedido y su compra
Cada transición y su evento SHALL confirmarse o revertirse juntos sin consumir versión al fallar. El inicio de compra SHALL incluir pedido, evento inicial, progreso y primer comando en una sola transacción. Procesar cobro SHALL confirmar conjuntamente PAID, evento y progreso, conservando el último estado anterior si falla.

#### Scenario: Revertir una creación no deja pedido reserva ni evento
- **WHEN** falla la transacción de creación antes del commit
- **THEN** no queda pedido, evento, compra ni comando inicial y el stock no cambia

#### Scenario: Revertir una transición conserva estado versión e historial anterior
- **GIVEN** un PENDING legado cancelable o un PAID reembolsable
- **WHEN** falla el registro del evento de su transición
- **THEN** conserva estado, versión e historial anteriores; stock sin cambios

#### Scenario: Fallo al confirmar por respuesta conserva PENDING y el progreso anterior
- **GIVEN** pedido PENDING v1 y compra CAPTURING_PAYMENT
- **WHEN** falla el registro del evento al procesar la aceptación de cobro
- **THEN** conserva PENDING v1, evento inicial, progreso anterior y stock reservado; la respuesta puede reentregarse
- **AND** no fabrica PAYING ni borra eventos anteriores

#### Scenario: Rechazo por estado no añade eventos
- **WHEN** el propietario cancela un pedido CANCELLED
- **THEN** responde HTTP 409, type `https://api.master-acdc.dev/problems/order-not-cancellable`; pedido, versión, historial y stock no cambian

#### Scenario: Concurrencia confirma una sola transición
- **WHEN** compiten dos cancelaciones de un PENDING legado cancelable de versión N
- **THEN** una responde HTTP 200 y otra HTTP 409 con type `https://api.master-acdc.dev/problems/order-not-cancellable`
- **AND** solo añade un evento N+1 y libera una vez; el rechazo no cambia pedido, historial ni stock

### Requirement: Compatibilidad de lecturas y liberación legada
Las lecturas y los campos de comandos/eventos existentes SHALL conservarse. La confirmación nueva SHALL usar origen PENDING e importe fijado. La publicación de stock SHALL proceder del cambio de saldo en Inventario. La cancelación legada SHALL liberar sin consumir el historial remoto; las compras nuevas SHALL no usar esa liberación por cancelación.

#### Scenario: Caracterización de lista y detalle en cuatro estados no cambia
- **GIVEN** vistas completas caracterizadas de PENDING, PAID, CANCELLED y REFUNDED
- **WHEN** se consulta lista por estado y detalle
- **THEN** responde HTTP 200 con el JSON caracterizado y nombres capturados/catalogAvailable; no cambia pedido, historial ni stock

#### Scenario: Confirmación por SAGA y cancelación legada mantienen sus efectos separados
- **WHEN** se confirma por respuesta de cobro una compra nueva y se cancela otro PENDING legado sin compra
- **THEN** la primera queda PAID con evento de origen PENDING e importe fijado y la segunda responde HTTP 200 y libera una vez
- **AND** la confirmación no altera stock ni el historial anterior; no se permite cancelar el PAID

## MODIFIED Requirements

### Requirement: Datos de creación capturados en el evento
El evento de creación SHALL conservar identificadores, cantidades, nombres y fecha capturados, sin variar con nombres posteriores. Los nombres ausentes SHALL ser null y SHALL no impedir crear si los precios están disponibles. El cuerpo HTTP existente SHALL mantenerse, con aceptación 202.

#### Scenario: Creación captura nombres y momento del pedido
- **WHEN** CUSTOMER crea con precios y nombres disponibles
- **THEN** recibe HTTP 202 con cuerpo existente, Location y ETag `"1"`; el evento v1 conserva nombres y fecha
- **AND** cambios de nombres posteriores no reescriben el evento; crear no descuenta stock

#### Scenario: Nombres ausentes no impiden crear
- **GIVEN** un cliente asociado sin nombre registrado y precios disponibles
- **WHEN** la consulta independiente de nombres no encuentra productos o falla durante la creación
- **THEN** recibe HTTP 202 con Location y cuerpo existente, con nombres ausentes null en el evento
- **AND** no consulta stock para decidir ni reserva dentro de la creación

### Requirement: Versión del comando en ETag sin cambiar el cuerpo
POST `/api/orders`, `/api/orders/{id}/cancellation` y `/api/orders/{id}/refund` SHALL devolver ETag fuerte con la versión de su último evento confirmado, entre comillas. Crear SHALL responder 202; cancelar legado y reembolsar SHALL responder 200. SHALL no añadir version, sagaId ni customerId al cuerpo.

#### Scenario: ETag coincide con la versión del último evento de cada comando
- **WHEN** se crea una compra, se cancela un PENDING legado o se reembolsa un pedido válido
- **THEN** responde respectivamente HTTP 202, HTTP 200 y HTTP 200 con ETag de su evento final
- **AND** conserva campos del cuerpo; la aceptación usa ETag `"1"` aunque la compra progrese después

## REMOVED Requirements

### Requirement: Historial completo y consecutivo por pedido
**Reason**: La secuencia anterior incluía autorización HTTP/PAYING y cancelación exitosa de PAID, que dejan de existir.
**Migration**: Usar Historial de compras y cancelaciones legadas, conservando todos los eventos anteriores.

### Requirement: Atomicidad del estado y su evento
**Reason**: La confirmación final ya no tiene una transición PAYING previamente confirmada que conservar.
**Migration**: Usar Atomicidad del pedido y su compra; el rollback conserva PENDING y el progreso anterior de la SAGA.

### Requirement: Compatibilidad del contrato y de los efectos existentes
**Reason**: La antigua secuencia confirmar y cancelar el mismo pedido pagado no se conserva.
**Migration**: Usar Compatibilidad de lecturas y liberación legada: la confirmación por SAGA y la cancelación de otro PENDING legado son operaciones distintas.

### Requirement: Historial de intentos de pago fallidos
**Reason**: Las compras nuevas SHALL no producir entrada/salida PAYING ni reintentos HTTP de autorización.
**Migration**: Conservar los eventos históricos ya publicados; usar los eventos de confirmación y rechazo existentes del coordinador, sin añadir en este change un historial de pasos.
