# Spec Delta

## Purpose

Ampliar el contrato de eventos de Pedidos con un sexto tipo, `OrderRefunded`, autosuficiente para que un consumidor revierta la venta sin consultar ordering.

## REMOVED Requirements

### Requirement: Sobre versionado independiente del agregado
**Reason:** El contrato pasa de cinco a seis tipos con `OrderRefunded`; el escenario "Los cinco tipos tienen contrato y ejemplo" deja de ser cierto.
**Migration:** Sustituido por "Sobre versionado de los seis tipos", con el mismo sobre y los escenarios de versión y rechazo sin cambios.

## MODIFIED Requirements

### Requirement: Transiciones con estados explícitos
Los eventos de transición SHALL llevar `aggregateVersion` entero mayor que 1 y `fromStatus` en PENDING, PAYING, PAID, SHIPPED, CANCELLED o REFUNDED, sin restringir el origen por tipo. `toStatus` SHALL ser PAYING para inicio, PENDING para abandono, PAID para confirmación, CANCELLED para cancelación y REFUNDED para reembolso. SHALL conservar `occurredAt` para el historial. El contrato valida la forma; las transiciones permitidas corresponden al dominio.

#### Scenario: Estados de origen independientes de la transición
- **WHEN** se valida cada tipo de transición, incluido el reembolso, con cualquiera de los seis estados de origen conocidos, su destino fijo y una versión de agregado mayor que 1
- **THEN** el contrato admite todos esos orígenes, incluido un reembolso desde PAYING
- **AND** aceptar la forma del evento no autoriza esa operación en el dominio

#### Scenario: Forma de transición incompatible se rechaza
- **WHEN** una transición, incluido un reembolso, contiene un origen desconocido, un destino distinto al fijado por su tipo o `aggregateVersion` menor o igual que 1
- **THEN** la validación de contrato falla e identifica el campo incompatible

## ADDED Requirements

### Requirement: Sobre versionado de los seis tipos
Cada tipo SHALL disponer de un esquema y un ejemplo JSON en `api/events/`. El sobre SHALL requerir `eventId` y `orderId` como UUID, `type`, `version` igual a 1, `occurredAt` como fecha-hora con zona, `aggregateVersion` entero positivo y `payload`. `version` identifica el contrato; `aggregateVersion` identifica la transición del pedido y no es un offset. Esta versión SHALL declarar seis tipos, incluido `OrderRefunded`, y SHALL no declarar un tipo de importación.

#### Scenario: Los seis tipos tienen contrato y ejemplo
- **WHEN** se inspecciona esta versión del contrato
- **THEN** existen pares de esquema y ejemplo para `OrderPlaced`, `OrderPaymentStarted`, `OrderPaymentAbandoned`, `OrderConfirmed`, `OrderCancelled` y `OrderRefunded`
- **AND** cada esquema fija su propio `type` y `version` y cada ejemplo declara todos los campos obligatorios
- **AND** esta versión no declara un tipo de importación

#### Scenario: Versión contractual distinta de la versión del pedido
- **WHEN** se valida una confirmación con `version` 1 y `aggregateVersion` 5
- **THEN** el contrato la admite sin exigir que ambas versiones coincidan

#### Scenario: Sobre incompleto o incompatible se rechaza
- **WHEN** falta un campo obligatorio, un UUID o fecha es inválido, `version` es 99, el tipo no corresponde al esquema o la versión del agregado es cero o fraccionaria
- **THEN** la validación de contrato falla e identifica el campo incompatible

### Requirement: Reembolso autosuficiente con líneas
`OrderRefunded` SHALL fijar `toStatus` a REFUNDED y SHALL incluir en `payload` las líneas no vacías del pedido con `productId` UUID y `quantity` entera positiva, sin necesitar consultar ordering. SHALL no incluir `fixedAmount` ni datos personales. El reembolso SHALL conservar el `fromStatus` real del pedido, PAID o SHIPPED, sin recalcular precios ni cantidades.

#### Scenario: Reembolso conserva estado previo y líneas
- **WHEN** se valida el ejemplo de reembolso
- **THEN** contiene `toStatus` REFUNDED, `fromStatus` el estado previo real y las líneas necesarias para revertir la venta
- **AND** no incluye importe ni datos personales

#### Scenario: Reembolso sin líneas o con cantidad inválida se rechaza
- **WHEN** un reembolso carece de líneas o contiene cantidad cero o fraccionaria
- **THEN** la validación falla e identifica el campo incompatible
