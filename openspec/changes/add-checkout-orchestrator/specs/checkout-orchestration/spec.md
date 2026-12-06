# Spec Delta

## Purpose

Coordinar de forma durable el checkout de un pedido existente, confirmando conjuntamente su progreso, sus efectos locales y los mensajes a los participantes, sin sustituir todavía la API HTTP vigente.

## ADDED Requirements

### Requirement: Inicio sobre pedido pendiente e importe recibido

El coordinador SHALL iniciar una compra sobre un pedido PENDING existente, con sagaId, total y moneda ya fijados. SHALL tomar sus líneas del pedido, conservar el importe y solicitar una reserva correlacionada en RESERVING_STOCK. SHALL no consultar precios ni reservar en memoria. El inicio SHALL no conectarse todavía a la API HTTP.

#### Scenario: Inicio durable solicita una reserva
- **GIVEN** un pedido PENDING sin reserva previa
- **WHEN** se inicia su compra con identificador e importe válidos
- **THEN** devuelve el progreso RESERVING_STOCK, conserva el pedido y registra una sola solicitud durable de reserva con sus líneas y sagaId
- **AND** no modifica stock ni solicita cobro y conserva un plazo inicial de diez segundos

### Requirement: Unicidad e idempotencia del inicio

Un pedido SHALL tener como máximo una SAGA. Repetir sagaId, pedido, líneas, total y moneda compatibles SHALL devolver el progreso existente sin reiniciarlo ni repetir reserva. Reutilizar una identidad con otros datos o asignar otra SAGA al mismo pedido SHALL rechazarse sin modificar compra, pedido, stock ni mensajes.

#### Scenario: Inicio repetido devuelve el progreso existente
- **WHEN** se repite el inicio compatible de una compra, incluso después de avanzar o terminar
- **THEN** devuelve su progreso confirmado y no crea otra SAGA, reserva, evento ni mensaje
- **AND** pedido y stock permanecen sin cambios

#### Scenario: Inicio incompatible no altera la compra
- **WHEN** se reutiliza sagaId con otro pedido, líneas, total o moneda, o se pide otra SAGA para el mismo pedido
- **THEN** rechaza la solicitud sin sustituir ni crear progreso, sin mensajes y sin modificar pedido o stock

### Requirement: Validación previa al inicio durable

El inicio SHALL rechazar pedidos inexistentes o no PENDING y totales incompatibles con el cobro antes de persistir efectos. El total SHALL ser no negativo, no superar 99999999999999999.99 y tener como máximo dos decimales significativos. SHALL no redondear ni recalcular; ceros decimales adicionales SHALL no invalidar un valor exacto.

#### Scenario: Pedido inválido impide iniciar la compra
- **WHEN** el inicio nuevo referencia un pedido inexistente o no PENDING
- **THEN** rechaza la solicitud sin crear SAGA ni mensajes; pedido y stock no cambian

#### Scenario: Importe incompatible no deja progreso parcial
- **WHEN** el total es negativo, excede el máximo o contiene fracciones menores de un céntimo
- **THEN** rechaza el inicio sin redondear, crear SAGA ni mensajes y sin modificar pedido o stock

#### Scenario: Importes exactos de frontera se conservan
- **WHEN** se inicia una compra con total cero, 25.3000 o 99999999999999999.99 y moneda válida
- **THEN** conserva su valor exacto y el posterior comando de captura contiene el mismo total y moneda

### Requirement: Progreso durable completo

La persistencia SHALL conservar identidad, pedido, líneas, importe, moneda, política de cuatro plazos, estado, vencimiento, reintentos, motivo, paso de compensación y si se solicitó cobrar. Recuperar el progreso SHALL no emitir comandos por sí mismo. Guardar plazos SHALL no ejecutar vencimientos automáticamente.

#### Scenario: Recargar conserva todas las decisiones
- **WHEN** se guarda y recarga cada estado válido de una compra
- **THEN** conserva todos sus datos de decisión, incluidos ambos pasos atascados, sin nueva reserva, cobro ni compensación

### Requirement: Transacción única de progreso y efectos

Cada inicio o respuesta SHALL confirmar conjuntamente progreso, efectos locales sobre el pedido, sus eventos y comandos remotos durables. Un fallo SHALL revertir todos los efectos de esa operación y permitir repetirla desde el último progreso confirmado. SHALL no enviar mensajes remotos desde la transacción de aplicación.

