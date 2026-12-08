# checkout-orchestration Specification

## Purpose
Coordinar de forma durable el checkout de un pedido existente, confirmando conjuntamente su progreso, sus efectos locales y los mensajes a los participantes, sin sustituir todavía la API HTTP vigente.

## Requirements

### Requirement: Inicio sobre pedido pendiente e importe recibido
El coordinador SHALL iniciar una compra sobre PENDING existente con sagaId, total y moneda fijados, tomar sus líneas y registrar una reserva en RESERVING_STOCK. SHALL no consultar precios ni reservar en memoria. La creación HTTP SHALL invocarlo en la misma transacción que crea el pedido y su evento; el caso de uso interno SHALL seguir admitiendo ids de pedido y compra distintos.

#### Scenario: Inicio durable solicita una reserva
- **GIVEN** un pedido PENDING sin reserva previa e importe válido
- **WHEN** se inicia su compra mediante el caso de uso interno o como parte de POST `/api/orders`
- **THEN** conserva RESERVING_STOCK, una solicitud durable de reserva con sus líneas y sagaId y el plazo inicial de diez segundos
- **AND** el inicio no modifica stock ni solicita cobro; la variante HTTP responde 202 con Location, sin esperar al participante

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

La persistencia SHALL conservar identidad, pedido, líneas, importe, moneda, política de cuatro plazos, estado, vencimiento, reintentos, motivo, paso de compensación y si se solicitó cobrar. Recuperar el progreso SHALL no emitir comandos por sí mismo. Guardar plazos SHALL no ejecutar vencimientos por sí mismo; un disparador independiente SHALL procesarlos cuando corresponda.

#### Scenario: Recargar conserva todas las decisiones
- **WHEN** se guarda y recarga cada estado válido de una compra
- **THEN** conserva todos sus datos de decisión, incluidos ambos pasos atascados, sin nueva reserva, cobro ni compensación

### Requirement: Transacción única de progreso y efectos

Cada inicio, respuesta, timeout o relanzamiento SHALL confirmar conjuntamente progreso, historial de pasos aceptados, efectos locales sobre el pedido, sus eventos y comandos remotos durables. Un fallo SHALL revertir todos los efectos de esa operación y permitir repetirla desde el último progreso confirmado. SHALL no enviar mensajes remotos desde la transacción de aplicación.

#### Scenario: Fallo al encolar reserva revierte el inicio
- **WHEN** falla el registro de la solicitud de reserva al iniciar
- **THEN** no queda SAGA ni mensaje de esa operación y el pedido y el stock siguen como antes
- **AND** repetir el inicio puede registrar una sola reserva y un solo inicio de progreso

#### Scenario: Fallo local o de mensajes revierte la respuesta
- **WHEN** falla el guardado del progreso, del pedido, de su evento, de los pasos del historial o de un comando saliente al procesar una respuesta
- **THEN** no se confirma ningún efecto de esa transacción; pedido y stock conservan su estado previo y no se pierde el progreso anterior
- **AND** repetir la respuesta puede completar sus efectos una sola vez

### Requirement: Confirmación local después del cobro

Una aceptación de cobro durante CAPTURING_PAYMENT SHALL confirmar conjuntamente ISSUING_INVOICE y pedido PAID, con un evento de confirmación que use el total fijado en la SAGA, y encolar la solicitud de factura. SHALL no solicitar otra autorización, recalcular precios ni alterar stock. La espera de factura SHALL no introducir una nueva decisión de negocio.

#### Scenario: Compra completada con Inventario real
- **GIVEN** un pedido PENDING y stock suficiente
- **WHEN** Inventario procesa la reserva por mensajes, llega una aceptación contractual del cobro y después la respuesta de factura emitida
- **THEN** la compra pasa a ISSUING_INVOICE con el pedido PAID y una solicitud de factura, y después termina COMPLETED con una factura emitida y un solo evento de confirmación con su importe exacto
- **AND** el stock queda en el inicial menos las unidades compradas, sin segunda reserva ni otro cobro solicitado

