# payments-checkout Specification

## Purpose
Permitir que Pagos participe de forma durable en el checkout mediante captura y anulación compensatoria, con efectos monetarios idempotentes y respuestas recuperables incluso ante mensajes repetidos o fuera de orden.

## Requirements

### Requirement: Canal de comandos y respuestas de Pagos

Pagos SHALL consumir CapturePayment y RefundPayment v1 de `payments.checkout-commands` con grupo `payments-checkout` y responder por `ordering.checkout-replies` con clave textual sagaId. Cada respuesta SHALL conservar el sobre contractual y un payload vacío, sin datos personales ni campos obligatorios nuevos.

#### Scenario: Comandos y respuestas conservan la correlación contractual
- **WHEN** se procesa un comando válido de captura o anulación
- **THEN** su respuesta lleva eventId UUID, tipo correspondiente, versión 1, occurredAt con zona, el mismo sagaId y payload vacío
- **AND** la clave de respuesta coincide con sagaId y no se añaden orderId ni datos personales al sobre

### Requirement: Identidad durable e importe exacto

Cada saga SHALL tener un único pago durable identificado por sagaId y asociado a un pedido. CapturePayment SHALL conservar total y moneda sin recalcular ni redondear, incluidos cero y el máximo contractual. La captura SHALL usar la clave `capture-{sagaId}`.

#### Scenario: Captura aprobada cobra el total fijado
- **WHEN** llega una captura nueva por 10.00 EUR con la configuración inicial
- **THEN** se registra exactamente un cobro por 10.00 EUR con clave capture-{sagaId}
- **AND** se responde PaymentCaptured y la identidad del pago coincide con sagaId

#### Scenario: Captura acepta cero y el máximo contractual
- **WHEN** llegan capturas nuevas por cero o 99999999999999999.99 y moneda válida
- **THEN** se conserva y cobra exactamente el importe recibido sin redondearlo
- **AND** cada captura responde PaymentCaptured con la configuración inicial

### Requirement: Captura rechazada sin efecto monetario

Una captura rechazada por la pasarela simulada SHALL conservar su resultado durable y responder PaymentDeclined sin cobrar. El participante SHALL no modificar el pedido ni el stock.

#### Scenario: Captura rechazada no cobra
- **WHEN** llega una captura nueva por 20.00 con la configuración inicial
- **THEN** se responde PaymentDeclined y queda registrado el rechazo sin cobro
- **AND** el pedido y el stock permanecen sin cambios

### Requirement: Captura repetida sin cobro duplicado

Una captura equivalente repetida, con igual o distinto eventId, SHALL no volver a invocar la captura de la pasarela ni duplicar el cobro. SHALL responder según el resultado durable, salvo que esté compensada o permanezca sin respuesta.

#### Scenario: Captura duplicada conserva un solo cobro
- **WHEN** se repite una captura aprobada con el mismo eventId y con otro eventId
- **THEN** sigue existiendo un único cobro y cada procesamiento responde PaymentCaptured
- **AND** se conserva el importe original sin una nueva llamada de captura

#### Scenario: Captura rechazada duplicada conserva el rechazo
- **WHEN** se repite una captura previamente rechazada
- **THEN** se responde PaymentDeclined sin nueva llamada de captura ni movimiento monetario
- **AND** el pedido y el stock permanecen sin cambios

### Requirement: Anulación idempotente sin rechazo por negocio

RefundPayment SHALL anular íntegramente un cobro existente con clave `refund-{sagaId}`, conservar el pago con estado y responder PaymentRefunded tras completar el efecto local. Si no hubo cobro, SHALL responder sin llamar a la pasarela. Una repetición SHALL responder igualmente sin otro movimiento. Ninguna regla de negocio SHALL impedir la compensación.

#### Scenario: Compensación normal anula el cobro
- **WHEN** se anula un pago capturado
- **THEN** se registra una sola anulación íntegra con clave refund-{sagaId} y se responde PaymentRefunded
- **AND** cobrado menos anulado vale cero y el pago permanece registrado

#### Scenario: Compensación duplicada responde sin otra anulación
- **WHEN** se repite una anulación completada con igual o distinto eventId
- **THEN** cada procesamiento responde PaymentRefunded y solo existe una anulación monetaria
- **AND** no se vuelve a llamar a la pasarela ni se borra el pago

