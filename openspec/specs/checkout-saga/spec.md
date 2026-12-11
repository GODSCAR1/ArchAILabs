# checkout-saga Specification

## Purpose
Coordinar el checkout mediante una SAGA de Pedidos que reserva stock, cobra, confirma o compensa lo ejecutado y permite recuperar el proceso sin duplicar sus efectos.

Esta spec describe el contrato completo objetivo. La entrega actual acepta únicamente decisiones del coordinador, comandos salientes y reconstrucción desde estado; los requisitos señalados «integración posterior» no se consideran realizados con pruebas de dominio. No sustituye todavía los contratos HTTP vigentes de `ordering` y `order-payment`.

## Requirements

### Requirement: Inicio correlacionado del checkout

El coordinador SHALL comenzar en RESERVING_STOCK con un identificador de SAGA, pedido, líneas e importe con moneda ya fijados. SHALL solicitar una reserva y fijar un plazo inicial de 10 s, recibido como política. Todos los comandos y respuestas SHALL contener sagaId. El coordinador SHALL no calcular precios ni decidir reglas de stock o pagos.

#### Scenario: Inicio solicita reservar stock
- **WHEN** se inicia una compra válida en el instante t con plazo de reserva de 10 s
- **THEN** queda en RESERVING_STOCK con vencimiento t + 10 s y solicita reservar una sola vez las líneas del pedido con su sagaId
- **AND** aún no solicita cobro, confirmación ni rechazo y el importe recibido permanece fijo

### Requirement: Reserva aceptada antes del cobro

Solo una reserva aceptada en RESERVING_STOCK SHALL avanzar a CAPTURING_PAYMENT y solicitar un cobro con el importe y moneda fijados, marcando que el cobro fue solicitado. SHALL establecer un vencimiento de 30 s desde el procesamiento de esa respuesta, recibido como política.

#### Scenario: Stock reservado inicia el cobro
- **GIVEN** una compra en RESERVING_STOCK
- **WHEN** recibe la aceptación de la reserva en t
- **THEN** queda en CAPTURING_PAYMENT con vencimiento t + 30 s y solicita exactamente un cobro correlacionado con el mismo pedido, total y moneda

### Requirement: Rechazo definitivo de la reserva

Un rechazo definitivo de reserva en RESERVING_STOCK SHALL llevar a FAILED sin vencimiento y solicitar rechazo local con su motivo. SHALL distinguir stock insuficiente de producto desconocido. Al ser una reserva todo o nada, SHALL no solicitar cobro ni compensaciones; el stock permanece sin cambios y el pedido no se elimina.

#### Scenario: Stock insuficiente
- **WHEN** una compra en RESERVING_STOCK recibe rechazo por stock insuficiente
- **THEN** queda en FAILED y solicita rechazo local por stock insuficiente, sin cobrar ni liberar stock
- **AND** el pedido conserva identidad y líneas, su estado objetivo pasa de PENDING a REJECTED y todo el stock permanece sin cambios

#### Scenario: Producto desconocido en la reserva
- **WHEN** una compra en RESERVING_STOCK recibe rechazo por producto desconocido
- **THEN** queda en FAILED y solicita rechazo local por producto desconocido, sin cobro ni compensaciones
- **AND** el pedido conserva identidad y líneas y su estado objetivo es REJECTED; el stock de todas las líneas permanece sin cambios

### Requirement: Rechazo definitivo del pago

Un pago rechazado en CAPTURING_PAYMENT SHALL iniciar RELEASING_STOCK con motivo de pago rechazado, sin solicitar devolución. SHALL solicitar liberar la reserva inmediatamente, sin ventana de reintento del pago, y esperar su confirmación antes de rechazar el pedido. Para volver a comprar, el cliente inicia otro pedido.

#### Scenario: Pago rechazado
- **WHEN** una compra en CAPTURING_PAYMENT recibe un rechazo definitivo del pago
- **THEN** queda en RELEASING_STOCK y solicita una liberación, sin anulación de cobro ni confirmación ni rechazo local todavía
- **AND** el pedido sigue PENDING con las mismas líneas y el stock sigue reservado hasta que Inventario ejecute la liberación

### Requirement: Timeout de reserva como resultado incierto

Al vencer RESERVING_STOCK el coordinador SHALL iniciar RELEASING_STOCK con motivo de timeout de Inventario y solicitar una liberación segura incluso si la reserva nunca ocurrió. SHALL no interpretar la ausencia de respuesta como rechazo definitivo ni solicitar un cobro.