#### Scenario: Fallo al encolar reserva revierte el inicio
- **WHEN** falla el registro de la solicitud de reserva al iniciar
- **THEN** no queda SAGA ni mensaje de esa operación y el pedido y el stock siguen como antes
- **AND** repetir el inicio puede registrar una sola reserva

#### Scenario: Fallo local o de mensajes revierte la respuesta
- **WHEN** falla el guardado del progreso, del pedido, de su evento o de un comando saliente al procesar una respuesta
- **THEN** no se confirma ningún efecto de esa transacción; pedido y stock conservan su estado previo y no se pierde el progreso anterior
- **AND** repetir la respuesta puede completar sus efectos una sola vez

### Requirement: Confirmación local después del cobro

Una aceptación de cobro durante CAPTURING_PAYMENT SHALL confirmar conjuntamente COMPLETED y pedido PAID, con un evento de confirmación que use el total fijado en la SAGA. SHALL no solicitar otra autorización, recalcular precios ni alterar stock. La confirmación local SHALL no introducir una espera remota ni una nueva decisión de negocio.

#### Scenario: Compra completada con Inventario real
- **GIVEN** un pedido PENDING y stock suficiente
- **WHEN** Inventario procesa la reserva por mensajes y llega una aceptación contractual del cobro
- **THEN** la compra termina COMPLETED, el pedido PAID y existe un solo evento de confirmación con su importe exacto
- **AND** el stock queda en el inicial menos las unidades compradas, sin segunda reserva ni otro cobro solicitado

### Requirement: Rechazo local con motivo conservado

Un rechazo de reserva SHALL confirmar FAILED y pedido REJECTED sin solicitar cobro ni liberación. Tras un rechazo de pago, el pedido SHALL seguir PENDING hasta confirmar la liberación. El motivo SHALL conservarse asociado al pedido en el progreso y su evento de rechazo, sin duplicarlo en los datos del pedido ni exponerlo aún por HTTP.

#### Scenario: Stock insuficiente termina el checkout
- **WHEN** Inventario rechaza por stock insuficiente la reserva completa
- **THEN** quedan FAILED y pedido REJECTED con motivo INSUFFICIENT_STOCK en progreso y evento
- **AND** conserva identidad y líneas del pedido; el stock no cambia y no se solicita cobro ni liberación

#### Scenario: Producto desconocido termina el checkout
- **WHEN** Inventario rechaza la reserva por producto desconocido
- **THEN** quedan FAILED y pedido REJECTED con motivo UNKNOWN_PRODUCT en progreso y evento
- **AND** conserva identidad y líneas del pedido; ningún stock cambia y no se solicita cobro ni liberación

#### Scenario: Pago rechazado libera antes de rechazar
- **GIVEN** una reserva real aceptada y una solicitud de cobro
- **WHEN** llega un rechazo contractual del pago
- **THEN** solicita liberar stock y mantiene PENDING hasta que Inventario confirma la liberación
- **AND** después queda FAILED, pedido REJECTED y evento con motivo PAYMENT_DECLINED, sin anulación de cobro
- **AND** conserva identidad, líneas y total; el stock vuelve al inicial sin unidades extra

### Requirement: Respuestas repetidas y tardías respetan el dominio

La integración SHALL respetar los guards del coordinador existente. Un duplicado fuera de estado SHALL no repetir efectos locales ni cobros. Una aceptación tardía de cobro SHALL no confirmar fuera de CAPTURING_PAYMENT; cuando corresponda reiterar su anulación, SHALL encolarla aunque el progreso no cambie, conservando la identidad económica.

#### Scenario: Respuesta duplicada no repite efectos
- **WHEN** se repite una reserva aceptada, un cobro confirmado o una liberación ya procesados
- **THEN** no duplica capturas, confirmaciones ni rechazos; pedido y stock conservan los efectos de la primera respuesta
- **AND** una aceptación duplicada de una compra COMPLETED no solicita anulación

#### Scenario: Cobro tardío reitera anulación sin confirmar
- **GIVEN** una compra que pidió cobrar y está RELEASING_STOCK, FAILED o COMPENSATION_STUCK
- **WHEN** llega una aceptación tardía del cobro
- **THEN** registra otra solicitud durable de anulación con la misma saga, sin cambiar estado, plazo, motivo o presupuesto
- **AND** no confirma ni vuelve a rechazar el pedido y no modifica stock