#### Scenario: Compensación de un rechazo no llama a la pasarela
- **WHEN** llega una anulación para una captura rechazada
- **THEN** se conserva la marca de anulación y se responde PaymentRefunded sin llamar a la pasarela
- **AND** no existen cobros ni anulaciones monetarias

### Requirement: Anulación conmutativa con la captura

Una anulación anterior a la captura SHALL dejar una marca durable y responder PaymentRefunded aunque no exista cobro. Una captura posterior SHALL conservar esa marca, no llamar a la pasarela y responder PaymentDeclined, que en este caso significa «no se cobró porque ya estaba anulado».

#### Scenario: Compensación antes de la acción deja una marca
- **WHEN** llega RefundPayment antes de cualquier CapturePayment de la saga
- **THEN** queda un pago marcado como anulado y se responde PaymentRefunded
- **AND** no se llama a la pasarela ni se produce un movimiento monetario

#### Scenario: Acción tardía después de la compensación no cobra
- **GIVEN** una saga compensada antes de recibir su captura
- **WHEN** llega CapturePayment para el mismo pedido
- **THEN** se responde PaymentDeclined sin llamar a la pasarela ni cobrar
- **AND** se conserva la marca de anulación, y el pedido y el stock no cambian

#### Scenario: Captura repetida después de anular un cobro no lo recrea
- **WHEN** se repite CapturePayment después de capturar y anular esa saga
- **THEN** se responde PaymentDeclined sin nueva llamada a la pasarela
- **AND** el neto sigue siendo cero, y el pedido y el stock no cambian

### Requirement: Simulación configurable por importe
La pasarela externa simulada SHALL seleccionar por importe, mediante su contrato HTTP de captura, aprobación, rechazo, ausencia de respuesta o cobro sin respuesta. Los valores iniciales SHALL ser 10.00, 20.00, 30.00 y 40.00 respectivamente; los demás importes SHALL aprobarse. Los importes SHALL vivir en los stubs de la pasarela simulada y SHALL no alterar la configuración de autorizaciones HTTP.

#### Scenario: Configuración propia selecciona los cuatro comportamientos
- **WHEN** se usan los cuatro importes iniciales y un importe distinto
- **THEN** el participante produce aprobación, rechazo, ausencia de respuesta, cobro sin respuesta y aprobación respectivamente
- **AND** la selección es por igualdad numérica, no por escala decimal

### Requirement: Ausencia de respuesta no bloquea la compensación

Ambos modos sin respuesta SHALL guardar un resultado incierto, terminar de consumir sin respuesta de captura y permitir procesar comandos posteriores de la partición. Repetir la captura SHALL conservar ese resultado sin cobrar otra vez. No SHALL convertirse la ausencia de respuesta en PaymentDeclined ni en un fallo técnico reintentable.

#### Scenario: Sin respuesta permite anular sin llamar a la pasarela
- **WHEN** se captura por 30.00 con la configuración inicial y después se anula
- **THEN** la captura queda consumida sin respuesta ni cobro y la anulación responde PaymentRefunded
- **AND** no se llama a la pasarela para anular ni existe movimiento monetario

#### Scenario: Cobro sin respuesta puede compensarse
- **WHEN** se captura por 40.00 con la configuración inicial y después se anula
- **THEN** la captura queda consumida sin respuesta y con exactamente un cobro durable
- **AND** la anulación usa refund-{sagaId}, responde PaymentRefunded y deja neto cero

#### Scenario: Captura incierta duplicada mantiene el silencio
- **WHEN** se repite una captura de cualquiera de los dos modos sin respuesta antes de anular
- **THEN** no se emite respuesta de captura ni se invoca otra captura
- **AND** no cambia el número de movimientos y puede consumirse el siguiente comando

### Requirement: Persistencia frente a reinicios y concurrencia

Pagos y movimientos simulados SHALL sobrevivir a reinicios. Capturas y anulaciones concurrentes de una saga SHALL serializarse sin duplicar movimientos: si gana la anulación anticipada no hay cobro; si gana la captura, la anulación deja neto cero.

#### Scenario: Reinicio conserva la idempotencia y la compensación
- **WHEN** se recuperan desde almacenamiento un pago capturado sin respuesta y sus movimientos
- **THEN** repetir la captura no vuelve a cobrar y anular deja neto cero con una sola anulación