#### Scenario: Timeout de inventario
- **GIVEN** una compra en RESERVING_STOCK cuyo vencimiento es d
- **WHEN** procesa un timeout en d o después
- **THEN** queda en RELEASING_STOCK y solicita liberar con el mismo sagaId, sin cobro ni rechazo local prematuro
- **AND** el pedido sigue PENDING y el coordinador no modifica stock directamente ni presupone si se reservó

### Requirement: Timeout de cobro exige anulación

Al vencer CAPTURING_PAYMENT el coordinador SHALL iniciar REFUNDING_PAYMENT con motivo de timeout de Pagos y solicitar anular el cobro, tanto si se cobró como si no. SHALL esperar la confirmación de esa compensación antes de liberar stock y nunca confirmar la compra por una respuesta tardía.

#### Scenario: Timeout de pagos con cobro realizado
- **GIVEN** Pagos cobró pero no respondió y el coordinador sigue en CAPTURING_PAYMENT
- **WHEN** se alcanza el vencimiento y se procesa el timeout
- **THEN** queda en REFUNDING_PAYMENT y solicita una anulación correlacionada, sin liberar stock ni confirmar ni rechazar localmente
- **AND** el pedido conserva PENDING y las mismas líneas, y el stock permanece reservado mientras se espera la anulación

### Requirement: Compensaciones en orden inverso

REFUNDING_PAYMENT SHALL esperar confirmación de anulación antes de iniciar RELEASING_STOCK. RELEASING_STOCK SHALL terminar en FAILED y solicitar rechazo local con el motivo original solo al recibir confirmación de liberación. El estado del pedido SHALL permanecer PENDING hasta terminar las compensaciones.

#### Scenario: Cobro anulado permite liberar stock
- **WHEN** una compra en REFUNDING_PAYMENT recibe confirmación de anulación
- **THEN** queda en RELEASING_STOCK y solicita una liberación, sin nuevo cobro ni rechazo local todavía
- **AND** conserva el motivo de timeout de Pagos, reinicia el contador del nuevo paso y fija su vencimiento a 10 s desde esa respuesta

#### Scenario: Stock liberado termina el rechazo
- **GIVEN** una compra en RELEASING_STOCK por pago rechazado, timeout de Inventario o timeout de Pagos
- **WHEN** recibe confirmación de liberación
- **THEN** queda en FAILED sin vencimiento y solicita exactamente un rechazo local con el motivo original
- **AND** el pedido conserva identidad y líneas y su estado objetivo es REJECTED; el stock queda como antes de la compra y no se solicita otra liberación

### Requirement: Presupuesto de reintentos por compensación

La anulación del cobro SHALL esperar 30 s y la liberación 10 s, recibidos como política. Cada paso SHALL admitir tres reintentos adicionales al envío inicial, con la misma identidad de operación y contador independiente. Cada reintento por vencimiento SHALL incrementar el contador y renovar el plazo desde su procesamiento; no SHALL repetir acciones de reserva o cobro.

#### Scenario: Reintento de anulación de cobro
- **GIVEN** REFUNDING_PAYMENT con cero, uno o dos reintentos usados
- **WHEN** vence su plazo y se procesa el timeout en t
- **THEN** permanece en REFUNDING_PAYMENT, solicita la misma anulación, incrementa en uno los reintentos y fija vencimiento t + 30 s

#### Scenario: Reintento de liberación de stock
- **GIVEN** RELEASING_STOCK con cero, uno o dos reintentos usados
- **WHEN** vence su plazo y se procesa el timeout en t
- **THEN** permanece en RELEASING_STOCK, solicita la misma liberación, incrementa en uno los reintentos y fija vencimiento t + 10 s

#### Scenario: Presupuesto independiente al cambiar de compensación
- **GIVEN** REFUNDING_PAYMENT con tres reintentos usados
- **WHEN** recibe confirmación de anulación
- **THEN** inicia RELEASING_STOCK con cero reintentos y presupuesto completo de tres adicionales, conservando el motivo del fallo

### Requirement: Compensación atascada observable

Tras el vencimiento del cuarto envío sin respuesta de una compensación, el coordinador SHALL pasar a COMPENSATION_STUCK, conservar el paso y motivo, limpiar el vencimiento y solicitar una alerta con sagaId y paso. Este estado SHALL ser no terminal, no rechazar aún el pedido y no seguir reintentando automáticamente.

#### Scenario: Anulación de cobro agota reintentos
- **GIVEN** REFUNDING_PAYMENT con tres reintentos ya emitidos
- **WHEN** vence otra vez
- **THEN** queda en COMPENSATION_STUCK con paso de anulación, sin vencimiento y con una alerta, sin quinto envío automático
- **AND** el pedido permanece PENDING y el stock no se libera

