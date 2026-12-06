# Spec Delta

## ADDED Requirements

### Requirement: Participación por mensajes en el checkout

Inventario SHALL consumir `ReserveStock` y `ReleaseStock` v1 de `inventory.checkout-commands`, grupo `inventory-checkout`, y responder en `ordering.checkout-replies`. Comandos y respuestas SHALL usar la representación canónica de `sagaId` como clave. Esta participación SHALL no llamar a Pedidos ni requerir llamadas en memoria desde él.

#### Scenario: Reserva de checkout viaja por mensajes
- **WHEN** llega un ReserveStock válido con saldo suficiente
- **THEN** Inventario reserva y emite StockReserved con el mismo sagaId y su clave canónica, sin crear ni modificar pedidos

### Requirement: Declaración del canal de comandos de Inventario

Inventario SHALL declarar `inventory.checkout-commands` con seis particiones, retención de 604800000 ms, tamaño sin límite y política delete, y `inventory.checkout-commands-dlt` con seis particiones sin compactación. SHALL no declarar el canal de respuestas en producción; su declaración corresponde al orquestador.

#### Scenario: Canales de Inventario tienen su configuración acordada
- **WHEN** se inicia el participante
- **THEN** declara comandos y DLT con la configuración acordada, sin declarar ordering.checkout-replies como recurso productivo de Inventario

### Requirement: Frontera válida para comandos de checkout

Inventario SHALL validar sobre, tipo, versión, UUID, fecha con zona y payload conforme a los contratos v1. ReserveStock SHALL tener líneas no vacías, productos distintos y cantidades enteras de 1 a 2147483647. SHALL admitir campos adicionales e impedir efectos ante mensajes inválidos o cuya clave no coincida con sagaId.

#### Scenario: Comando inválido no cambia reserva ni stock
- **WHEN** llega un comando inválido, con productos repetidos o clave distinta de sagaId
- **THEN** se trata como veneno sin respuesta de negocio, y pedido, reserva y stock quedan sin cambios

#### Scenario: Campos adicionales compatibles no impiden reservar
- **WHEN** llega un ReserveStock válido con campos adicionales en sobre, payload y líneas
- **THEN** se reserva normalmente sin incorporar esos campos al significado de la reserva

### Requirement: Reserva durable identificada por compra

Inventario SHALL mantener una única reserva durable por sagaId, con identidad igual a sagaId, pedido asociado, líneas y estado ACTIVE, REJECTED o RELEASED. SHALL conservar el resultado original de ReserveStock. La compensación SHALL cambiar estado, nunca borrar la reserva, y SHALL sobrevivir a recargas del estado persistido.

#### Scenario: Recargar la reserva conserva su resultado
- **WHEN** se vuelve a procesar ReserveStock después de recargar una reserva ya confirmada
- **THEN** se responde StockReserved sin descontar otra vez y sin modificar el pedido

### Requirement: Reserva de checkout completa o rechazada

Una reserva nueva de checkout SHALL descontar todas sus líneas y responder StockReserved, o no descontar ninguna y responder StockRejected con INSUFFICIENT_STOCK o UNKNOWN_PRODUCT. Producto sin registro de stock SHALL significar UNKNOWN_PRODUCT y tener prioridad sobre insuficiencia, independientemente del orden de líneas. El saldo SHALL nunca quedar negativo.

#### Scenario: Reserva de checkout completa
- **GIVEN** A con saldo 10 y B con saldo 5
- **WHEN** se reservan A por 3 y B por 2 para una compra
- **THEN** la reserva queda ACTIVE, los saldos son 7 y 3 y se responde StockReserved sin modificar el pedido

#### Scenario: Checkout sin stock no reserva ninguna línea
- **GIVEN** A con saldo 10 y B con saldo 1
- **WHEN** se reservan A por 3 y B por 2
- **THEN** se conserva el rechazo INSUFFICIENT_STOCK y se responde StockRejected; pedido y saldos 10 y 1 quedan sin cambios

#### Scenario: Checkout con producto desconocido no reserva
- **GIVEN** A con saldo 10 y X sin registro de stock
- **WHEN** se reservan A por 3 y X por 1
- **THEN** se conserva el rechazo UNKNOWN_PRODUCT y se responde StockRejected; pedido y stock quedan sin cambios

