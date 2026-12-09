# Spec Delta

## RENAMED Requirements

- FROM: `### Requirement: Sobre versionado de los seis tipos`
- TO: `### Requirement: Sobre versionado de los eventos de Pedidos`

## MODIFIED Requirements

### Requirement: Topic de Pedidos declarado por su productor

ordering-service SHALL declarar `ordering.order-events` con seis particiones, clave contractual `orderId`, `retention.ms=-1`, sin eliminación por tamaño ni compactación. La documentación SHALL identificar productor, consumidores y los siete tipos, incluido OrderRejected. Los consumidores SHALL declarar sus DLT en su configuración propia, no en la declaración del topic del productor.

#### Scenario: Topic disponible con historial retenido
- **WHEN** arranca ordering-service configurado contra un broker local disponible y se describe su topic
- **THEN** existe `ordering.order-events` con seis particiones, `retention.ms=-1`, `retention.bytes=-1` y `cleanup.policy=delete`

#### Scenario: Declaración exclusiva del topic del productor
- **WHEN** se inspecciona la declaración de topics de ordering
- **THEN** declara `ordering.order-events` con seis particiones y sin límite de retención ni compactación
- **AND** la declaración no crea `ordering.order-events-dlt`

### Requirement: Transiciones con estados explícitos

Las transiciones SHALL llevar `aggregateVersion` entero mayor que 1 y `fromStatus` en PENDING, PAYING, PAID, SHIPPED, CANCELLED o REFUNDED, sin restringir origen por tipo. Los destinos SHALL ser PAYING para inicio, PENDING para abandono, PAID para confirmación, CANCELLED para cancelación, REFUNDED para reembolso y REJECTED para rechazo. SHALL conservar `occurredAt`. El contrato valida forma, no autoriza transiciones; REJECTED terminal no amplía los orígenes v1 publicados.

#### Scenario: Estados de origen independientes de la transición
- **WHEN** se valida cada tipo de transición, incluidos reembolso y rechazo, con cualquiera de los seis estados de origen conocidos, su destino fijo y una versión de agregado mayor que 1
- **THEN** el contrato admite todos esos orígenes, incluido un reembolso desde PAYING
- **AND** aceptar la forma del evento no autoriza esa operación en el dominio

#### Scenario: Forma de transición incompatible se rechaza
- **WHEN** una transición, incluidos reembolso y rechazo, contiene un origen desconocido, un destino distinto al fijado por su tipo o `aggregateVersion` menor o igual que 1
- **THEN** la validación de contrato falla e identifica el campo incompatible

### Requirement: Sobre versionado de los eventos de Pedidos

Cada tipo SHALL tener esquema y ejemplo JSON en `api/events/`. El sobre SHALL requerir `eventId` y `orderId` UUID, `type`, `version` igual a 1, `occurredAt` con zona, `aggregateVersion` entero positivo y `payload`. `version` identifica el contrato; `aggregateVersion`, la transición, no un offset. Los seis tipos publicados SHALL conservarse y SHALL añadirse OrderRejected como séptimo tipo, sin declarar un tipo de importación.

#### Scenario: Los seis tipos tienen contrato y ejemplo
- **WHEN** se inspecciona esta versión del contrato
- **THEN** existen pares de esquema y ejemplo para OrderPlaced, OrderPaymentStarted, OrderPaymentAbandoned, OrderConfirmed, OrderCancelled y OrderRefunded, intactos
- **AND** cada esquema fija su propio tipo y versión y cada ejemplo declara todos los campos obligatorios
- **AND** esta versión no declara un tipo de importación

#### Scenario: Versión contractual distinta de la versión del pedido
- **WHEN** se valida una confirmación con `version` 1 y `aggregateVersion` 5
- **THEN** el contrato la admite sin exigir que ambas versiones coincidan

#### Scenario: Sobre incompleto o incompatible se rechaza
- **WHEN** falta un campo obligatorio, un UUID o fecha es inválido, `version` es 99, el tipo no corresponde al esquema o la versión del agregado es cero o fraccionaria
- **THEN** la validación de contrato falla e identifica el campo incompatible

## ADDED Requirements

### Requirement: Rechazo autosuficiente con motivo y saga

OrderRejected v1 SHALL conservar el sobre de Pedidos y requerir en payload `sagaId` UUID, `reason`, `fromStatus`, `toStatus` REJECTED y líneas no vacías con `productId` UUID y `quantity` entera positiva, sin productos repetidos. `reason` SHALL ser INSUFFICIENT_STOCK, UNKNOWN_PRODUCT, PAYMENT_DECLINED, INVENTORY_TIMEOUT o PAYMENT_TIMEOUT. El ejemplo SHALL no incluir importes ni datos personales.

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

### Requirement: Nuevo destino sin reescribir contratos publicados

Los seis esquemas v1 anteriores SHALL permanecer intactos. REJECTED SHALL aparecer solo como destino fijo del nuevo esquema, no en sus estados de origen ni en los de esquemas anteriores. La sección de evolución de `docs/events.md` SHALL explicar esta excepción terminal y mantener la admisión de campos adicionales.

#### Scenario: Rechazo terminal no amplía los orígenes publicados
- **WHEN** se comparan los esquemas de Pedidos con la versión anterior al cambio
- **THEN** solo se añade el par OrderRejected y los seis esquemas anteriores siguen idénticos
- **AND** el nuevo esquema admite los seis orígenes previos y fija REJECTED como destino

### Requirement: Consumidores de rechazo preparados antes del productor

La documentación SHALL registrar cómo Catálogo, resumen, detalle y ventas diarias interpretan OrderRejected y exigir su despliegue antes de habilitar el productor futuro. La verificación SHALL validar el ejemplo y su evolución aditiva, cotejar esquema con documentación y comprobar aceptación por los cuatro consumidores. Esta entrega SHALL no publicar OrderRejected desde código productivo.

#### Scenario: Contrato de rechazo precede a su publicación productiva
- **WHEN** se verifica la preparación de los consumidores con el ejemplo OrderRejected
- **THEN** los cuatro lo interpretan según su función y los campos adicionales no rompen la aceptación
- **AND** la documentación fija consumidores antes que productor y no afirma que ya se publique
- **AND** ningún productor de esta entrega emite OrderRejected