#### Scenario: Liberación de stock agota reintentos
- **GIVEN** RELEASING_STOCK con tres reintentos ya emitidos
- **WHEN** vence otra vez
- **THEN** queda en COMPENSATION_STUCK con paso de liberación, sin vencimiento y con una alerta, sin quinto envío automático
- **AND** el pedido permanece PENDING y el coordinador no modifica el stock directamente

### Requirement: Recuperación de compensación atascada

En COMPENSATION_STUCK, una respuesta válida del paso conservado SHALL permitir continuar. Un relanzamiento administrativo SHALL reactivar exclusivamente ese paso, emitir su compensación idempotente y reiniciar su contador y plazo. SHALL no permitir reemplazar el estado manualmente ni relanzar un paso distinto.

#### Scenario: Relanzamiento administrativo de anulación
- **GIVEN** COMPENSATION_STUCK en el paso de anulación
- **WHEN** recibe un relanzamiento administrativo correlacionado en t
- **THEN** queda en REFUNDING_PAYMENT, solicita la misma anulación, reinicia a cero los reintentos y vence en t + 30 s

#### Scenario: Relanzamiento administrativo de liberación
- **GIVEN** COMPENSATION_STUCK en el paso de liberación
- **WHEN** recibe un relanzamiento administrativo correlacionado en t
- **THEN** queda en RELEASING_STOCK, solicita la misma liberación, reinicia a cero los reintentos y vence en t + 10 s

#### Scenario: Anulación confirmada mientras estaba atascada
- **WHEN** COMPENSATION_STUCK con paso de anulación recibe confirmación de esa anulación
- **THEN** inicia RELEASING_STOCK con liberación inicial, cero reintentos y plazo de 10 s, conservando el motivo

#### Scenario: Liberación confirmada mientras estaba atascada
- **WHEN** COMPENSATION_STUCK con paso de liberación recibe confirmación de esa liberación
- **THEN** llega a FAILED y solicita rechazo local con el motivo conservado, sin más compensaciones
- **AND** el pedido conserva identidad y líneas con estado objetivo REJECTED y el stock queda restituido

### Requirement: Cobro tardío durante la compensación

Una aceptación de cobro fuera de CAPTURING_PAYMENT SHALL no avanzar ni confirmar. En REFUNDING_PAYMENT SHALL ignorarse. En RELEASING_STOCK, FAILED o COMPENSATION_STUCK SHALL reiterar la misma anulación solo si previamente se solicitó cobrar, sin cambiar estado, plazo, motivo ni presupuesto de reintentos.

#### Scenario: Cobro tardío mientras se anula
- **WHEN** llega una aceptación de cobro a REFUNDING_PAYMENT después del timeout
- **THEN** no cambia ningún dato ni solicita comandos adicionales porque ya espera la anulación

#### Scenario: Cobro tardío mientras se libera tras pedir cobro
- **WHEN** llega una aceptación de cobro a RELEASING_STOCK y se había solicitado cobrar
- **THEN** permanece sin cambios y solicita únicamente la misma anulación idempotente, sin repetir liberación ni confirmar

#### Scenario: Cobro tardío tras fallo que pidió cobro
- **WHEN** llega una aceptación de cobro a FAILED y se había solicitado cobrar
- **THEN** permanece FAILED con el mismo motivo y solicita únicamente la misma anulación idempotente, sin nuevo rechazo local

#### Scenario: Cobro tardío con compensación atascada tras pedir cobro
- **WHEN** llega una aceptación de cobro a COMPENSATION_STUCK y se había solicitado cobrar
- **THEN** conserva paso, estado, contador y ausencia de vencimiento y solicita únicamente la misma anulación, sin otra alerta

### Requirement: Cobro no solicitado o ya confirmado no tiene efectos

Si nunca se solicitó cobrar, una aceptación de cobro SHALL ignorarse sin anulación. En COMPLETED una aceptación de cobro duplicada SHALL ignorarse sin anular una compra válida. Las comprobaciones SHALL sobrevivir a la reconstrucción del coordinador.

#### Scenario: Cobro no solicitado durante la reserva
- **WHEN** RESERVING_STOCK recibe una aceptación de cobro que nunca solicitó
- **THEN** conserva todos sus datos y no solicita ningún comando

#### Scenario: Cobro no solicitado mientras se libera
- **WHEN** RELEASING_STOCK por timeout de Inventario recibe una aceptación de cobro
- **THEN** conserva todos sus datos y no solicita ningún comando ni anulación

#### Scenario: Cobro no solicitado tras fallo de inventario
- **WHEN** FAILED por rechazo o timeout de Inventario recibe una aceptación de cobro
- **THEN** conserva todos sus datos y no solicita ningún comando

