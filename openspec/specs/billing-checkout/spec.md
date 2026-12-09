# billing-checkout Specification

## Purpose
Emitir y conservar una factura simulada por compra mediante un participante autónomo,
con respuestas repetibles y recuperación durable sin alterar stock ni dinero.

## Requirements

### Requirement: Factura simulada idempotente por compra

Facturación SHALL emitir una factura simulada, no fiscal, al recibir IssueInvoice válido. SHALL conservar id, orderId, sagaId, importe, moneda e issuedAt, sin recalcular. Repetir sagaId con datos compatibles SHALL responder InvoiceIssued con la misma factura y fecha, sin otra emisión. Un uso incompatible de esa identidad SHALL ser anomalía, no rechazo de negocio.

#### Scenario: Emisión conserva los datos fijados
- **WHEN** Facturación recibe IssueInvoice válido con identidad de compra, pedido, importe y moneda
- **THEN** conserva una factura simulada con esos datos y una fecha de emisión, y responde InvoiceIssued
- **AND** admite importe cero y el máximo contractual sin redondear; no consulta otros contextos ni cambia pedido, stock o dinero

#### Scenario: Duplicados conservan factura y fecha originales
- **GIVEN** una factura emitida para una sagaId
- **WHEN** se repite el comando compatible, con el mismo o distinto eventId y tras reiniciar el participante
- **THEN** cada recepción válida responde con la misma factura e issuedAt, sin emitir otra ni modificar sus datos
- **AND** pedido, stock y dinero permanecen sin cambios

#### Scenario: Reutilización incompatible se conserva como anomalía
- **WHEN** una sagaId ya facturada se usa con otro pedido, importe o moneda
- **THEN** el comando se conserva como mensaje rechazado sin reintentos de negocio ni respuesta de fallo
- **AND** factura original, pedido, stock y dinero permanecen sin cambios y no se registra una respuesta de éxito nueva

### Requirement: Emisión y respuesta indivisibles ante fallos y concurrencia

Facturación SHALL confirmar conjuntamente factura y respuesta durable. Un fallo de almacenamiento SHALL no dejar emisión o respuesta parciales. Recepciones concurrentes compatibles SHALL conservar una sola factura y responder por cada recepción confirmada. La indisponibilidad SHALL reintentarse sin agotamiento, sin convertirse en rechazo comercial ni compensar otros contextos.

#### Scenario: Fallo de respuesta revierte la emisión
- **WHEN** falla la persistencia de la respuesta durante una emisión nueva
- **THEN** no queda factura ni respuesta de esa operación y la reentrega puede emitir una sola factura con su respuesta
- **AND** pedido, stock y dinero permanecen sin cambios

#### Scenario: Dos comandos concurrentes emiten una sola factura
- **WHEN** dos comandos compatibles para una sagaId se procesan concurrentemente
- **THEN** queda una sola factura y cada recepción finalmente confirmada tiene una respuesta con la misma factura y fecha
- **AND** una contención transitoria no es rechazo de negocio ni deja respuesta parcial; pedido y stock no cambian

### Requirement: Participante activo en el checkout

Facturación SHALL recibir comandos y publicar respuestas por sus canales contractuales, sin llamar en memoria al coordinador. Las respuestas pendientes SHALL sobrevivir a reinicios y publicarse al menos una vez conservando identidad y contenido al reenviarse. Una compra real SHALL solicitar la factura y Facturación SHALL emitirla una sola vez, sin cambiar pedido, stock ni dinero.

#### Scenario: Respuesta pendiente sobrevive al reinicio
- **GIVEN** una factura y su respuesta confirmadas pero sin publicación confirmada
- **WHEN** se reinicia el participante y se recupera el transporte
- **THEN** la respuesta se publica con su eventId, fecha, sagaId y contenido originales, sin emitir otra factura
- **AND** pedido, stock y dinero permanecen sin cambios

#### Scenario: Fallo tras enviar permite reenviar sin duplicar emisión
- **WHEN** se envía una respuesta pero falla el registro de su publicación
- **THEN** sigue pendiente y puede reenviarse idéntica; no se pierde la respuesta ni se emite otra factura
- **AND** pedido y stock permanecen sin cambios

#### Scenario: Compra real solicita y emite la factura
- **WHEN** una compra real acepta el cobro y el coordinador solicita la factura
- **THEN** Facturación emite una factura simulada correlacionada con la compra y responde `InvoiceIssued`, sin recalcular el importe
- **AND** la compra termina COMPLETED con el pedido PAID y una única factura; pedido, stock y dinero conservan los efectos del flujo existente
