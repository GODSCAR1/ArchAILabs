# checkout-messaging-contracts Specification

## Purpose
Fijar un lenguaje de mensajes versionados entre el coordinador del checkout y sus participantes, con ejemplos verificables, correlación inequívoca y responsabilidades de transporte documentadas antes de activar productores.

## Requirements

### Requirement: Diez mensajes remotos con contratos autónomos

Los cuatro comandos y las siete respuestas de checkout SHALL tener un esquema JSON Schema draft 2020-12 autónomo y un ejemplo por tipo en `api/events/`, según la sección «Comandos y respuestas del checkout» de `docs/events.md`. Los esquemas SHALL admitir campos adicionales y mantener requeridos, tipos y nulabilidad al evolucionar. Los comandos locales SHALL no tener contrato de transporte.

#### Scenario: Diez tipos remotos tienen esquema y ejemplo
- **WHEN** se inspeccionan los contratos del checkout
- **THEN** existen pares v1 para ReserveStock, ReleaseStock, CapturePayment, RefundPayment, StockReserved, StockRejected, PaymentCaptured, PaymentDeclined, PaymentUnavailable, PaymentRefunded y StockReleased
- **AND** cada esquema es autónomo, fija su tipo y versión y admite campos adicionales
- **AND** ConfirmOrder, RejectOrder y AlertCompensationStuck no tienen contrato remoto

### Requirement: Sobre mínimo correlacionado por saga

Cada mensaje SHALL requerir `eventId` UUID, `type`, `version` igual a 1, `occurredAt` con zona, `sagaId` UUID y `payload` objeto. Solo los comandos SHALL requerir `orderId` UUID. Los ejemplos SHALL omitir `aggregateVersion` e identificadores adicionales. `eventId` identifica el mensaje para deduplicación; `sagaId` correlaciona la compra y es la clave de partición.

#### Scenario: Sobre distingue comandos de respuestas
- **WHEN** se validan los diez ejemplos
- **THEN** todos contienen el sobre común y solo los cuatro comandos contienen orderId
- **AND** no contienen aggregateVersion ni identificadores de pago, reserva o causalidad

#### Scenario: Sobre inválido se rechaza e identifica el campo
- **WHEN** falta un campo obligatorio o su UUID, fecha, tipo o versión contractual es inválido
- **THEN** la validación identifica el campo incompatible

### Requirement: Cuerpos mínimos de comandos y respuestas

ReserveStock SHALL incluir líneas no vacías con `productId` UUID y `quantity` entera positiva, sin productos repetidos. CapturePayment SHALL incluir total y moneda. StockRejected SHALL incluir uno de INSUFFICIENT_STOCK, UNKNOWN_PRODUCT o RESERVATION_CANCELLED. PaymentUnavailable SHALL incluir uno de PAYMENT_GATEWAY_UNAVAILABLE o PAYMENT_CAPACITY_EXCEEDED. Los demás tipos SHALL tener un ejemplo con `payload` vacío, sin exigir datos adicionales ni incluir información personal.

#### Scenario: Reserva conserva productos y cantidades válidas
- **WHEN** se valida el ejemplo ReserveStock
- **THEN** contiene las líneas del pedido, cantidades positivas y productos distintos
- **AND** no contiene nombres ni datos personales

#### Scenario: Líneas y motivo incompatibles se rechazan
- **WHEN** una reserva carece de líneas válidas, repite producto, StockRejected tiene un motivo fuera de sus tres valores o PaymentUnavailable tiene un motivo fuera de sus dos valores
- **THEN** el esquema o la comprobación contractual complementaria rechaza el mensaje

### Requirement: Importe de captura compatible con la confirmación

El contrato CapturePayment SHALL aceptar total numérico no negativo de hasta diecisiete dígitos enteros y dos decimales significativos, y moneda de tres letras mayúsculas. La documentación SHALL exigir validar ese límite al construir el mensaje en su futura frontera de salida, sin redondear, recalcular ni cambiar el dominio del checkout.

#### Scenario: Captura conserva importe exacto incluido cero
- **WHEN** se valida CapturePayment con total 25.30, cero o 99999999999999999.99 y moneda EUR
- **THEN** el contrato admite el mensaje sin transformar el importe