#### Scenario: Cobro no solicitado con liberación atascada
- **WHEN** COMPENSATION_STUCK tras timeout de Inventario recibe una aceptación de cobro
- **THEN** conserva todos sus datos y no solicita comandos ni alertas adicionales

#### Scenario: Cobro duplicado tras compra completada
- **WHEN** COMPLETED recibe otra aceptación del cobro
- **THEN** no cambia ningún dato ni solicita confirmación o anulación adicionales

### Requirement: Respuestas duplicadas y fuera de estado

Salvo las excepciones de cobro tardío y recuperación desde COMPENSATION_STUCK, el coordinador SHALL ignorar respuestas duplicadas, tardías o fuera de estado y relanzamientos administrativos fuera de COMPENSATION_STUCK. SHALL conservar estado, plazo, contador, motivo y cola de comandos previa sin añadir nada.

#### Scenario: Respuesta fuera de estado durante la reserva
- **WHEN** RESERVING_STOCK recibe rechazo de pago, anulación o liberación confirmada, o relanzamiento administrativo
- **THEN** conserva todos sus datos y no añade comandos; pedido y stock permanecen sin cambios

#### Scenario: Reserva duplicada o tardía durante el cobro
- **WHEN** CAPTURING_PAYMENT recibe una reserva aceptada duplicada, una reserva rechazada tardía, anulación, liberación o relanzamiento administrativo
- **THEN** conserva todos sus datos y no añade comandos, en particular no solicita otro cobro

#### Scenario: Respuesta fuera de estado durante la anulación
- **WHEN** REFUNDING_PAYMENT recibe aceptación o rechazo de reserva, rechazo de pago, liberación confirmada o relanzamiento administrativo
- **THEN** conserva todos sus datos y no añade comandos ni adelanta la liberación

#### Scenario: Respuesta fuera de estado durante la liberación
- **WHEN** RELEASING_STOCK recibe aceptación o rechazo de reserva, rechazo de pago, anulación duplicada o relanzamiento administrativo
- **THEN** conserva todos sus datos y no añade comandos

#### Scenario: Respuesta ajena al paso atascado
- **WHEN** COMPENSATION_STUCK recibe aceptación o rechazo de reserva, rechazo de pago, o confirmación de una compensación distinta del paso atascado
- **THEN** conserva todos sus datos y no añade comandos, confirmaciones locales ni alertas

#### Scenario: Respuesta o timeout tras compra completada
- **WHEN** COMPLETED recibe cualquier respuesta distinta de la aceptación de cobro, un timeout o relanzamiento administrativo
- **THEN** conserva todos sus datos y no añade comandos; pedido PAID y stock confirmado permanecen sin cambios

#### Scenario: Respuesta o timeout tras compra fallida
- **WHEN** FAILED recibe cualquier respuesta distinta de la aceptación de cobro, un timeout o relanzamiento administrativo
- **THEN** conserva todos sus datos y no añade comandos; pedido REJECTED y stock restituido permanecen sin cambios

### Requirement: Vencimientos deterministas

El coordinador SHALL usar el instante recibido, no el reloj del sistema. SHALL actuar solo si existe vencimiento y el instante es igual o posterior; al reintentar SHALL renovar el plazo. En COMPENSATION_STUCK, COMPLETED y FAILED SHALL ignorar timeouts. El vencimiento por sí solo SHALL no sustituir la recepción de un timeout.

#### Scenario: Timeout anticipado no actúa
- **WHEN** cualquier estado con vencimiento d recibe un timeout en d menos un nanosegundo
- **THEN** conserva todos sus datos y no añade comandos

#### Scenario: Timeout repetido no consume otro intento
- **GIVEN** un timeout procesado en t que inició o reintentó una compensación con nuevo vencimiento posterior a t
- **WHEN** se procesa otra vez el mismo timeout con instante t
- **THEN** no cambia estado, contador ni nuevo vencimiento y no añade comandos

#### Scenario: Timeout de compensación atascada no relanza
- **WHEN** COMPENSATION_STUCK recibe cualquier timeout
- **THEN** permanece sin vencimiento y no añade compensaciones ni alertas

### Requirement: Correlación estricta y datos válidos

Antes de evaluar el estado, el coordinador SHALL rechazar con un error de dominio cualquier respuesta, timeout o relanzamiento cuyo sagaId no coincida, sin modificar datos ni comandos. SHALL rechazar datos de inicio o reconstrucción incoherentes, importes negativos, moneda ausente o plazos no positivos, sin emitir efectos.

