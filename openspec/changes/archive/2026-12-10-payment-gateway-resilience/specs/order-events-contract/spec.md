# Spec Delta

## MODIFIED Requirements

### Requirement: Rechazo autosuficiente con motivo y saga

OrderRejected v1 SHALL conservar el sobre de Pedidos y requerir en payload `sagaId` UUID, `reason`, `fromStatus`, `toStatus` REJECTED y líneas no vacías con `productId` UUID y `quantity` entera positiva, sin productos repetidos. `reason` SHALL ser INSUFFICIENT_STOCK, UNKNOWN_PRODUCT, PAYMENT_DECLINED, PAYMENT_GATEWAY_UNAVAILABLE, PAYMENT_CAPACITY_EXCEEDED, INVENTORY_TIMEOUT o PAYMENT_TIMEOUT. El ejemplo SHALL no incluir importes ni datos personales.

#### Scenario: Rechazo conserva saga motivo y líneas
- **WHEN** se valida el ejemplo OrderRejected
- **THEN** existe el par de esquema y ejemplo de OrderRejected v1 junto a los seis anteriores
- **AND** identifica pedido, transición y fecha en el sobre y saga, motivo original, estados y líneas en payload
- **AND** sagaId está en payload, no sustituye orderId como clave del topic
- **AND** no contiene importe ni datos personales

#### Scenario: Rechazo incompleto o con motivo inválido no valida
- **WHEN** faltan sagaId, motivo o líneas, un identificador es inválido, una cantidad no es positiva entera, se repite producto o el motivo no pertenece al vocabulario del rechazo
- **THEN** falla la validación del esquema o la comprobación contractual complementaria
- **AND** RESERVATION_CANCELLED no es un motivo válido de OrderRejected

## ADDED Requirements

### Requirement: Motivos de indisponibilidad en el progreso de compra

El vocabulario de motivo del progreso de compra SHALL admitir, de forma aditiva, pasarela no disponible y capacidad excedida junto a los motivos existentes, sin alterar los valores previos. Los consumidores SHALL aceptar los motivos nuevos sin rechazar el progreso.

#### Scenario: Progreso con motivo de indisponibilidad valida
- **WHEN** se valida un progreso con motivo de pasarela no disponible o de capacidad excedida
- **THEN** el contrato admite el motivo nuevo y conserva los motivos anteriores
- **AND** pedido, stock, dinero y vistas permanecen sin cambios por validar el mensaje