#### Scenario: Producto desconocido prevalece en el checkout
- **WHEN** una compra incluye un producto sin stock suficiente y otro sin registro de stock, en cualquier orden
- **THEN** se responde StockRejected con UNKNOWN_PRODUCT, sin modificar pedido ni stock

### Requirement: Resultado de reserva estable por compra

Un ReserveStock compatible repetido SHALL devolver su resultado original sin repetir efectos, incluso con otro eventId o líneas reordenadas. Un rechazo original SHALL no reevaluarse tras reponer stock. La idempotencia de los efectos SHALL depender de la reserva por sagaId, no solo de la identidad de entrega.

#### Scenario: Reserva duplicada no descuenta otra vez
- **WHEN** se repite una reserva ACTIVE con el mismo eventId o con uno nuevo y líneas reordenadas
- **THEN** se responde StockReserved cada vez, y reserva, pedido, saldos y versiones quedan sin cambios

#### Scenario: Reposición no convierte un rechazo en reserva
- **WHEN** se repite una reserva rechazada por insuficiencia después de reponer stock
- **THEN** se responde StockRejected con INSUFFICIENT_STOCK; el pedido y el stock repuesto quedan sin cambios

### Requirement: Compensación idempotente y sin rechazo de negocio

ReleaseStock SHALL liberar solo las unidades de una reserva ACTIVE y conservarla RELEASED. SHALL responder StockReleased también para una reserva ya liberada o rechazada, sin volver a sumar unidades. Una compensación válida SHALL no tener rechazo de negocio; un fallo técnico SHALL dejarla pendiente de reintento.

#### Scenario: Compensación normal devuelve las unidades
- **GIVEN** una reserva ACTIVE que descontó 3 unidades de un saldo inicial de 10
- **WHEN** llega ReleaseStock
- **THEN** el saldo vuelve a 10, la reserva queda RELEASED y se responde StockReleased sin modificar el pedido

#### Scenario: Compensación duplicada responde sin sumar
- **WHEN** se repite ReleaseStock con igual o distinto eventId para una reserva RELEASED
- **THEN** se responde StockReleased cada vez, conservando reserva, pedido, saldo y versión

#### Scenario: Compensación de reserva rechazada no suma stock
- **WHEN** llega ReleaseStock para una reserva REJECTED
- **THEN** queda RELEASED conservando el rechazo original y responde StockReleased sin modificar pedido ni stock

### Requirement: Compensación anterior a la acción

ReleaseStock sin reserva previa SHALL crear una marca durable RELEASED con cancelledBeforeCreation y responder StockReleased sin tocar stock. Un ReserveStock posterior SHALL responder StockRejected con RESERVATION_CANCELLED, sin reservar, aunque cambie eventId. La marca SHALL sobrevivir a la recarga de la reserva.

#### Scenario: Compensación antes de la acción deja marca
- **WHEN** llega ReleaseStock antes de cualquier ReserveStock de la compra
- **THEN** queda la marca cancelledBeforeCreation y se responde StockReleased, sin modificar pedido ni stock

#### Scenario: Acción tardía después de compensación anticipada no reserva
- **GIVEN** la marca de una liberación anterior, recargada del estado durable
- **WHEN** llega ReserveStock y después vuelve a repetirse
- **THEN** ambas respuestas son StockRejected con RESERVATION_CANCELLED y pedido, stock y estado RELEASED permanecen sin cambios

### Requirement: Reserva tardía tras liberar una acción ejecutada

Si ReserveStock tuvo éxito antes de ReleaseStock, un ReserveStock compatible tardío SHALL responder StockReserved como resultado histórico, manteniendo RELEASED y sin descontar. Si el resultado original fue un rechazo, SHALL conservar ese motivo. RESERVATION_CANCELLED SHALL quedar reservado a la compensación anterior a la creación.

#### Scenario: Reserva tardía tras liberación conserva éxito histórico
- **GIVEN** una compra que reservó y después liberó sus unidades
- **WHEN** se repite ReserveStock tras recargar la reserva
- **THEN** se responde StockReserved sin reactivar la reserva ni modificar pedido, stock o versión