#### Scenario: Identificador de otra SAGA se rechaza
- **WHEN** cualquier estado recibe una respuesta, timeout o relanzamiento con sagaId diferente
- **THEN** produce un error de dominio de correlación y conserva todos sus datos y comandos anteriores; pedido y stock no cambian

#### Scenario: Datos iniciales inválidos se rechazan
- **WHEN** se inicia una compra sin identificadores, sin líneas válidas, con total negativo, sin moneda o con algún plazo no positivo
- **THEN** produce un error de dominio de datos inválidos, no crea coordinador ni comandos y no cambia pedido ni stock

#### Scenario: Estado reconstruido incoherente se rechaza
- **WHEN** se reconstruye una compra con reintentos fuera de cero a tres, paso atascado ausente en COMPENSATION_STUCK, vencimiento incompatible o datos de progreso contradictorios
- **THEN** produce un error de dominio de datos inválidos sin emitir comandos ni cambiar pedido o stock

### Requirement: Extracción y reconstrucción sin efectos implícitos

El coordinador SHALL entregar sus comandos pendientes una sola vez, en orden, mediante una colección inmutable. Reconstruir desde estado SHALL conservar los datos de decisión y comenzar sin comandos pendientes: ni reinicia la reserva ni repite el cobro, la confirmación, la solicitud de factura ni las compensaciones o efectos locales.

#### Scenario: Extraer comandos vacía la cola
- **WHEN** se extraen los comandos pendientes y se vuelve a extraer sin nuevas entradas
- **THEN** la primera colección conserva su contenido inmutable y la segunda está vacía

#### Scenario: Reinicio del orquestador desde estado
- **GIVEN** el estado de una compra en CAPTURING_PAYMENT tras extraer su solicitud de cobro
- **WHEN** se reconstruye y procesa la aceptación pendiente del cobro
- **THEN** no emite comandos al reconstruirse y después llega a ISSUING_INVOICE solicitando una confirmación local y una factura, sin otra reserva ni otro cobro

#### Scenario: Reconstrucción de todos los estados conserva decisiones
- **WHEN** se reconstruye cada estado válido, incluidos ISSUING_INVOICE, ambos pasos atascados y todos los motivos de fallo
- **THEN** conserva sagaId, pedido, líneas, total, moneda, política, estado, plazo, reintentos, motivo, paso y si se pidió cobrar, sin comandos pendientes
- **AND** las respuestas y timeouts siguientes producen las mismas decisiones que antes de la reconstrucción

### Requirement: Atomicidad de efectos locales y mensajes de integración

En integración posterior, Pedidos SHALL confirmar conjuntamente estado de la SAGA, efectos locales sobre el pedido y mensajes salientes durables. Un fallo SHALL revertirlos todos; la reentrega SHALL poder repetir el procesamiento. Confirmar y rechazar SHALL no tener estados de espera propios ni fallos de negocio mientras el pedido esté bloqueado en PENDING.

#### Scenario: Fallo al aplicar efecto local revierte el avance
- **WHEN** falla el registro de la confirmación, rechazo o mensajes salientes al procesar una respuesta
- **THEN** no se confirma ningún cambio de esa transacción en pedido, SAGA o mensajes y stock no cambia por ese procesamiento
- **AND** la reentrega procesa de nuevo la respuesta sin perder el efecto local

### Requirement: Participantes compensables e idempotentes

En integración posterior, los participantes SHALL deduplicar por sagaId, responder también a comandos repetidos y tolerar compensación anterior a la acción. Una liberación previa SHALL impedir una reserva tardía y una anulación previa SHALL impedir un cobro neto tardío. Las compensaciones SHALL no fallar por negocio.

#### Scenario: Compensación duplicada o anterior a su acción
- **WHEN** cada participante recibe su compensación normal, duplicada, antes de la acción o seguida de la acción tardía
- **THEN** responde en todos los casos y deja el efecto neto compensado una sola vez, sin stock extra ni dinero retenido

### Requirement: Recuperación de respuestas tras interrupción del consumo

Pedidos SHALL conservar el progreso confirmado y procesar una aceptación de cobro recibida mientras sus consumidores están detenidos, al reanudarlos antes de procesar el vencimiento. SHALL continuar a ISSUING_INVOICE con pedido PAID y, al recibir `InvoiceIssued`, terminar la compra en COMPLETED sin registrar una nueva solicitud de captura para esa sagaId ni repetir la reserva.

#### Scenario: Reinicio de listeners completa la compra con una única solicitud de captura