### Requirement: Rechazo local con motivo conservado

Un rechazo de reserva SHALL confirmar FAILED y pedido REJECTED sin solicitar cobro ni liberación. Tras un rechazo de pago, el pedido SHALL seguir PENDING hasta confirmar la liberación. El motivo SHALL conservarse asociado al pedido en el progreso y su evento de rechazo, sin duplicarlo en los datos de escritura del pedido; su lectura HTTP SHALL proceder de las vistas.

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

Dos respuestas o una respuesta y un timeout que carguen la misma versión SHALL no sobrescribirse: solo uno SHALL confirmar efectos. El perdedor SHALL revertirse como fallo transitorio sin reintentos internos. La respuesta SHALL reentregarse según la política común; el timeout SHALL reevaluarse en otra pasada si sigue vencido. Una candidatura obsoleta SHALL descartarse sin efectos si ya no corresponde.

#### Scenario: Dos respuestas concurrentes conservan un único avance
- **GIVEN** dos transacciones que cargaron la misma versión en RESERVING_STOCK
- **WHEN** ambas procesan la aceptación de reserva y compiten al guardar
- **THEN** una confirma y la otra falla transitoriamente sin efectos parciales
- **AND** al reentregar la perdedora queda una sola solicitud de cobro y ningún mensaje rechazado por el conflicto; pedido y stock no cambian por esa repetición

### Requirement: Frontera de respuestas v1 estricta

La entrada SHALL validar las siete respuestas v1, sobre completo, UUID, instante con zona, payload, tipo, versión numérica y clave igual a sagaId, admitiendo campos adicionales. Un mensaje inválido SHALL conservarse como veneno sin respuesta de negocio. RESERVATION_CANCELLED SHALL traducirse a INVENTORY_TIMEOUT, sin ampliar el vocabulario interno.

#### Scenario: Seis respuestas válidas alcanzan el coordinador
- **WHEN** llegan las seis respuestas v1 válidas, incluidas variantes con campos adicionales
- **THEN** cada una conserva su sagaId y significado al entrar al coordinador, sin confiar en tipos del productor

#### Scenario: Respuesta de factura emitida válida alcanza el coordinador
- **WHEN** llega una respuesta v1 de factura emitida válida, también con campos adicionales
- **THEN** conserva su sagaId y significado al entrar al coordinador, sin confiar en tipos del productor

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

Los comandos remotos SHALL permanecer separados del historial de eventos del pedido. SHALL publicarse a `inventory.checkout-commands`, `payments.checkout-commands` o `billing.checkout-commands` según su destinatario, con clave sagaId, sobre v1 válido y sin datos personales. Capturar y facturar SHALL preservar importe y moneda exactos y rechazar un importe fuera del contrato antes de encolarlo.

#### Scenario: Comandos llegan al participante correcto
- **WHEN** se publican solicitudes de reserva, liberación, captura, anulación y factura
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

### Requirement: Disparo periódico de vencimientos

Pedidos SHALL buscar compras vencidas en pasadas acotadas y procesarlas con el reloj inyectado, incluyendo el instante exacto de vencimiento. SHALL excluir compras sin plazo. La cadencia SHALL ser configurable independientemente de los cuatro plazos; cada compra SHALL conservar su política persistida y renovar los plazos desde el procesamiento, no desde el vencimiento anterior.

#### Scenario: Pasada procesa solo compras vencidas
- **GIVEN** compras con plazo anterior, igual y posterior al instante observado
- **WHEN** se ejecuta una pasada de vencimientos
- **THEN** solo las dos primeras producen la compensación correspondiente y un único avance durable por compra
- **AND** la compra futura conserva progreso, pedido, stock y mensajes sin cambios

