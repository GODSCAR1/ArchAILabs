# Proposal

## Why

El participante de Facturación (`billing`) ya está instalado con sus contratos y lectores v1/v2 (`add-billing-participant`), pero el orquestador todavía no produce `IssueInvoice` ni interpreta `InvoiceIssued`: el cobro aceptado lleva directa e incorrectamente a COMPLETED. Este change activa el paso final reintentable de la SAGA —emitir la factura simulada— para que la compra solo llegue a COMPLETED al recibir `InvoiceIssued`, cerrando el flujo del lab S22 (paso 10) sin tocar el pivote ni las compensaciones.

## What Changes

- El cobro aceptado (`PaymentCaptured`) pasa de CAPTURING_PAYMENT a un nuevo estado **ISSUING_INVOICE** (no a COMPLETED), confirmando el pedido a PAID y solicitando `IssueInvoice` en la misma transacción, con plazo de 30 s.
- `InvoiceIssued` válido en ISSUING_INVOICE lleva a COMPLETED (terminal). Duplicados, tardíos y fuera de estado siguen las reglas existentes y nunca reabren ni compensan.
- El vencimiento en ISSUING_INVOICE reenvía `IssueInvoice` idempotente (mismo sagaId, nuevo eventId), renueva el plazo y satura el contador en `Integer.MAX_VALUE` sin overflow; WARN observable desde el tercer vencimiento. Sin agotamiento, sin estado atascado y sin endpoint nuevo.
- Desde ISSUING_INVOICE jamás se emite `RefundPayment`, `ReleaseStock` ni REJECTED: el pedido sigue PAID, el stock descontado y el dinero cobrado.
- El productor de progreso pasa a emitir `OrderCheckoutProgressed` v2 para todos los pasos; para la factura solo tres hitos: `INVOICE_REQUESTED`, `INVOICE_RETRY_WARNING` (una vez, en retries=3) e `INVOICE_ISSUED`.
- Migración nueva **V21** (expandir, sin tocar V19/V20): `invoiceTimeout=PT30S` en la política persistida de todas las filas, `ISSUING_INVOICE` en el CHECK de estado, reintentos sin tope solo en ISSUING_INVOICE y `billing.checkout-commands` en el CHECK de topics del outbox de comandos.
- El cliente no ve cambios (su detalle sigue en PAID); soporte muestra ISSUING_INVOICE con el último contador y plazo publicados.

## Capabilities

### New Capabilities

_No se introduce ninguna capacidad nueva: la activación del paso de factura pertenece a capacidades existentes._

### Modified Capabilities

- `checkout-saga`: el cobro aceptado deja de llevar a COMPLETED directamente; pasa a ISSUING_INVOICE y solo `InvoiceIssued` completa la compra. Se añaden vencimiento/reintento de factura y la garantía de no compensar desde ISSUING_INVOICE. Se amplían las invariantes de saldos y de cien compras con una factura por COMPLETED.
- `checkout-orchestration`: la confirmación local tras el cobro pasa a confirmar PAID + ISSUING_INVOICE y a encolar `IssueInvoice`; se añade el consumo de `InvoiceIssued`, el disparo de vencimientos de factura y el productor de progreso v2.
- `checkout-messaging-contracts`: el canal de Facturación deja de estar «preparado sin productor activo»; `IssueInvoice` tiene productor activo y `InvoiceIssued` es interpretado por el coordinador.
- `order-events-contract`: el productor de `OrderCheckoutProgressed` v2 pasa a estar activo y deja de emitir «exclusivamente v1».
- `billing-checkout`: el participante deja de estar «recuperable sin activar el checkout»; la activación no cambia su emisión idempotente, pero las compras reales ahora sí piden factura.

## Non-goals

- No se toca el pivote (cobro) ni el orden reservar → cobrar → confirmar → facturar.
- No hay factura fiscal, PDF, impuestos ni rectificación; la factura sigue siendo simulada y durable.
- No se bloquea un reembolso de un pedido PAID con factura pendiente: la factura se emite igualmente y la rectificativa sigue siendo futura (límite conocido, documentado).
- No hay endpoint nuevo, ni cambio en el detalle del cliente, autoridades o contratos HTTP (`api/openapi.yaml` permanece sin cambios).
- No se toca `handle-stock-shortage-after-payment` ni los lectores v1/v2 ya desplegados (salvo defecto demostrado).

> **Por qué un solo change:** esta activación es indivisible: la transición de dominio (ISSUING_INVOICE), el transporte (`IssueInvoice`/`InvoiceIssued`), el productor de progreso v2 y las correcciones de los specs que dejaron de ser ciertos se validan juntos. Partirlo dejaría specs describiendo un estado a medio activar y rompería el «primero rojo, luego dominio» que exige el paso 10.

## Impact

- `ordering.domain.checkout` (`CheckoutSaga`): nuevo estado ISSUING_INVOICE, transición de cobro, transición `InvoiceIssued` y vencimiento/reintento de factura.
- `ordering` (aplicación, adaptadores, config): encolar `IssueInvoice` en el outbox de comandos, enrutar a `billing.checkout-commands`, consumir `InvoiceIssued`, disparo de vencimientos y productor de progreso v2.
- Migración V21 y `SchemaIT` (expectativa de versión "21", única ruta con ventana abierta).
- `docs/events.md`, `docs/lab-s22.md` y `docs/architecture/workspace.dsl`.
- `docs/domain/context-map.md` (relación 5c) como propuesta en `person/` (zona protegida).
- Tests: transiciones de `CheckoutSaga` (primero, en rojo), `CheckoutSupport` (drena el relay de Billing), `CheckoutFailurePathsIT` (invariantes ampliadas) e IT de reinicio honesto.