- **GIVEN** una compra creada por POST `/api/orders` con respuesta HTTP 202, Location del pedido y ETag `"1"`, que ha reservado stock y alcanzado CAPTURING_PAYMENT con una única solicitud de captura registrada y publicada
- **WHEN** se detienen los consumidores de Pedidos, llega una aceptación contractual del cobro para esa sagaId y se vuelven a arrancar sin haber procesado su vencimiento
- **THEN** mientras están detenidos se conservan CAPTURING_PAYMENT y el pedido PENDING, y al reanudarlos la compra pasa a ISSUING_INVOICE con pedido PAID y una solicitud durable de factura
- **AND** al procesarse la respuesta de factura emitida la compra termina COMPLETED con pedido PAID
- **AND** permanece una única solicitud durable de captura con la misma identidad e importe, existe una sola confirmación del pedido y el stock conserva el descuento de la reserva inicial

### Requirement: Saldos integrados de los caminos de checkout

El checkout SHALL conservar stock y dinero según su resultado con Inventario y Pagos reales, y una factura emitida por cada compra completada. La aceptación SHALL medir cobrado menos devuelto en los movimientos durables de Pagos, cuya pasarela es simulada, no bancaria; SHALL no inferir dinero de comandos o respuestas. La evidencia SHALL distinguir mediciones nuevas y evidencia previa del reinicio.

#### Scenario: Cinco caminos de checkout conservan los saldos medidos

- **GIVEN** cinco compras independientes de una unidad, con precios fijados sin descuento por volumen y participantes reales de Inventario y Pagos
- **WHEN** cada POST `/api/orders` responde HTTP 202 con pedido PENDING, Location del pedido y ETag `"1"` y se completa cada camino, procesando los vencimientos con tiempo controlado sin esperar sus plazos reales
- **THEN** los estados y saldos observados coinciden con esta tabla, expresada en COP:

  | Camino | Stock inicial | Importe fijado | SAGA final | Pedido final | Stock final | CAPTURE | REFUND | Cobrado menos devuelto |
  |---|---:|---:|---|---|---:|---:|---:|---:|
  | Compra completada | 10 | 100.00 | COMPLETED | PAID | 9 | 100.00 | 0.00 | 100.00 |
  | Stock insuficiente | 0 | 100.00 | FAILED | REJECTED | 0 | 0.00 | 0.00 | 0.00 |
  | Pago rechazado | 10 | 20.00 | FAILED | REJECTED | 10 | 0.00 | 0.00 | 0.00 |
  | Timeout de Inventario | 10 | 100.00 | FAILED | REJECTED | 10 | 0.00 | 0.00 | 0.00 |
  | Timeout de Pagos que sí cobró | 10 | 40.00 | FAILED | REJECTED | 10 | 40.00 | 40.00 | 0.00 |

- **AND** la compra completada tiene exactamente una factura emitida con su sagaId e importe fijado y cada camino fallido no tiene ninguna factura
- **AND** el timeout de Inventario ocurre después de reservar realmente, reteniendo la respuesta; el timeout de Pagos ocurre después de observar un CAPTURE de 40.00 sin respuesta de cobro
- **AND** tras drenar el trabajo pendiente y la respuesta retenida, los saldos siguen siendo los medidos; los fallos conservan identidad, líneas e importe del pedido, restituyen el stock inicial y no dejan dinero retenido
- **AND** la evidencia registra valores observados e identidades correlacionables sin credenciales; la sexta fila «Reinicio a mitad» cita la medición previa del 6a, sin presentarla como una ejecución nueva ni volver a medirla

### Requirement: Conservación de stock y dinero en cien compras reproducibles

Cien compras con resultados de los cinco caminos SHALL terminar en COMPLETED o FAILED, nunca COMPENSATION_STUCK ni ISSUING_INVOICE residual, y conservar saldos por producto y moneda y una factura por compra completada. La aceptación SHALL usar movimientos del participante real de Pagos con pasarela simulada, no bancaria; registrar semilla, forma de repetición y duración real de arranque y lote. La semilla SHALL reproducir entradas e incidencias planificadas, no el orden interno de ejecución.

#### Scenario: Fallos compensados restituyen stock y dinero