#### Scenario: Compras sin plazo no se relanzan automáticamente
- **GIVEN** compras COMPLETED, FAILED y COMPENSATION_STUCK sin vencimiento
- **WHEN** se ejecutan varias pasadas con el reloj adelantado
- **THEN** no se repiten compensaciones, alertas ni eventos
- **AND** progreso, pedidos y stock permanecen sin cambios

#### Scenario: Cadencia independiente conserva la política de cada compra
- **GIVEN** una compra iniciada con sus cuatro plazos y una configuración posterior diferente
- **WHEN** se cambia la cadencia del disparador y se procesa su siguiente vencimiento
- **THEN** la compra mantiene sus plazos persistidos y el nuevo vencimiento parte del instante de procesamiento
- **AND** las nuevas compras usan los plazos configurados sin que la cadencia sustituya ninguno

### Requirement: Timeout de reserva integrado

Al vencer la espera de reserva, Pedidos SHALL registrar una liberación durable con motivo INVENTORY_TIMEOUT, sin solicitar cobro ni rechazar prematuramente. SHALL conservar PENDING hasta la confirmación de liberación y después confirmar FAILED, REJECTED y un único evento de rechazo con ese motivo, conservando identidad y líneas.

#### Scenario: Reserva sin respuesta termina rechazada tras liberar
- **GIVEN** una compra en RESERVING_STOCK sin respuesta recibida
- **WHEN** vence su plazo, se procesa la pasada y el participante confirma la liberación
- **THEN** primero solicita liberar y mantiene PENDING; después quedan FAILED y REJECTED con motivo INVENTORY_TIMEOUT
- **AND** conserva identidad, líneas e importe, no solicita cobro y el stock queda como antes de la compra, sin unidades extra

### Requirement: Timeout de cobro integrado

Al vencer la espera de cobro, Pedidos SHALL solicitar anular con la identidad económica existente, sin asumir si se cobró. SHALL esperar confirmación de anulación antes de liberar y confirmación de liberación antes de rechazar con PAYMENT_TIMEOUT. Una aceptación tardía SHALL no confirmar; si ya se espera la anulación no añade otra, y en liberación, fallo o atasco SHALL reiterarla si se pidió cobrar.

#### Scenario: Cobro incierto se anula antes de liberar y rechazar
- **GIVEN** una reserva aceptada y un cobro realizado sin respuesta
- **WHEN** vence la espera de cobro y se reciben las confirmaciones de anulación y liberación
- **THEN** registra primero la anulación y solo tras confirmarla solicita liberar; después quedan FAILED y REJECTED con un solo evento de motivo PAYMENT_TIMEOUT
- **AND** conserva identidad, líneas e importe; el stock vuelve al inicial sin unidades extra y la anulación repetida no duplica movimientos monetarios

#### Scenario: Cobro tardío durante la anulación mantiene la compensación pendiente
- **GIVEN** una compra que pasó a REFUNDING_PAYMENT por timeout
- **WHEN** llega una aceptación tardía del cobro
- **THEN** no avanza, no confirma y conserva la solicitud durable de anulación ya registrada, sin otra solicitud ni cambio de presupuesto
- **AND** el pedido sigue PENDING y el stock sigue reservado hasta completar las compensaciones

#### Scenario: Cobro tardío después del timeout reitera la anulación
- **GIVEN** una compra que pidió cobrar y llegó por timeout a RELEASING_STOCK, FAILED o COMPENSATION_STUCK
- **WHEN** recibe una aceptación tardía del cobro
- **THEN** registra otra anulación con la misma identidad económica, sin confirmar, repetir rechazo ni cambiar estado, motivo, plazo o presupuesto
- **AND** pedido y stock permanecen sin cambios por esa respuesta

### Requirement: Agotamiento durable de compensaciones sin respuesta

Cada compensación SHALL admitir su envío inicial y tres reintentos por vencimiento. Al vencer el cuarto envío sin respuesta SHALL conservar COMPENSATION_STUCK sin plazo, motivo y paso, y alertar solo tras confirmar. SHALL no tratar el atasco como terminal, rechazar aún el pedido ni continuar reintentando automáticamente. La confirmación tardía del paso atascado SHALL permitir continuar.