#### Scenario: Capturas y anulaciones concurrentes conservan el neto
- **WHEN** se procesan capturas equivalentes y anulaciones concurrentes de una saga
- **THEN** existe a lo sumo un cobro y una anulación, y el neto final es cero
- **AND** el estado final impide capturas posteriores

### Requirement: Rechazo de comandos inválidos o incompatibles

El consumidor SHALL rechazar como veneno un sobre, clave o payload incompatibles con los contratos v1, así como la reutilización de una saga con otro pedido, total o moneda. SHALL aceptar campos adicionales. El rechazo SHALL conservar el pago original y enviarse al canal de fallos sin efecto monetario ni respuesta de negocio.

#### Scenario: Comando inválido va al DLT sin cambios
- **WHEN** llega JSON ilegible, tipo o versión no admitidos, clave distinta de sagaId o un campo requerido inválido
- **THEN** el registro se conserva en payments.checkout-commands-dlt sin reintentos de procesamiento
- **AND** no cambian pago, movimientos, pedido ni stock, ni se produce respuesta de negocio

#### Scenario: Saga con datos distintos conserva el pago original
- **WHEN** se reutiliza una saga con otro pedido, o se cambia su total o moneda ya fijados
- **THEN** el registro va al DLT sin alterar el pago ni sus movimientos y sin respuesta de negocio
- **AND** el pedido y el stock permanecen sin cambios

#### Scenario: Campos adicionales no impiden procesar un comando válido
- **WHEN** un comando válido incorpora campos adicionales en el sobre o payload
- **THEN** se procesa con la misma semántica y correlación que sin esos campos

### Requirement: Estado y respuesta durable atómicos

Cada comando SHALL guardar el pago, sus efectos monetarios locales y la respuesta pendiente en una sola operación atómica. En modos sin respuesta SHALL guardar estado y efectos sin respuesta pendiente. Un fallo de almacenamiento SHALL revertir toda la operación y mantener el comando pendiente de consumo.

#### Scenario: Fallo de persistencia revierte pago y respuesta
- **WHEN** falla el guardado de una captura o anulación después de intentar registrar sus efectos
- **THEN** estado, movimientos y respuestas pendientes permanecen como antes
- **AND** el comando no se confirma y puede procesarse después sin duplicar dinero

### Requirement: Respuestas recuperables y ordenadas por saga

Las respuestas SHALL publicarse desde almacenamiento durable, al menos una vez y en orden por saga, conservando eventId, occurredAt, contenido y clave en los reenvíos. No SHALL marcarse una respuesta como publicada antes de la confirmación del destino ni adelantarse a otra anterior pendiente de la misma saga.

#### Scenario: Destino caído conserva la respuesta pendiente
- **WHEN** no se puede confirmar el envío de una respuesta
- **THEN** permanece pendiente sin cambiar el pago ni sus movimientos
- **AND** al recuperarse el destino se publica con su identidad y contenido originales

#### Scenario: Fallo posterior al envío permite reenviar la misma respuesta
- **WHEN** se confirma el envío pero falla el guardado de su publicación
- **THEN** el reenvío conserva eventId, occurredAt, contenido y clave sagaId
- **AND** no se repite ningún movimiento monetario

#### Scenario: Publicadores concurrentes respetan el orden de la saga
- **WHEN** dos publicadores reclaman respuestas pendientes consecutivas de la misma saga
- **THEN** ninguna respuesta posterior se publica antes de confirmar la anterior
- **AND** las respuestas conservan la misma partición y clave sagaId

### Requirement: Declaración de canales bajo su propietario

Pagos SHALL declarar payments.checkout-commands con seis particiones, retención de siete días, sin límite por tamaño y sin compactación, y su DLT con seis particiones y sin compactación. SHALL no declarar ordering.checkout-replies en producción; ese canal pertenece al orquestador.

#### Scenario: Canales declarados respetan su propietario y configuración
- **WHEN** arranca Pagos y se inspeccionan sus declaraciones
- **THEN** declara solo su canal de comandos y DLT con la configuración acordada
- **AND** las pruebas crean ordering.checkout-replies desde su preparación común, no desde producción

### Requirement: Clasificación causal de fallos del consumidor

