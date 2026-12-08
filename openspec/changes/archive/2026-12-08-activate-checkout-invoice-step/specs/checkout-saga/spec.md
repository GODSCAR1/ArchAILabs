# Spec Delta

## REMOVED Requirements

### Requirement: Compra completada
**Reason**: La activación del paso de factura hace falso que el cobro aceptado lleve directamente a COMPLETED: ahora pasa a ISSUING_INVOICE y solo `InvoiceIssued` completa la compra. El nuevo comportamiento se recoge en los requisitos añadidos «Confirmación del cobro solicita la factura» y «Factura emitida completa la compra».
**Migration**: El test de transición de `CheckoutSaga` para `PaymentCaptured` pasa de esperar COMPLETED a esperar ISSUING_INVOICE con `ConfirmOrder` e `IssueInvoice`; el caso COMPLETED se obtiene procesando después `InvoiceIssued` (`CheckoutSagaTransitionTest`).

## ADDED Requirements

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

## MODIFIED Requirements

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