#### Scenario: Compensación sin respuesta agota tres reintentos y alerta
- **GIVEN** una compra esperando anulación o liberación sin respuesta
- **WHEN** el disparador procesa sucesivamente los vencimientos del envío inicial y sus tres reintentos
- **THEN** hay exactamente cuatro solicitudes del paso y queda COMPENSATION_STUCK con tres reintentos, motivo y paso conservados y sin plazo
- **AND** después del commit existe una alerta ERROR con sagaId, orderId, paso y reintentos, sin datos personales
- **AND** el pedido sigue PENDING y el disparador no modifica stock ni emite un quinto envío o nuevas alertas en pasadas posteriores

#### Scenario: Respuesta tardía del paso atascado permite continuar
- **GIVEN** una compra atascada después de agotar los reintentos automáticos
- **WHEN** llega la confirmación del paso conservado
- **THEN** si era anulación inicia liberación con presupuesto nuevo; si era liberación termina FAILED y rechaza una sola vez con el motivo conservado
- **AND** el pedido conserva identidad y líneas, permanece PENDING hasta confirmar la liberación y el stock queda restituido al completarla

### Requirement: Exclusión e independencia entre compras vencidas

Dos ejecuciones SHALL no aplicar simultáneamente el mismo vencimiento ni duplicar sus efectos. Cada compra SHALL confirmar o revertir de forma independiente. Un fallo de almacenamiento o conflicto de una compra SHALL dejarla disponible para otra pasada sin consumir reintentos de compensación y SHALL no impedir procesar las otras candidatas de la pasada.

#### Scenario: Dos pasadas concurrentes procesan cada vencimiento una vez
- **GIVEN** varias compras vencidas y dos ejecuciones solapadas
- **WHEN** ambas intentan procesarlas
- **THEN** cada vencimiento confirma un solo avance y una sola solicitud de compensación
- **AND** una compra ya reclamada no bloquea el procesamiento de otra y no se repiten efectos sobre pedido o stock

#### Scenario: Fallo de una compra no revierte las demás
- **GIVEN** varias compras vencidas, con un fallo de almacenamiento dirigido a una de ellas
- **WHEN** se ejecuta una pasada
- **THEN** las demás confirman sus avances y comandos mientras la fallida conserva versión, plazo y presupuesto anteriores sin efectos parciales
- **AND** pedido y stock de la fallida permanecen sin cambios y otra pasada tras recuperarse puede procesarla una sola vez

### Requirement: Carreras de respuestas y vencimientos integradas

Una respuesta concurrente con el disparador SHALL respetar la versión confirmada y los guards del progreso vigente. El conflicto SHALL no convertirse en rechazo de negocio ni mensaje veneno. La ausencia de conflicto técnico SHALL no autorizar procesar una candidatura que ya dejó de estar vencida.

#### Scenario: Respuesta gana antes de reclamar el vencimiento
- **GIVEN** una candidatura vencida cuya respuesta confirma un avance antes de ser reclamada
- **WHEN** el disparador reevalúa esa candidatura y el nuevo plazo aún no vence o ya no hay plazo
- **THEN** no compensa el paso anterior ni cambia versión, pedido, stock o mensajes

#### Scenario: Timeout gana frente a una respuesta con versión antigua
- **GIVEN** una respuesta que cargó la versión anterior y un timeout que confirma primero
- **WHEN** la respuesta intenta guardar y después se reentrega
- **THEN** el primer intento revierte por conflicto transitorio y la reentrega aplica los guards sin confirmar indebidamente ni duplicar efectos
- **AND** la compensación durable no se pierde y el conflicto no envía la respuesta al destino de mensajes rechazados

### Requirement: Rollback de timeout conserva su elegibilidad

