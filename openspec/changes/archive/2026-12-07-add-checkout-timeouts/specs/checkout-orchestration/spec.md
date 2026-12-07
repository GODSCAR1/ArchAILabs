# Spec Delta

## MODIFIED Requirements

### Requirement: Progreso durable completo

La persistencia SHALL conservar identidad, pedido, líneas, importe, moneda, política de cuatro plazos, estado, vencimiento, reintentos, motivo, paso de compensación y si se solicitó cobrar. Recuperar el progreso SHALL no emitir comandos por sí mismo. Guardar plazos SHALL no ejecutar vencimientos por sí mismo; un disparador independiente SHALL procesarlos cuando corresponda.

#### Scenario: Recargar conserva todas las decisiones
- **WHEN** se guarda y recarga cada estado válido de una compra
- **THEN** conserva todos sus datos de decisión, incluidos ambos pasos atascados, sin nueva reserva, cobro ni compensación

### Requirement: Transacción única de progreso y efectos

Cada inicio, respuesta o timeout SHALL confirmar conjuntamente progreso, efectos locales sobre el pedido, sus eventos y comandos remotos durables. Un fallo SHALL revertir todos los efectos de esa operación y permitir repetirla desde el último progreso confirmado. SHALL no enviar mensajes remotos desde la transacción de aplicación.

#### Scenario: Fallo al encolar reserva revierte el inicio
- **WHEN** falla el registro de la solicitud de reserva al iniciar
- **THEN** no queda SAGA ni mensaje de esa operación y el pedido y el stock siguen como antes
- **AND** repetir el inicio puede registrar una sola reserva

#### Scenario: Fallo local o de mensajes revierte la respuesta
- **WHEN** falla el guardado del progreso, del pedido, de su evento o de un comando saliente al procesar una respuesta
- **THEN** no se confirma ningún efecto de esa transacción; pedido y stock conservan su estado previo y no se pierde el progreso anterior
- **AND** repetir la respuesta puede completar sus efectos una sola vez

### Requirement: Respuestas concurrentes no pierden avances

Dos respuestas o una respuesta y un timeout que carguen la misma versión SHALL no sobrescribirse: solo uno SHALL confirmar efectos. El perdedor SHALL revertirse como fallo transitorio sin reintentos internos. La respuesta SHALL reentregarse según la política común; el timeout SHALL reevaluarse en otra pasada si sigue vencido. Una candidatura obsoleta SHALL descartarse sin efectos si ya no corresponde.

#### Scenario: Dos respuestas concurrentes conservan un único avance
- **GIVEN** dos transacciones que cargaron la misma versión en RESERVING_STOCK
- **WHEN** ambas procesan la aceptación de reserva y compiten al guardar
- **THEN** una confirma y la otra falla transitoriamente sin efectos parciales
- **AND** al reentregar la perdedora queda una sola solicitud de cobro y ningún mensaje rechazado por el conflicto; pedido y stock no cambian por esa repetición

## ADDED Requirements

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