El consumidor SHALL aplicar la política completa de docs/events.md: recorrer causas con detección de ciclos, prioridad global veneno sobre infraestructura admitida sobre inesperadas, sin clasificar por texto ni suppressed. SHALL conservar explícitamente los venenos comunes y añadir su rechazo contractual local.

#### Scenario: Veneno prevalece sobre infraestructura envuelta
- **WHEN** una cadena causal contiene un rechazo contractual y un fallo de infraestructura
- **THEN** se conserva el registro en el DLT sin reintentos de procesamiento
- **AND** el pedido y el stock permanecen sin cambios

#### Scenario: Infraestructura admitida se reintenta sin agotamiento
- **WHEN** falla el procesamiento por infraestructura admitida, incluso envuelta
- **THEN** se reintenta a 500, 1000, 2000, 4000, 8000, 16000 y 30000 ms, continuando a 30000 ms sin DLT
- **AND** no se consume ni reinicia el presupuesto de inesperadas

### Requirement: Presupuesto de inesperadas por registro

Cada registro SHALL tener tres reintentos de inesperadas a 100, 200 y 400 ms, seguidos de DLT al cuarto fallo. El presupuesto SHALL aislarse por consumidor, topic, partición y offset, acumularse aunque cambie el fallo y liberarse al completar, recuperar o perder la asignación o el hilo.

#### Scenario: Inesperadas alternadas conservan el presupuesto del registro
- **WHEN** un registro alterna fallos inesperados con infraestructura admitida
- **THEN** conserva sus tres reintentos de inesperadas y al cuarto fallo inesperado intenta el DLT
- **AND** otros registros y consumidores mantienen presupuestos independientes

#### Scenario: Fin de procesamiento libera el presupuesto en memoria
- **WHEN** un registro termina, se conserva en el DLT o se pierde su asignación o hilo
- **THEN** se elimina su seguimiento pendiente
- **AND** una nueva asignación puede comenzar con presupuesto nuevo, sin promesa de conteo global entre reinicios

### Requirement: Entrega confirmada al DLT

La recuperación SHALL conservar clave, contenido recuperable, cabeceras de origen y partición en payments.checkout-commands-dlt, admitiendo bytes ilegibles y mensajes deserializados. Si el DLT no confirma, SHALL no avanzar el offset y reintentar su conservación sin límite, con espera de infraestructura y sin reiniciar el presupuesto agotado.

#### Scenario: DLT conserva bytes y metadatos de origen
- **WHEN** se recupera un registro ilegible o rechazado
- **THEN** su DLT contiene la clave, bytes o contenido recuperable y cabeceras de origen en la misma partición
- **AND** el offset avanza solo después de confirmar esa conservación

#### Scenario: DLT indisponible mantiene el registro y el presupuesto
- **WHEN** el DLT no confirma un veneno o una inesperada agotada
- **THEN** el registro sigue pendiente y se reintenta conservarlo con espera creciente de hasta 30000 ms
- **AND** no se reinicia el presupuesto ni se clasifica el fallo de envío como payload corrupto

### Requirement: Llamada a la pasarela fuera de la transacción

La captura y la devolución SHALL llamar a la pasarela fuera de cualquier transacción de base de datos: primero se fija el pago en captura en curso, después se llama a la pasarela sin retener conexión, y por último se guardan el resultado y la respuesta pendiente. Una pasarela lenta SHALL no retener una conexión en transacción.

#### Scenario: La pasarela lenta no retiene la conexión
- **WHEN** la pasarela tarda en responder a una captura
- **THEN** la conexión de base de datos no queda retenida en transacción durante la espera
- **AND** el pago queda marcado en captura en curso antes de llamar a la pasarela

### Requirement: Captura en curso recuperable sin doble cobro

Si el proceso cae entre fijar la captura en curso y guardar el resultado, un reenvío del comando SHALL retomar la llamada con la misma clave `capture-{sagaId}` y no cobrar dos veces. Un 200 posterior con la misma clave SHALL ser definitivo.

#### Scenario: Reenvío del comando no cobra dos veces
- **WHEN** el proceso cae después de fijar la captura en curso y se reenvía el comando
- **THEN** la captura retoma la llamada con la misma clave y queda un único cargo
- **AND** no se duplica el movimiento monetario ni la respuesta

### Requirement: Respuesta de pasarela no disponible o capacidad excedida