Un fallo al guardar progreso o comandos de un timeout SHALL revertir toda su operación y liberar su reclamación. SHALL conservar el vencimiento y presupuesto previos para reevaluarlos sin pérdida de efectos. Un fallo técnico SHALL no contarse como un reintento de compensación confirmado.

#### Scenario: Fallo al guardar o encolar timeout revierte su avance
- **WHEN** falla el guardado del progreso o de los comandos durante un timeout
- **THEN** progreso, versión, plazo, contador y mensajes quedan como antes y la compra sigue elegible
- **AND** pedido y stock permanecen sin cambios; la siguiente pasada tras recuperarse confirma una sola compensación

### Requirement: Pasos de compra observables y correlacionados

La compra SHALL registrar su inicio y cada avance aceptado con paso, identidad de pedido y SAGA, estado posterior, versión de SAGA y fecha de decisión. SHALL registrar motivo, compensación, reintentos y plazo cuando correspondan. SHALL no cambiar por ello la versión o ETag del pedido ni fabricar PAYING.

#### Scenario: Compra completada conserva reserva cobro y confirmación
- **WHEN** una compra nueva acepta reserva y cobro y recibe la factura emitida
- **THEN** su historia durable ordenada contiene OrderPlaced, inicio de compra, STOCK_RESERVED, PAYMENT_CAPTURED, INVOICE_REQUESTED, OrderConfirmed e INVOICE_ISSUED
- **AND** el estado de SAGA registrado tras el cobro es ISSUING_INVOICE, con INVOICE_REQUESTED como paso de la solicitud, y tras la factura es COMPLETED; el pedido conserva sus versiones de creación 1 y confirmación 2
- **AND** registrar la historia no añade reservas, capturas ni facturas ni modifica stock por sí mismo

#### Scenario: Fallos y recuperación conservan cada paso y su motivo
- **WHEN** se recorren rechazo de reserva, rechazo de pago, ambos timeouts, confirmaciones de compensación, reintentos automáticos, atasco y relanzamiento
- **THEN** cada avance registra el paso correspondiente y el estado posterior, sin presentar un timeout como rechazo definitivo del participante
- **AND** el comienzo de cada compensación queda registrado y el motivo original se conserva hasta el rechazo final
- **AND** la instrumentación no cambia pedidos o stock más allá de los efectos del flujo existente

### Requirement: Historia sin avances ficticios

Repetir un inicio compatible o una respuesta ignorada por el estado, procesar un timeout no elegible o reconstruir el progreso SHALL no crear entradas ni consumir versión de SAGA. Las excepciones existentes de cobro tardío SHALL conservar sus comandos idempotentes; si no cambia el progreso SHALL no inventarse un avance ni confirmación.

#### Scenario: Duplicados y no ops no añaden progreso
- **WHEN** se repiten inicio, reserva, cobro completado o liberación ya aplicados, o se procesa un timeout no vencido
- **THEN** el historial y versiones quedan idénticos; no aparecen nuevos comandos por esos no-ops ni efectos sobre pedido o stock
- **AND** extraer los eventos pendientes una segunda vez o recargar el progreso entrega una colección vacía

#### Scenario: Cobro tardío conserva la anulación sin avance ficticio
- **GIVEN** una compra que pidió cobrar y está RELEASING_STOCK, FAILED o COMPENSATION_STUCK
- **WHEN** recibe una aceptación tardía de cobro
- **THEN** mantiene la solicitud idempotente de anulación prevista, pero no añade un paso PAYMENT_CAPTURED aceptado ni cambia su estado lógico
- **AND** pedido y stock permanecen sin cambios por esa respuesta

#### Scenario: Conflicto de progreso no deja historia parcial
- **WHEN** dos respuestas que cargaron la misma versión compiten por confirmar un avance
- **THEN** solo la ganadora confirma sus pasos y comandos; la perdedora revierte toda su historia
- **AND** al reentregarse la perdedora no duplica los pasos aceptados ni modifica pedido o stock

### Requirement: Comando de factura durable en el outbox

