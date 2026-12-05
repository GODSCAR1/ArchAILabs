# order-event-history Specification

## Purpose
Conservar un historial durable y versionado de cada transición persistida del pedido, como base para futuras lecturas derivadas, sin alterar los cuerpos de la API existente.

## Requirements

### Requirement: Historial completo y consecutivo por pedido

El sistema SHALL registrar un evento durable por creación y por cada transición de estado confirmada. La creación SHALL tener aggregateVersion 1 y cada transición posterior SHALL incrementarla en uno. Cada evento SHALL identificar el pedido, su versión, tipo estable y momento de ocurrencia. El historial SHALL conservarse sin borrar eventos.

#### Scenario: Crear confirmar y reembolsar produce versiones consecutivas
- **WHEN** un cliente crea un pedido con stock disponible, lo confirma con pago autorizado y un usuario autorizado lo reembolsa
- **THEN** las respuestas son HTTP 201, HTTP 200 y HTTP 200 respectivamente
- **AND** el historial contiene exactamente los eventos de creación, pago iniciado, pedido confirmado y reembolso, con versiones 1, 2, 3 y 4
- **AND** solo la creación reserva stock; el pago y el reembolso no lo modifican

#### Scenario: Cancelar un pedido pendiente registra su transición
- **WHEN** el propietario crea un pedido y solicita su cancelación
- **THEN** recibe HTTP 201 y HTTP 200 respectivamente y el pedido queda CANCELLED
- **AND** conserva exactamente los eventos de creación y cancelación con versiones 1 y 2 y libera la reserva una sola vez

#### Scenario: Cancelar un pedido pagado conserva su historial
- **WHEN** el propietario crea, confirma con autorización y cancela su pedido
- **THEN** recibe HTTP 201, HTTP 200 y HTTP 200 respectivamente
- **AND** conserva los eventos de creación, pago iniciado, pedido confirmado y cancelación con versiones 1, 2, 3 y 4 y libera la reserva una sola vez

### Requirement: Historial de intentos de pago fallidos

El sistema SHALL registrar la entrada en PAYING y la vuelta a PENDING tras rechazo, timeout o indisponibilidad de pagos como transiciones independientes. Un error HTTP SHALL no eliminar eventos de transacciones ya confirmadas. SHALL conservar las reglas actuales de importe, contador de intento, clave de idempotencia y stock.

#### Scenario: Pago rechazado o timeout conserva entrada y salida de PAYING
- **GIVEN** un pedido recién creado con evento de versión 1
- **WHEN** su propietario confirma y la pasarela rechaza, no responde a tiempo o resulta indisponible
- **THEN** recibe respectivamente HTTP 402 con type `https://api.master-acdc.dev/problems/payment-declined`, HTTP 504 con type `https://api.master-acdc.dev/problems/payment-timeout` o HTTP 502 con type `https://api.master-acdc.dev/problems/payment-unavailable`
- **AND** conserva el evento de entrada en PAYING con versión 2 y el de vuelta a PENDING con versión 3, sin evento de pedido confirmado
- **AND** el pedido vuelve a PENDING, conserva el importe fijado y el stock reservado no cambia; el contador solo aumenta ante rechazo definitivo

#### Scenario: Reintentar el pago continúa la secuencia
- **GIVEN** un pedido PENDING de versión 3 después de un pago fallido
- **WHEN** su propietario reintenta la confirmación y la pasarela autoriza
- **THEN** recibe HTTP 200 con PAID y conserva nuevos eventos de pago iniciado y pedido confirmado con versiones 4 y 5
- **AND** el stock y el importe fijado no cambian; la clave del intento sigue la regla vigente para el fallo previo

### Requirement: Atomicidad del estado y su evento

Cada transición y su evento SHALL confirmarse o revertirse juntos. Una transacción revertida SHALL no dejar eventos ni consumir una versión del pedido. SHALL no eliminar eventos de transacciones anteriores, aunque pertenezcan a la misma petición. Una operación rechazada antes de persistir una transición SHALL no añadir eventos.

#### Scenario: Revertir una creación no deja pedido reserva ni evento
- **GIVEN** una creación ejecutada dentro de una transacción
- **WHEN** ocurre un fallo antes de su commit, después de intentar registrar el evento
- **THEN** no queda pedido creado, evento de creación ni reserva de stock de esa operación

#### Scenario: Revertir una transición conserva estado versión e historial anterior
- **GIVEN** un pedido con estado, versión e historial confirmados
- **WHEN** se revierte la transacción de cancelación o reembolso después de intentar registrar su evento
- **THEN** estado, versión e historial quedan como antes de esa transacción y el stock no cambia

#### Scenario: Fallar la confirmación final conserva el pago iniciado previo
- **GIVEN** un pedido recién creado y una entrada en PAYING confirmada con versión 2
- **WHEN** el pago se autoriza pero falla la transacción que registra el pedido confirmado
- **THEN** el pedido permanece PAYING con versión 2 y conserva los eventos 1 y 2, sin evento de versión 3
- **AND** el stock reservado no cambia