#### Scenario: Captura fuera de contrato se rechaza
- **WHEN** el total es negativo, texto, excede el máximo o tiene más de dos decimales significativos, o la moneda no tiene tres letras mayúsculas
- **THEN** la validación rechaza el mensaje e identifica el campo incompatible

### Requirement: Correspondencia documentada de reserva cancelada

La documentación SHALL definir RESERVATION_CANCELLED como reserva impedida por una liberación anterior a su creación, no como timeout decidido por Inventario. SHALL exigir que la futura frontera de respuestas de ordering lo traduzca al motivo interno INVENTORY_TIMEOUT, sin ampliar los motivos del dominio del checkout.

#### Scenario: Reserva cancelada tiene traducción contractual explícita
- **WHEN** se revisa la correspondencia documentada de StockRejected con RESERVATION_CANCELLED
- **THEN** Inventario describe la marca de liberación previa y ordering lo traduce a INVENTORY_TIMEOUT
- **AND** se explica que el timeout ya abandonó la espera de reserva y la respuesta tardía se ignora

### Requirement: Topología de checkout documentada antes de activarse

La sección «Comandos y respuestas del checkout» de `docs/events.md` SHALL fijar los tres topics aceptados, clave sagaId, seis particiones, retención de siete días, sin límite por tamaño ni compactación, productores, declarantes y grupos. SHALL distinguirlos del historial de Pedidos y asignar su declaración al primer change que los use, sin activarlos en esta entrega.

#### Scenario: Topics tienen retención y responsables inequívocos
- **WHEN** se coteja la tabla de topics del checkout
- **THEN** identifica inventory.checkout-commands, payments.checkout-commands y ordering.checkout-replies con retention.ms=604800000, retention.bytes=-1 y cleanup.policy=delete
- **AND** fija grupos inventory-checkout, payments-checkout y checkout-orchestrator
- **AND** asigna declaraciones a inventario 3b, pagos 3a y orquestador respectivamente
- **AND** explica que un relanzamiento emite un mensaje nuevo y no reconstruye desde estos topics

### Requirement: Verificación contractual y documental sin infraestructura

La verificación SHALL validar los diez ejemplos y los propios esquemas, detectar pares ausentes o inválidos y cotejar tipos, campos, límites, motivos y topología con `docs/events.md`. SHALL probar evolución aditiva en sobre, payload y líneas sin conectarse a infraestructura ni producir comandos o respuestas.

#### Scenario: Ejemplos de checkout validan sin infraestructura
- **WHEN** se ejecuta la verificación de contratos del checkout
- **THEN** validan los diez pares y fallan las variantes sin ejemplo o con contenido inválido
- **AND** campos adicionales en sobre, payload y líneas siguen siendo válidos

#### Scenario: Documentación de checkout coincide con los contratos
- **WHEN** se cotejan esquemas y ejemplos con la sección de checkout
- **THEN** coinciden inventario de tipos, campos requeridos, límites, motivos y configuración contractual de topics y DLT
- **AND** consta la traducción RESERVATION_CANCELLED a INVENTORY_TIMEOUT

### Requirement: Fallos de checkout con consumidores activos

La documentación SHALL identificar para cada canal de checkout su consumidor activo y destino de fallos con sufijo `-dlt`. SHALL conservar la política común: veneno sin reintentos, infraestructura sin agotamiento, inesperadas con tres reintentos y entrega confirmada al destino de fallos antes de avanzar.

#### Scenario: DLT y reintentos quedan definidos con el orquestador activo
- **WHEN** se revisa la topología contractual de checkout
- **THEN** los tres canales tienen destino de fallos, responsable y política común documentados
- **AND** consta la activación del orquestador y de los participantes, sin presentarlos como consumidores futuros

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

### Requirement: Respuesta de pago no disponible con motivo

La respuesta de pago no disponible SHALL llevar en su payload el motivo por el que no se cobró: pasarela no disponible o capacidad excedida. SHALL usar el sobre v1 de respuestas con sagaId como clave, sin orderId ni datos personales, y admitir campos adicionales.

#### Scenario: Pago no disponible conserva motivo y correlación
- **WHEN** se valida el ejemplo de respuesta de pago no disponible
- **THEN** contiene sobre v1, sagaId como clave y el motivo en el payload
- **AND** no contiene orderId, importes ni datos personales