#### Scenario: Reserva tardía tras rechazo liberado conserva motivo
- **GIVEN** una reserva rechazada por UNKNOWN_PRODUCT y después liberada
- **WHEN** se repite ReserveStock
- **THEN** se responde StockRejected con UNKNOWN_PRODUCT y pedido, stock y estado RELEASED quedan sin cambios

### Requirement: Identidad y contenido consistentes de la compra

Un comando con sagaId ya conocido SHALL mantener orderId y, si se conocen, productos y cantidades originales; reordenar líneas SHALL no ser una diferencia. Un conflicto SHALL tratarse como veneno sin respuesta de negocio, sin cambiar reserva, pedido ni stock. Una marca anticipada SHALL poder reconocer las primeras líneas válidas sin reservarlas.

#### Scenario: Comando contradictorio se conserva como veneno
- **WHEN** una saga conocida recibe otro orderId o un ReserveStock con líneas distintas de las originales
- **THEN** el comando va al DLT sin respuesta de negocio, y reserva, pedido y stock quedan sin cambios

### Requirement: Respuesta durable por cada recepción válida

Cada recepción válida, incluidos duplicados, SHALL registrar una respuesta nueva con eventId propio, occurredAt con zona, sagaId, versión 1 y payload contractual. Reserva, cambios de saldo, eventos de saldo y respuesta SHALL confirmarse o revertirse juntos. Un rechazo de negocio SHALL persistir su resultado y su respuesta sin cambiar saldo ni publicar cambios de saldo.

#### Scenario: Cada repetición válida registra otra respuesta
- **WHEN** se recibe dos veces el mismo comando válido
- **THEN** quedan dos respuestas con eventId distintos y el mismo sagaId, pero los efectos de stock ocurren como máximo una vez

#### Scenario: Fallo al registrar respuesta revierte la operación
- **WHEN** falla el registro durable de la respuesta de una reserva o liberación
- **THEN** no se confirman cambios de reserva, saldos, versiones ni eventos de saldo, no se modifica el pedido y el comando queda pendiente

#### Scenario: Fallo de evento de saldo revierte el checkout
- **WHEN** falla el registro de un cambio de saldo durante una reserva o liberación
- **THEN** no se confirman reserva, saldo, versión ni respuesta y el pedido queda sin cambios

### Requirement: Entrega confirmada y ordenada de respuestas

Las respuestas durables SHALL publicarse al menos una vez, con clave sagaId, sin adelantar otra respuesta pendiente anterior de esa compra. SHALL darse por publicadas solo tras confirmación del broker y conservar eventId, occurredAt y contenido en reintentos. Un fallo de publicación SHALL no repetir efectos de stock.

#### Scenario: Broker caído conserva la respuesta pendiente
- **WHEN** el broker no confirma una respuesta y después se recupera
- **THEN** se publica con idénticos eventId, occurredAt y contenido, sin modificar reserva, pedido ni stock

#### Scenario: Relays concurrentes mantienen el orden de respuestas
- **WHEN** dos publicadores compiten por respuestas consecutivas de una saga y la primera sigue pendiente o bloqueada
- **THEN** no publican la posterior antes que la primera y ambas usan la misma partición

### Requirement: Publicación de saldo también para el checkout

Cada cambio real de saldo por ReserveStock o ReleaseStock SHALL producir StockLevelChanged con saldo absoluto y versión siguiente, en las condiciones vigentes de publicación. Rechazos, marcas anticipadas y duplicados sin cambio de saldo SHALL no crear esos eventos ni incrementar la versión.

#### Scenario: Checkout conserva publicación de saldo por producto
- **WHEN** una compra reserva y después libera dos productos
- **THEN** cada producto publica el saldo tras reservar y tras liberar con versiones consecutivas y clave productId, sin modificar pedidos

### Requirement: Concurrencia segura de reservas de checkout

Comandos concurrentes de la misma saga SHALL aplicar sus efectos como una secuencia única y conservar una reserva. Compras distintas que compitan por productos SHALL no sobrepasar el saldo disponible ni aplicar reservas parciales. Un conflicto técnico de bloqueo SHALL reintentarse, no convertirse en insuficiencia o producto desconocido.

#### Scenario: Comandos concurrentes no duplican efectos
- **WHEN** dos reservas iguales o una reserva y su liberación compiten por la misma saga
- **THEN** queda una reserva y efectos equivalentes a uno de los órdenes válidos, con una respuesta por recepción confirmada y sin modificar pedidos

