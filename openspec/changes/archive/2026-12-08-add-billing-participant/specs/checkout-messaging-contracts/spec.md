# Spec Delta

## ADDED Requirements

### Requirement: Contratos autónomos de emisión simulada

IssueInvoice e InvoiceIssued SHALL tener contratos v1 y ejemplos verificables, sin modificar los diez mensajes previos. SHALL usar eventId, type, version, occurredAt, sagaId y payload; solo el comando requiere orderId en el sobre. IssueInvoice SHALL llevar total y currency; InvoiceIssued, invoiceId e issuedAt. SHALL admitir campos adicionales y excluir datos personales en su producción.

#### Scenario: Contratos de factura conservan correlación e importe
- **WHEN** se validan los dos ejemplos de facturación
- **THEN** el comando contiene orderId, total exacto entre cero y 99999999999999999.99 con hasta dos decimales significativos y moneda de tres letras mayúsculas
- **AND** la respuesta identifica la factura y su fecha original; ambos llevan sagaId y sobre v1, sin versión del pedido, datos personales ni respuesta de rechazo
- **AND** campos adicionales son admitidos y los diez pares publicados siguen idénticos

#### Scenario: Mensaje de factura inválido no produce efectos
- **WHEN** faltan campos requeridos o son inválidos UUID, fecha con zona, tipo, versión, importe, moneda o clave distinta de sagaId
- **THEN** la frontera rechaza el mensaje como anomalía, sin factura ni respuesta de negocio y sin alterar pedido, stock o dinero
- **AND** la comprobación de contratos detecta campos ausentes, null, versión fraccionaria, ejemplo ausente e importe fuera de rango sin necesitar infraestructura

### Requirement: Canal de Facturación con responsabilidades explícitas

Facturación SHALL declarar billing.checkout-commands y su DLT, consumir con billing-checkout y responder por ordering.checkout-replies, propiedad de Pedidos. SHALL usar clave sagaId, seis particiones y canales sin compactación; los comandos retienen siete días sin límite por tamaño. SHALL conservar la política común de fallos y distinguir disponibilidad del participante de activación de la SAGA.

#### Scenario: Canal de factura queda preparado sin productor de comandos activo
- **WHEN** se despliega el participante de Facturación
- **THEN** existen billing.checkout-commands y billing.checkout-commands-dlt con seis particiones, sin compactación, y comandos con retención de siete días sin límite por tamaño
- **AND** consume con billing-checkout desde earliest, sin auto-commit ni autocreación; Pedidos sigue declarando respuestas y su DLT
- **AND** la documentación distingue al participante activo del futuro productor de IssueInvoice y no anuncia que el coordinador ya interpreta InvoiceIssued

#### Scenario: Veneno y caída del destino de fallos no pierden comandos
- **WHEN** llega un comando inválido o incompatible y su destino de fallos no confirma la conservación
- **THEN** no se avanza su offset hasta conservarlo con clave, contenido recuperable, partición y cabeceras de origen
- **AND** veneno no tiene reintentos; infraestructura se reintenta sin agotamiento con espera acotada a 30 s, e inesperadas tienen tres reintentos sin que infraestructura reinicie su presupuesto
- **AND** el comando rechazado no cambia factura, pedido, stock ni dinero y no produce respuesta de negocio