La solicitud de factura SHALL quedar durablesmente separada del historial del pedido y publicarse a `billing.checkout-commands` con clave sagaId, sobre v1 válido y sin datos personales, con el total y la moneda fijados en la SAGA. SHALL no enviarse desde la transacción de aplicación ni aparecer como evento del pedido.

#### Scenario: Comando de factura llega al canal contractual de Facturación
- **WHEN** una compra en CAPTURING_PAYMENT acepta el cobro
- **THEN** se publica una solicitud de factura con clave sagaId y payload con total y moneda exactos, al canal contractual de Facturación
- **AND** no aparece como evento del pedido ni cambia su historial

#### Scenario: Fallo al encolar la factura revierte el avance
- **WHEN** falla el registro de la solicitud de factura al procesar la aceptación del cobro
- **THEN** no se confirma ningún cambio de esa transacción en pedido, SAGA, evento ni mensajes y la compra permanece en CAPTURING_PAYMENT
- **AND** repetir la respuesta puede encolar una sola solicitud de factura y confirmar el pedido una sola vez

### Requirement: Respuesta de factura emitida integrada

Una respuesta `InvoiceIssued` válida en ISSUING_INVOICE SHALL llevar a COMPLETED conjuntamente con el progreso durable, sin efectos locales sobre el pedido ni comandos nuevos. Una respuesta para una compra inexistente SHALL conservarse como anomalía sin crear progreso.

#### Scenario: Factura emitida completa la compra durablemente
- **GIVEN** una compra en ISSUING_INVOICE con pedido PAID y stock descontado
- **WHEN** llega una respuesta contractual de factura emitida
- **THEN** la compra queda COMPLETED con progreso e historial confirmados, sin confirmar el pedido de nuevo ni encolar comandos
- **AND** el pedido permanece PAID y el stock descontado; el dinero cobrado no se revierte

### Requirement: Disparo de vencimientos de factura

Pedidos SHALL procesar las compras en ISSUING_INVOICE vencidas en pasadas acotadas con el reloj inyectado, reenviando la solicitud de factura idempotente y renovando el plazo desde el procesamiento. SHALL registrar un aviso observable tras el commit solo al alcanzar tres reintentos, sin datos personales. Un rollback SHALL no registrar el aviso.

#### Scenario: Vencimiento de factura reenvía y renueva el plazo
- **GIVEN** una compra en ISSUING_INVOICE vencida
- **WHEN** se ejecuta una pasada de vencimientos
- **THEN** reenvía la solicitud de factura con la misma identidad de compra, renueva el plazo y conserva el estado ISSUING_INVOICE
- **AND** el pedido sigue PAID y el stock y el dinero no cambian

#### Scenario: Aviso de reintentos confirmado tras commit
- **GIVEN** una compra en ISSUING_INVOICE cuyo vencimiento la lleva a tres reintentos
- **WHEN** se confirma la transacción que la reintenta
- **THEN** después del commit se registra un aviso observable con sagaId y orderId, sin datos personales
- **AND** un aviso revertido no se registra

### Requirement: Productor de progreso v2 activo

Todos los pasos de compra SHALL publicar `OrderCheckoutProgressed` v2. Para la factura SHALL publicarse solo tres hitos: la solicitud, el aviso una sola vez al alcanzar tres reintentos y la emisión, sin una entrada por reintento. El detalle del cliente SHALL permanecer sin cambios.

#### Scenario: Progreso v2 cubre solicitud aviso y emisión
- **WHEN** una compra solicita factura, cruza el tercer vencimiento y la recibe
- **THEN** para la factura se publican exactamente `INVOICE_REQUESTED` en ISSUING_INVOICE, `INVOICE_RETRY_WARNING` una sola vez en tres reintentos e `INVOICE_ISSUED` en COMPLETED, junto al paso previo `PAYMENT_CAPTURED` de la aceptación del cobro
- **AND** los reintentos intermedios no generan entradas de progreso y el detalle del cliente no cambia
