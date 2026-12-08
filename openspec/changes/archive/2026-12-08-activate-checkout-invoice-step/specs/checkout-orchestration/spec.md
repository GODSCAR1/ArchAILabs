# Spec Delta

## ADDED Requirements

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

## MODIFIED Requirements

### Requirement: Confirmación local después del cobro

Una aceptación de cobro durante CAPTURING_PAYMENT SHALL confirmar conjuntamente ISSUING_INVOICE y pedido PAID, con un evento de confirmación que use el total fijado en la SAGA, y encolar la solicitud de factura. SHALL no solicitar otra autorización, recalcular precios ni alterar stock. La espera de factura SHALL no introducir una nueva decisión de negocio.

#### Scenario: Compra completada con Inventario real
- **GIVEN** un pedido PENDING y stock suficiente
- **WHEN** Inventario procesa la reserva por mensajes, llega una aceptación contractual del cobro y después la respuesta de factura emitida
- **THEN** la compra pasa a ISSUING_INVOICE con el pedido PAID y una solicitud de factura, y después termina COMPLETED con una factura emitida y un solo evento de confirmación con su importe exacto
- **AND** el stock queda en el inicial menos las unidades compradas, sin segunda reserva ni otro cobro solicitado

### Requirement: Comandos durables separados del historial

Los comandos remotos SHALL permanecer separados del historial de eventos del pedido. SHALL publicarse a `inventory.checkout-commands`, `payments.checkout-commands` o `billing.checkout-commands` según su destinatario, con clave sagaId, sobre v1 válido y sin datos personales. Capturar y facturar SHALL preservar importe y moneda exactos y rechazar un importe fuera del contrato antes de encolarlo.

#### Scenario: Comandos llegan al participante correcto
- **WHEN** se publican solicitudes de reserva, liberación, captura, anulación y factura
- **THEN** llegan al canal contractual del participante con clave sagaId y mensaje v1 válido
- **AND** no aparecen como eventos del pedido ni cambian su historial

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