- **GIVEN** cien compras de una unidad, veinte de cada uno de los cinco caminos, ordenadas pseudoaleatoriamente con semilla fija registrada y stock suficiente salvo en el producto destinado a stock insuficiente
- **WHEN** las cien se crean mediante POST `/api/orders` con HTTP 202, Location y ETag `"1"`, se procesan sus resultados y vencimientos con tiempo controlado, y se drenan comandos y respuestas pendientes antes de medir
- **THEN** por cada producto, stock final = stock inicial − unidades de las compras COMPLETED de ese producto
- **AND** en COP, cobrado − devuelto = suma de los importes fijados de las COMPLETED, calculando el primer miembro con movimientos monetarios reales del participante y el segundo con los importes fijados de las compras
- **AND** cada COMPLETED tiene pedido PAID, neto igual a su importe y exactamente una factura con su sagaId e importe fijado; cada FAILED tiene pedido REJECTED, neto cero, mismas identidad, líneas e importe, no consume stock neto y no tiene ninguna factura
- **AND** no queda ninguna compra en ISSUING_INVOICE tras drenar y existen exactamente cien compras medidas, todas terminales, ninguna COMPENSATION_STUCK; no se fabrican respuestas de participantes ni se añaden variantes de cobro tardío al lote
- **AND** se registran semilla efectiva, distribución de resultados, saldos observados y duración real de arranque y cien compras, indicando que la pasarela es simulada, no bancaria

#### Scenario: Una semilla reproduce el plan de cien compras

- **GIVEN** una semilla predeterminada documentada y una forma explícita de proporcionar otra semilla entera
- **WHEN** se genera dos veces el plan con la misma semilla
- **THEN** conserva los cien casos, su orden e incidencias previstas y veinte casos de cada camino, sin depender del reloj o del identificador asignado a cada compra
- **AND** la salida registra la semilla efectiva y cómo repetirla, incluso si la ejecución falla; una semilla inválida produce un diagnóstico antes de crear pedidos, sin modificar pedidos ni stock

### Requirement: Confirmación del cobro solicita la factura

Un cobro aceptado en CAPTURING_PAYMENT SHALL llevar a ISSUING_INVOICE, confirmar localmente el pedido a PAID y solicitar la emisión de la factura con el importe y moneda fijados, en una sola transacción con el nuevo estado. SHALL fijar un vencimiento de 30 s recibido como política y reiniciar el contador. SHALL no solicitar anulación ni liberación.

#### Scenario: Cobro aceptado confirma y solicita factura
- **GIVEN** una compra que ha reservado stock y está en CAPTURING_PAYMENT
- **WHEN** recibe la aceptación del cobro en t
- **THEN** queda en ISSUING_INVOICE con vencimiento t + 30 s y solicita una sola confirmación local a PAID y una sola solicitud de factura correlacionada con el mismo pedido, total y moneda
- **AND** no solicita anular el cobro ni liberar la reserva; el importe recibido permanece fijo

#### Scenario: Cobro aceptado duplicado durante la espera de factura
- **GIVEN** una compra en ISSUING_INVOICE tras confirmar el cobro
- **WHEN** recibe otra aceptación del cobro
- **THEN** conserva estado, vencimiento, contador y cola previa y no solicita confirmación, factura ni anulación adicionales

### Requirement: Factura emitida completa la compra

Una respuesta de factura emitida en ISSUING_INVOICE SHALL llevar a COMPLETED, limpiar el vencimiento y conservar el contador. COMPLETED SHALL ser terminal para el coordinador. Respuestas de factura duplicadas, tardías o fuera de ISSUING_INVOICE SHALL seguir las reglas existentes de respuestas duplicadas y fuera de estado: nunca reabren ni compensan.

#### Scenario: Factura emitida completa la compra
- **GIVEN** una compra en ISSUING_INVOICE con pedido PAID y stock descontado
- **WHEN** recibe la respuesta de factura emitida
- **THEN** queda en COMPLETED sin vencimiento y no solicita ningún comando adicional
- **AND** el pedido permanece PAID y el stock descontado, sin liberación ni anulación

#### Scenario: Factura emitida duplicada tras completar se ignora
- **WHEN** COMPLETED recibe otra respuesta de factura emitida
- **THEN** conserva todos sus datos y no solicita comandos, confirmaciones ni compensaciones

#### Scenario: Factura emitida fuera de la espera no reabre la compra
- **WHEN** una compra en RESERVING_STOCK, CAPTURING_PAYMENT, una compensación, FAILED o COMPENSATION_STUCK recibe una respuesta de factura emitida
- **THEN** conserva estado, plazo, contador, motivo y cola de comandos previa y no añade nada; pedido y stock permanecen sin cambios

### Requirement: Vencimiento de factura reintenta sin agotamiento

Al vencer ISSUING_INVOICE el coordinador SHALL reenviar `IssueInvoice` idempotente con el mismo sagaId y un eventId nuevo, renovar el plazo a 30 s desde el procesamiento e incrementar el contador, saturado en el máximo entero sin overflow. SHALL no agotar intentos, no pasar a un estado atascado y no requerir un endpoint nuevo. SHALL registrar un aviso observable a partir del tercer vencimiento, una sola vez, sin datos personales.