### Requirement: Respuestas concurrentes no pierden avances

Dos procesamientos que carguen la misma versión SHALL no sobrescribirse. Solo uno SHALL confirmar sus efectos; el perdedor SHALL revertirse como fallo transitorio, sin reintentos internos. La reentrega SHALL volver a cargar el progreso confirmado y aplicar sus guards, sin duplicar efectos ni enviar el conflicto a mensajes rechazados.

#### Scenario: Dos respuestas concurrentes conservan un único avance
- **GIVEN** dos transacciones que cargaron la misma versión en RESERVING_STOCK
- **WHEN** ambas procesan la aceptación de reserva y compiten al guardar
- **THEN** una confirma y la otra falla transitoriamente sin efectos parciales
- **AND** al reentregar la perdedora queda una sola solicitud de cobro y ningún mensaje rechazado por el conflicto; pedido y stock no cambian por esa repetición

### Requirement: Frontera de respuestas v1 estricta

La entrada SHALL validar las seis respuestas v1, sobre completo, UUID, instante con zona, payload, tipo, versión numérica y clave igual a sagaId, admitiendo campos adicionales. Un mensaje inválido SHALL conservarse como veneno sin respuesta de negocio. RESERVATION_CANCELLED SHALL traducirse a INVENTORY_TIMEOUT, sin ampliar el vocabulario interno.

#### Scenario: Seis respuestas válidas alcanzan el coordinador
- **WHEN** llegan las seis respuestas v1 válidas, incluidas variantes con campos adicionales
- **THEN** cada una conserva su sagaId y significado al entrar al coordinador, sin confiar en tipos del productor

#### Scenario: Respuesta inválida no modifica la compra
- **WHEN** falta un campo obligatorio o son inválidos el tipo, versión, UUID, fecha, payload, motivo o clave de la respuesta
- **THEN** se conserva sin reintentos en el destino de mensajes rechazados
- **AND** no crea SAGA, eventos ni comandos, y pedido y stock permanecen sin cambios

#### Scenario: Reserva cancelada se traduce sin ampliar motivos
- **WHEN** llega StockRejected con reason RESERVATION_CANCELLED
- **THEN** se entrega como INVENTORY_TIMEOUT y se ignora si ya no se esperaba la reserva
- **AND** ese rechazo tardío no modifica pedido, stock ni mensajes

### Requirement: Respuesta de compra inexistente es una anomalía

Una respuesta válida cuyo sagaId no exista SHALL conservarse como veneno sin reintentos. SHALL no crear progreso ni modificar pedido o stock. La persistencia del inicio SHALL preceder a la publicación de sus comandos, por lo que una respuesta legítima SHALL no adelantarse a la creación de su SAGA.

#### Scenario: Respuesta sin SAGA se conserva como anomalía
- **WHEN** llega una respuesta contractual válida para una compra inexistente
- **THEN** se conserva en el destino de mensajes rechazados sin reintentar el procesamiento ni crear SAGA
- **AND** pedido, stock, historial y comandos permanecen sin cambios

### Requirement: Comandos durables separados del historial

Los comandos remotos SHALL permanecer separados del historial de eventos del pedido. SHALL publicarse a inventory.checkout-commands o payments.checkout-commands según su destinatario, con clave sagaId, sobre v1 válido y sin datos personales. Capturar SHALL preservar importe y moneda exactos y rechazar un importe fuera del contrato antes de encolarlo.

#### Scenario: Comandos llegan al participante correcto
- **WHEN** se publican solicitudes de reserva, liberación, captura y anulación
- **THEN** llegan al canal contractual del participante con clave sagaId y mensaje v1 válido
- **AND** no aparecen como eventos del pedido ni cambian su historial

### Requirement: Relay ordenado y entrega al menos una vez

El publicador SHALL reclamar un lote acotado sin bloquear otros publicadores, no adelantar un comando pendiente anterior de la misma SAGA y esperar confirmación antes de marcarlo publicado. Un fallo SHALL dejarlo pendiente. Reenviar la misma solicitud SHALL conservar eventId, occurredAt y contenido; una nueva solicitud SHALL tener identidad nueva.

#### Scenario: Relays concurrentes no adelantan comandos de una SAGA
- **WHEN** dos publicadores reclaman comandos pendientes de varias compras
- **THEN** no publican simultáneamente el mismo registro ni adelantan un comando anterior pendiente de la misma SAGA
- **AND** las compras independientes pueden avanzar

