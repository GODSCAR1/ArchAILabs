# checkout-messaging-contracts Specification

## Purpose
Fijar un lenguaje de mensajes versionados entre el coordinador del checkout y sus participantes, con ejemplos verificables, correlación inequívoca y responsabilidades de transporte documentadas antes de activar productores.

## Requirements

### Requirement: Diez mensajes remotos con contratos autónomos

Los cuatro comandos y las seis respuestas de checkout SHALL tener un esquema JSON Schema draft 2020-12 autónomo y un ejemplo por tipo en `api/events/`, según la sección «Comandos y respuestas del checkout» de `docs/events.md`. Los esquemas SHALL admitir campos adicionales y mantener requeridos, tipos y nulabilidad al evolucionar. Los comandos locales SHALL no tener contrato de transporte.

#### Scenario: Diez tipos remotos tienen esquema y ejemplo
- **WHEN** se inspeccionan los contratos del checkout
- **THEN** existen pares v1 para ReserveStock, ReleaseStock, CapturePayment, RefundPayment, StockReserved, StockRejected, PaymentCaptured, PaymentDeclined, PaymentRefunded y StockReleased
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

ReserveStock SHALL incluir líneas no vacías con `productId` UUID y `quantity` entera positiva, sin productos repetidos. CapturePayment SHALL incluir total y moneda. StockRejected SHALL incluir uno de INSUFFICIENT_STOCK, UNKNOWN_PRODUCT o RESERVATION_CANCELLED. Los demás tipos SHALL tener un ejemplo con `payload` vacío, sin exigir datos adicionales ni incluir información personal.

#### Scenario: Reserva conserva productos y cantidades válidas
- **WHEN** se valida el ejemplo ReserveStock
- **THEN** contiene las líneas del pedido, cantidades positivas y productos distintos
- **AND** no contiene nombres ni datos personales

#### Scenario: Líneas y motivo incompatibles se rechazan
- **WHEN** una reserva carece de líneas válidas, repite producto o StockRejected tiene un motivo fuera de sus tres valores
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