#### Scenario: Compras concurrentes respetan el saldo disponible
- **WHEN** dos compras compiten por las últimas unidades de los mismos productos
- **THEN** solo se confirman reservas completas dentro del saldo disponible; los rechazos no alteran pedidos ni el stock restante

### Requirement: Clasificación completa de fallos de comandos

El consumidor SHALL aplicar la clasificación de docs/events.md a toda la cadena causal, detectando ciclos: veneno prevalece sobre infraestructura y esta sobre inesperadas. Mensajes inválidos, contratos no soportados y conflictos de identidad SHALL ser veneno sin reintentos. Los rechazos de stock válidos SHALL producir respuesta, no DLT.

#### Scenario: Veneno no bloquea el siguiente comando válido
- **WHEN** llega JSON ilegible o un comando no soportado seguido de uno válido en su partición
- **THEN** el primero va al DLT sin reintentos ni cambios de pedido, reserva o stock, y el segundo se procesa tras confirmar el DLT

### Requirement: Presupuesto de reintentos por registro de comandos

Infraestructura SHALL reintentarse sin límite con esperas de 500 ms, factor 2 y máximo 30000 ms. Las inesperadas SHALL tener tres reintentos de 100, 200 y 400 ms por grupo, topic, partición y offset. Su presupuesto SHALL acumularse aunque cambie el fallo, sin consumirse ni reiniciarse durante fallos de infraestructura, y liberarse al completar o perder la asignación.

#### Scenario: Infraestructura caída mantiene pendiente el comando
- **WHEN** un comando sufre más de tres fallos admitidos de infraestructura antes de recuperarse
- **THEN** no va al DLT ni avanza su partición; cada intento fallido deja pedido y stock sin cambios, y al recuperarse confirma el efecto una sola vez

#### Scenario: Inesperadas acumulan tres reintentos por registro
- **WHEN** el mismo registro alterna inesperadas e infraestructura y alcanza cuatro inesperadas
- **THEN** las inesperadas esperan 100, 200 y 400 ms y luego van al DLT, sin reiniciar su presupuesto ni modificar pedido o stock por los intentos fallidos

### Requirement: Conservación confirmada de comandos en DLT

El DLT SHALL conservar clave, contenido recuperable, cabeceras de origen y partición. Si no confirma, el consumidor SHALL mantener el offset y los mensajes posteriores pendientes, reintentar sin límite con espera de infraestructura y conservar agotado el presupuesto de inesperadas. Un fallo del DLT SHALL no clasificarse como payload corrupto.

#### Scenario: DLT no confirmado impide adelantar el offset
- **WHEN** un veneno o una inesperada agotada no puede conservarse en el DLT
- **THEN** el offset y el siguiente comando permanecen pendientes, sin cambios de pedido ni stock
- **WHEN** el DLT confirma
- **THEN** conserva bytes o mensaje, clave, origen y partición, y el consumidor continúa sin otro presupuesto de procesamiento

## MODIFIED Requirements

### Requirement: Rollback del evento con el saldo
El saldo, su versión y su evento de cambio de saldo SHALL confirmarse o revertirse juntos. Si falla el registro de ese evento, SHALL revertirse la operación completa, incluidos sus efectos sobre el pedido. Un rechazo de negocio SHALL no registrar eventos de cambio de saldo; el rechazo de checkout SHALL conservar su respuesta durable.

#### Scenario: Fallo al registrar el evento revierte la reserva
- **WHEN** falla el registro durable del evento después de descontar stock al crear un pedido
- **THEN** revierte la creación del pedido, el saldo y la versión, y no queda un evento publicable de esa operación

#### Scenario: Fallo al registrar el evento revierte la liberación
- **WHEN** falla el registro durable del evento durante la liberación de una cancelación
- **THEN** ni la cancelación ni los saldos, versiones o eventos de la operación quedan confirmados

#### Scenario: Reserva de varias líneas fallida no deja eventos
- **WHEN** una reserva descuenta un primer producto y falla por insuficiencia en otro
- **THEN** todos los saldos y versiones conservan sus valores originales y no queda ningún evento de esa reserva
