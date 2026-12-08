# Spec Delta

## REMOVED Requirements

### Requirement: Canal de Facturación con responsabilidades explícitas
**Reason**: La activación hace falso que el canal quede «preparado sin productor de comandos activo» y que exista un «futuro productor de IssueInvoice»: el coordinador ahora produce `IssueInvoice` e interpreta `InvoiceIssued`. El requisito se sustituye por «Canal de Facturación con productor activo».
**Migration**: `BillingChannelPreparationIT` deja de verificar la ausencia de productor y pasa a verificar que el coordinador publica `IssueInvoice` a `billing.checkout-commands`; `CheckoutMessagingContractDocumentationTest` coteja la topología con el productor activo.

## ADDED Requirements

### Requirement: Canal de Facturación con productor activo

Facturación SHALL declarar `billing.checkout-commands` y su DLT, consumir con `billing-checkout` y responder por `ordering.checkout-replies`, propiedad de Pedidos. Pedidos SHALL producir `IssueInvoice` hacia ese canal con clave sagaId e interpretar `InvoiceIssued`. SHALL usar clave sagaId, seis particiones y canales sin compactación; los comandos retienen siete días sin límite por tamaño. SHALL conservar la política común de fallos.

#### Scenario: Canal de factura con productor de comandos activo
- **WHEN** se despliega el coordinador y el participante de Facturación activos
- **THEN** existen `billing.checkout-commands` y `billing.checkout-commands-dlt` con seis particiones, sin compactación, y comandos con retención de siete días sin límite por tamaño
- **AND** Pedidos produce `IssueInvoice` con clave sagaId y el coordinador interpreta `InvoiceIssued`; Facturación consume con `billing-checkout` desde earliest, sin auto-commit ni autocreación, y Pedidos sigue declarando respuestas y su DLT

#### Scenario: Veneno y caída del destino de fallos no pierden comandos
- **WHEN** llega un comando inválido o incompatible y su destino de fallos no confirma la conservación
- **THEN** no se avanza su offset hasta conservarlo con clave, contenido recuperable, partición y cabeceras de origen
- **AND** veneno no tiene reintentos; infraestructura se reintenta sin agotamiento con espera acotada a 30 s, e inesperadas tienen tres reintentos sin que infraestructura reinicie su presupuesto
- **AND** el comando rechazado no cambia factura, pedido, stock ni dinero y no produce respuesta de negocio
