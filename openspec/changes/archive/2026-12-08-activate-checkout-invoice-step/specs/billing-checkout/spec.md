# Spec Delta

## REMOVED Requirements

### Requirement: Participante recuperable sin activar el checkout
**Reason**: La activación hace falso que «incorporar el participante no genera comandos de factura desde las compras actuales» y que una compra actual «siga terminando COMPLETED sin solicitar ni emitir factura». El participante ya forma parte del flujo de compra. El requisito se sustituye por «Participante activo en el checkout».
**Migration**: `BillingCheckoutIsolationIT` deja de verificar que una compra real no solicita factura; la regresión `CheckoutCompletedIT` ahora espera una factura por compra completada, y las invariantes de `CheckoutFailurePathsIT` exigen una factura por COMPLETED y ninguna por FAILED.

## ADDED Requirements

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