Cuando la captura no se cobra por pasarela no disponible o por capacidad excedida, Pagos SHALL conservar el resultado durable y responder con una respuesta de indisponibilidad que lleva el motivo, sin cobrar. El participante SHALL no modificar el pedido ni el stock.

#### Scenario: Pasarela no disponible responde sin cobrar
- **WHEN** la captura falla por pasarela no disponible
- **THEN** se responde con motivo de pasarela no disponible y queda registrado que no se cobró
- **AND** el pedido y el stock permanecen sin cambios

#### Scenario: Capacidad excedida responde sin cobrar
- **WHEN** la captura falla por capacidad excedida
- **THEN** se responde con motivo de capacidad excedida y queda registrado que no se cobró
- **AND** el pedido y el stock permanecen sin cambios

### Requirement: Indisponibilidad repetida conserva su respuesta

Una captura por indisponibilidad repetida SHALL responder igualmente con su motivo durable sin nueva llamada a la pasarela, del mismo modo que una captura aprobada o rechazada repetida.

#### Scenario: Captura indisponible duplicada conserva el motivo
- **WHEN** se repite una captura previamente respondida por pasarela no disponible
- **THEN** se responde con el mismo motivo sin nueva llamada a la pasarela ni movimiento monetario
- **AND** el pedido y el stock permanecen sin cambios

### Requirement: Anulación de un pago no cobrado por indisponibilidad

RefundPayment sobre un pago no cobrado por pasarela no disponible o capacidad excedida SHALL responder sin llamar a la pasarela, conservando que no hubo cobro.

#### Scenario: Anulación de un pago no disponible no llama a la pasarela
- **WHEN** llega una anulación para un pago no cobrado por pasarela no disponible
- **THEN** se responde sin llamar a la pasarela ni producir movimiento monetario
- **AND** el pedido y el stock permanecen sin cambios

### Requirement: Devolución con fallo de pasarela sin reintento en el consumidor

Un fallo pasajero de la pasarela al devolver (circuito abierto, límite de concurrencia lleno, timeout o 5xx) SHALL confirmar el comando sin emitir respuesta de anulación ni reintentarlo en el consumidor. El pago SHALL quedar en REFUNDING y el coordinador SHALL reenviar RefundPayment al vencer el plazo de devolución, retomando la llamada con la misma clave `refund-{sagaId}`. El fallo SHALL no ir al canal de fallos ni bloquear el consumo de otros comandos.

#### Scenario: Devolución fallida queda en REFUNDING sin responder
- **WHEN** la devolución falla por circuito abierto, límite de concurrencia lleno, timeout o 5xx
- **THEN** el comando se confirma sin emitir respuesta de anulación y el pago queda en REFUNDING
- **AND** no va al canal de fallos ni se reintenta en el consumidor

#### Scenario: Devolución reenviada retoma la llamada con la misma clave
- **WHEN** el pago está en REFUNDING y se reenvía RefundPayment para la misma saga
- **THEN** retoma la llamada de devolución con la clave `refund-{sagaId}`
- **AND** queda una sola devolución registrada en la pasarela

#### Scenario: Devolución fallida no bloquea el siguiente cobro
- **GIVEN** el circuito de la pasarela está abierto
- **WHEN** una devolución falla y a continuación llega un CapturePayment de otra saga
- **THEN** la captura se procesa respondiendo PaymentUnavailable en menos de un segundo, sin esperar a la devolución
- **AND** el pedido y el stock permanecen sin cambios

### Requirement: Devolución absorbida deja rastro y rechazo 4xx no se absorbe

Al absorber un fallo pasajero, Payments SHALL registrar un WARN con el `sagaId` y la causa, sin cuerpo remoto ni datos personales. Un rechazo 4xx de la pasarela al devolver NO SHALL absorberse: SHALL seguir la política de fallos inesperados del consumidor.

#### Scenario: Devolución absorbida registra el aviso
- **WHEN** la devolución se absorbe y el pago queda en REFUNDING
- **THEN** se registra un WARN con el `sagaId` y la causa del fallo

#### Scenario: Devolución rechazada con 4xx no se absorbe
- **WHEN** la pasarela rechaza la devolución con un 4xx
- **THEN** el fallo no se trata como pasajero y sigue la política de inesperados del consumidor
- **AND** el pago queda en REFUNDING esperando el reenvío del coordinador