#### Scenario: Primer y segundo vencimiento reintentan sin aviso
- **GIVEN** una compra en ISSUING_INVOICE con cero o un reintento usado
- **WHEN** vence su plazo y se procesa el timeout en t
- **THEN** permanece en ISSUING_INVOICE, solicita la misma factura con identidad de compra nueva y fija vencimiento t + 30 s
- **AND** no registra aviso ni compensación

#### Scenario: Tercer vencimiento registra el aviso una vez
- **GIVEN** una compra en ISSUING_INVOICE con dos reintentos usados
- **WHEN** vence su plazo y se procesa el timeout
- **THEN** permanece en ISSUING_INVOICE, solicita la misma factura, incrementa a tres los reintentos y registra un aviso observable sin datos personales
- **AND** no libera stock, no anula el cobro y no rechaza el pedido

#### Scenario: Vencimientos posteriores no repiten el aviso
- **GIVEN** una compra en ISSUING_INVOICE con tres o más reintentos usados
- **WHEN** vence su plazo y se procesa el timeout
- **THEN** permanece en ISSUING_INVOICE, reenvía la misma factura e incrementa el contador
- **AND** no registra un aviso adicional ni pasa a un estado atascado

#### Scenario: Contador de reintentos se satura sin overflow
- **GIVEN** una compra en ISSUING_INVOICE con el contador en el máximo entero
- **WHEN** vence su plazo y se procesa el timeout
- **THEN** permanece en ISSUING_INVOICE, reenvía la misma factura y conserva el contador en el máximo entero, sin desbordar a negativo ni detener el reintento

### Requirement: Espera de factura no compensa

Desde ISSUING_INVOICE el coordinador SHALL no emitir nunca una anulación de cobro, una liberación de stock ni un rechazo local. El pedido SHALL permanecer PAID, el stock descontado y el dinero cobrado mientras se espera la factura, también ante vencimientos repetidos.

#### Scenario: Vencimiento de factura no produce compensación
- **GIVEN** una compra en ISSUING_INVOICE con pedido PAID y stock descontado
- **WHEN** vence su plazo, repetidamente, o recibe una respuesta fuera de estado
- **THEN** no solicita anulación, liberación ni rechazo; el pedido sigue PAID y el stock descontado y el dinero cobrado no se revierten

### Requirement: Pago no cobrado por pasarela no disponible o capacidad excedida

Una respuesta de pago no cobrado por pasarela no disponible o por capacidad excedida, recibida en CAPTURING_PAYMENT, SHALL iniciar RELEASING_STOCK conservando su motivo, sin solicitar devolución. SHALL solicitar liberar la reserva inmediatamente y esperar su confirmación antes de rechazar el pedido.

#### Scenario: Pasarela no disponible libera stock sin devolución
- **WHEN** la SAGA recibe una respuesta de pago no cobrado por pasarela no disponible en CAPTURING_PAYMENT
- **THEN** pasa a RELEASING_STOCK con motivo de pasarela no disponible y no solicita devolución
- **AND** no se llama a la pasarela para devolver

#### Scenario: Capacidad excedida libera stock sin devolución
- **WHEN** la SAGA recibe una respuesta de pago no cobrado por capacidad excedida en CAPTURING_PAYMENT
- **THEN** pasa a RELEASING_STOCK con motivo de capacidad excedida y no solicita devolución
- **AND** no se llama a la pasarela para devolver

### Requirement: Motivos de indisponibilidad en el vocabulario de fallo

El vocabulario de motivos de fallo de la compra SHALL incluir pasarela no disponible y capacidad excedida, distintos del rechazo por tarjeta y del timeout. Un fallo por indisponibilidad SHALL rechazar el pedido conservando su motivo, sin tratarse como rechazo por tarjeta.

#### Scenario: Indisponibilidad no se confunde con rechazo por tarjeta
- **WHEN** el checkout falla por pasarela no disponible o capacidad excedida
- **THEN** el rechazo conserva el motivo de indisponibilidad, distinto del rechazo por tarjeta
- **AND** el pedido y el stock permanecen sin cambios hasta la confirmación de la liberación

### Requirement: Respuesta de indisponibilidad tardía se ignora

Una respuesta de pago no cobrado por pasarela no disponible o capacidad excedida recibida fuera de CAPTURING_PAYMENT SHALL ignorarse, en particular cuando la SAGA ya inició la devolución por timeout.

#### Scenario: Indisponibilidad tardía tras el timeout se ignora
- **WHEN** la SAGA ya está devolviendo por timeout y recibe una respuesta de pago no cobrado por indisponibilidad
- **THEN** la respuesta se ignora sin cambiar estado, motivo ni comandos
- **AND** no se solicita una liberación ni se duplica una devolución