#### Scenario: Fallo de envío o marcado conserva la identidad
- **WHEN** falla el envío o su confirmación, o falla el marcado después del envío confirmado
- **THEN** la solicitud sigue pendiente y se puede reenviar con eventId, fecha y contenido originales
- **AND** el reenvío no modifica pedido ni stock por sí mismo

### Requirement: Canal de respuestas propiedad del orquestador

ordering-service SHALL declarar ordering.checkout-replies y su DLT, ambos con seis particiones y sin compactación. Las respuestas SHALL retenerse siete días sin límite por tamaño. El consumidor SHALL usar el grupo checkout-orchestrator, comenzar en earliest, no confirmar automáticamente y no autocrear topics.

#### Scenario: Canal de respuestas y grupo quedan declarados
- **WHEN** arranca el orquestador contra un broker disponible
- **THEN** existen respuestas y DLT con seis particiones, el canal de respuestas conserva siete días y el grupo checkout-orchestrator consume con la política acordada

### Requirement: Política común de fallos y conservación confirmada

El consumidor SHALL aplicar la política común completa: veneno sin reintentos, infraestructura con espera exponencial hasta 30 s sin agotamiento, inesperadas con tres reintentos y conservación confirmada antes de avanzar. SHALL clasificar toda la cadena causal con prioridad veneno sobre infraestructura. El conflicto optimista SHALL ser infraestructura.

#### Scenario: Fallo transitorio conserva pendiente la respuesta
- **WHEN** el almacenamiento falla transitoriamente o aparece un conflicto optimista
- **THEN** mantiene pendiente la respuesta, reintenta sin agotamiento y no la envía al destino de mensajes rechazados
- **AND** no confirma efectos parciales sobre pedido, stock, progreso ni mensajes

#### Scenario: Inesperadas agotan presupuesto sin reiniciarlo
- **WHEN** un registro acumula cuatro fallos inesperados intercalados con fallos de infraestructura
- **THEN** solo concede tres reintentos inesperados de 100, 200 y 400 ms y después conserva el registro rechazado
- **AND** la indisponibilidad no consume ni reinicia ese presupuesto

#### Scenario: Destino de rechazos caído impide avanzar el offset
- **WHEN** falla la confirmación de conservación de un mensaje rechazado
- **THEN** mantiene pendiente el registro y su presupuesto, reintenta conservarlo sin límite y no adelanta el offset
- **AND** conserva clave, contenido recuperable, partición y cabeceras de origen

### Requirement: Alerta local solo tras confirmar el atasco

Una señal de compensación atascada SHALL producir un log ERROR estructurado tras commit con sagaId, orderId, paso y reintentos. Un rollback SHALL no generar ese log. El progreso COMPENSATION_STUCK SHALL ser la fuente durable; perder el log ante una caída SHALL no perder el atasco. SHALL no crear tabla ni contrato remoto de alertas.

#### Scenario: Atasco confirmado genera diagnóstico estructurado
- **WHEN** se confirma una transacción que solicita alertar de una compensación atascada
- **THEN** después del commit se registra ERROR con sagaId, orderId, paso y reintentos, sin datos personales

#### Scenario: Atasco revertido no genera alerta
- **WHEN** se revierte la transacción que solicitó la alerta
- **THEN** no se registra el ERROR y progreso, pedido, stock y mensajes conservan su estado anterior

### Requirement: Compatibilidad del flujo HTTP anterior

Este cambio SHALL conservar la creación HTTP 201 con reserva síncrona y la confirmación explícita HTTP 200 mediante autorización, incluido PAYING → PAID, sus cuerpos y permisos actuales. SHALL no iniciar automáticamente una SAGA por esas rutas ni cambiar su cancelación o sus consultas.

#### Scenario: Creación HTTP sigue reservando sin iniciar SAGA
- **WHEN** un cliente autorizado crea un pedido válido por POST /api/orders
- **THEN** responde HTTP 201 con el cuerpo y ETag actuales, sin Location, reserva una sola vez y no inicia SAGA

#### Scenario: Confirmación HTTP conserva la autorización anterior
- **WHEN** el propietario confirma un pedido PENDING por su ruta explícita y se autoriza el pago
- **THEN** responde HTTP 200 con el cuerpo y ETag actuales, conserva PAYING → PAID y no inicia SAGA ni captura por mensajes
- **AND** el stock previamente reservado no cambia