#### Scenario: Rechazo por estado no añade eventos
- **WHEN** el propietario intenta cancelar un pedido ya CANCELLED
- **THEN** recibe HTTP 409 con type `https://api.master-acdc.dev/problems/order-not-cancellable`
- **AND** pedido, versión, historial y stock permanecen sin cambios

#### Scenario: Concurrencia confirma una sola transición
- **WHEN** dos cancelaciones del propietario compiten por el mismo pedido cancelable de versión N
- **THEN** una responde HTTP 200 y la otra HTTP 409 con type `https://api.master-acdc.dev/problems/order-not-cancellable`
- **AND** solo se añade un evento de versión N+1 y solo se libera stock una vez; la petición rechazada no altera pedido, historial ni stock

### Requirement: Versión inicial de pedidos anteriores

Los pedidos existentes antes de activar el historial SHALL conservar sus datos y tener versión 1, sin fabricar eventos históricos. Su siguiente transición confirmada SHALL producir versión 2.

#### Scenario: Pedido anterior continúa desde versión uno
- **GIVEN** un pedido PENDING existente antes de la migración
- **WHEN** se migra y su propietario lo cancela
- **THEN** conserva sus datos tras migrar con versión 1 y sin evento histórico sintético
- **AND** la cancelación responde HTTP 200, deja CANCELLED, libera su reserva y genera un único evento de versión 2

### Requirement: Datos de creación capturados en el evento

El evento de creación SHALL contener customerId, customerName, placedAt y líneas con productId, quantity y productName. Los nombres SHALL ser los obtenidos al crear, y SHALL ser null cuando falten. Su ausencia SHALL no impedir crear con stock suficiente. El historial SHALL no cambiar si después cambian los nombres.

#### Scenario: Creación captura nombres y momento del pedido
- **WHEN** un cliente crea un pedido válido y existen nombres de cliente y productos
- **THEN** recibe HTTP 201 con el mismo cuerpo de creación existente y reserva el stock solicitado
- **AND** el evento de versión 1 contiene identificadores, cantidades, nombres y el momento de creación
- **AND** cambios posteriores de esos nombres no reescriben el evento

#### Scenario: Nombres ausentes no impiden crear
- **GIVEN** una cuenta autorizada con identificador de cliente asociado, pero sin nombre de cliente registrado, y productos con stock
- **WHEN** crea un pedido y no se obtienen nombres de productos por ausencia o indisponibilidad del catálogo
- **THEN** recibe HTTP 201, reserva únicamente sus líneas y conserva el cuerpo JSON existente
- **AND** el evento de creación contiene customerName null y productName null en las líneas sin nombre

### Requirement: Versión del comando en ETag sin cambiar el cuerpo

Las respuestas satisfactorias de POST `/api/orders`, `/api/orders/{id}/confirmation`, `/api/orders/{id}/cancellation` y `/api/orders/{id}/refund` SHALL incluir ETag con la versión final del agregado como entero decimal entre comillas. SHALL coincidir con aggregateVersion del último evento confirmado por ese comando, manteniendo códigos y cuerpos existentes.

#### Scenario: ETag coincide con la versión del último evento de cada comando
- **WHEN** se ejecutan creación, confirmación autorizada, cancelación y reembolso válidos sobre pedidos que admiten cada operación
- **THEN** creación responde HTTP 201 y cada otro comando HTTP 200
- **AND** cada respuesta incluye ETag igual a la versión de su último evento, entre comillas y sin prefijo débil
- **AND** sus cuerpos JSON conservan exactamente los campos existentes, sin añadir version ni customerId

### Requirement: Compatibilidad del contrato y de los efectos existentes
El sistema SHALL conservar los cuerpos y efectos de comandos, lista y detalle existentes. Los nuevos datos de eventos de confirmación y cancelación SHALL ser aditivos y opcionales para sus consumidores, conservando los campos previos. La publicación de stock SHALL salir del cambio de saldo (reserva al crear, liberación al cancelar), no de la confirmación, y la liberación por cancelación SHALL seguir funcionando sin consumir el nuevo historial.

#### Scenario: Caracterización de lista y detalle en cuatro estados no cambia
- **GIVEN** pedidos visibles en PENDING, PAID, CANCELLED y REFUNDED con fixtures y respuestas esperadas fijados antes del cambio
- **WHEN** se consulta GET `/api/orders?status=<estado>` y GET `/api/orders/{id}` para cada estado
- **THEN** cada respuesta es HTTP 200 y coincide con el JSON caracterizado, sin campos añadidos o eliminados
- **AND** el detalle conserva los nombres actuales y catalogAvailable; pedidos, historial y stock no cambian por las lecturas

#### Scenario: Confirmación y cancelación conservan sus efectos anteriores
- **WHEN** se confirma con autorización un pedido y después su propietario lo cancela
- **THEN** ambos comandos responden HTTP 200 con sus cuerpos existentes
- **AND** la confirmación conserva sus efectos (PAID y evento) sin publicar stock y la cancelación libera su reserva una sola vez
- **AND** sus consumidores siguen disponiendo de los campos previos aunque no conozcan los datos opcionales nuevos
