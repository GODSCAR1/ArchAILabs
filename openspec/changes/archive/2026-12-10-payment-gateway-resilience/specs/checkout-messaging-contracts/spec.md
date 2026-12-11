# Spec Delta

## MODIFIED Requirements

### Requirement: Diez mensajes remotos con contratos autónomos

Los cuatro comandos y las siete respuestas de checkout SHALL tener un esquema JSON Schema draft 2020-12 autónomo y un ejemplo por tipo en `api/events/`, según la sección «Comandos y respuestas del checkout» de `docs/events.md`. Los esquemas SHALL admitir campos adicionales y mantener requeridos, tipos y nulabilidad al evolucionar. Los comandos locales SHALL no tener contrato de transporte.

#### Scenario: Diez tipos remotos tienen esquema y ejemplo
- **WHEN** se inspeccionan los contratos del checkout
- **THEN** existen pares v1 para ReserveStock, ReleaseStock, CapturePayment, RefundPayment, StockReserved, StockRejected, PaymentCaptured, PaymentDeclined, PaymentUnavailable, PaymentRefunded y StockReleased
- **AND** cada esquema es autónomo, fija su tipo y versión y admite campos adicionales
- **AND** ConfirmOrder, RejectOrder y AlertCompensationStuck no tienen contrato remoto

### Requirement: Cuerpos mínimos de comandos y respuestas

ReserveStock SHALL incluir líneas no vacías con `productId` UUID y `quantity` entera positiva, sin productos repetidos. CapturePayment SHALL incluir total y moneda. StockRejected SHALL incluir uno de INSUFFICIENT_STOCK, UNKNOWN_PRODUCT o RESERVATION_CANCELLED. PaymentUnavailable SHALL incluir uno de PAYMENT_GATEWAY_UNAVAILABLE o PAYMENT_CAPACITY_EXCEEDED. Los demás tipos SHALL tener un ejemplo con `payload` vacío, sin exigir datos adicionales ni incluir información personal.

#### Scenario: Reserva conserva productos y cantidades válidas
- **WHEN** se valida el ejemplo ReserveStock
- **THEN** contiene las líneas del pedido, cantidades positivas y productos distintos
- **AND** no contiene nombres ni datos personales

#### Scenario: Líneas y motivo incompatibles se rechazan
- **WHEN** una reserva carece de líneas válidas, repite producto, StockRejected tiene un motivo fuera de sus tres valores o PaymentUnavailable tiene un motivo fuera de sus dos valores
- **THEN** el esquema o la comprobación contractual complementaria rechaza el mensaje

## ADDED Requirements

### Requirement: Respuesta de pago no disponible con motivo

La respuesta de pago no disponible SHALL llevar en su payload el motivo por el que no se cobró: pasarela no disponible o capacidad excedida. SHALL usar el sobre v1 de respuestas con sagaId como clave, sin orderId ni datos personales, y admitir campos adicionales.

#### Scenario: Pago no disponible conserva motivo y correlación
- **WHEN** se valida el ejemplo de respuesta de pago no disponible
- **THEN** contiene sobre v1, sagaId como clave y el motivo en el payload
- **AND** no contiene orderId, importes ni datos personales
