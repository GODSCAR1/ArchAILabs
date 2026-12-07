# order-events-contract Specification

## Purpose
Proporcionar un contrato de integración versionado de los eventos de Pedidos, con ejemplos verificables y un topic apto para su futura distribución y reconstrucción de vistas.

## Requirements

### Requirement: Topic de Pedidos declarado por su productor

ordering-service SHALL declarar `ordering.order-events` con seis particiones, clave contractual `orderId`, `retention.ms=-1`, sin eliminación por tamaño ni compactación. La documentación SHALL identificar productor, consumidores y los siete tipos, incluido OrderRejected. Los consumidores SHALL declarar sus DLT en su configuración propia, no en la declaración del topic del productor.

#### Scenario: Topic disponible con historial retenido
- **WHEN** arranca ordering-service configurado contra un broker local disponible y se describe su topic
- **THEN** existe `ordering.order-events` con seis particiones, `retention.ms=-1`, `retention.bytes=-1` y `cleanup.policy=delete`

#### Scenario: Declaración exclusiva del topic del productor
- **WHEN** se inspecciona la declaración de topics de ordering
- **THEN** declara `ordering.order-events` con seis particiones y sin límite de retención ni compactación
- **AND** la declaración no crea `ordering.order-events-dlt`

### Requirement: Snapshot de creación suficiente para reconstruir

`OrderPlaced` SHALL tener `aggregateVersion` 1 y contener en `payload` `customerId`, `customerName`, `placedAt` y líneas no vacías con `productId`, `quantity` y `productName`. Los nombres SHALL aceptar null explícito. `placedAt` SHALL conservar el instante de `occurredAt`; productos y cantidades SHALL reproducir el pedido sin duplicar productos. El estado inicial es PENDING.

#### Scenario: Creación conserva los datos capturados
- **WHEN** se valida el ejemplo de creación
- **THEN** contiene el cliente, los nombres capturados, el instante original y las líneas necesarias para reconstruir resumen y detalle sin consultas a otros servicios
- **AND** las líneas identifican productos mediante `productId`, no mediante `sku`

#### Scenario: Nombres ausentes siguen siendo válidos
- **WHEN** se valida una creación con `customerName` null y `productName` null en una línea
- **THEN** se admite y conserva la ausencia explícita sin inventar nombres

### Requirement: Transiciones con estados explícitos

Las transiciones SHALL llevar `aggregateVersion` entero mayor que 1 y `fromStatus` en PENDING, PAYING, PAID, SHIPPED, CANCELLED o REFUNDED, sin restringir origen por tipo. Los destinos SHALL ser PAYING para inicio, PENDING para abandono, PAID para confirmación, CANCELLED para cancelación, REFUNDED para reembolso y REJECTED para rechazo. SHALL conservar `occurredAt`. El contrato valida forma, no autoriza transiciones; REJECTED terminal no amplía los orígenes v1 publicados.

#### Scenario: Estados de origen independientes de la transición
- **WHEN** se valida cada tipo de transición, incluidos reembolso y rechazo, con cualquiera de los seis estados de origen conocidos, su destino fijo y una versión de agregado mayor que 1
- **THEN** el contrato admite todos esos orígenes, incluido un reembolso desde PAYING
- **AND** aceptar la forma del evento no autoriza esa operación en el dominio

#### Scenario: Forma de transición incompatible se rechaza
- **WHEN** una transición, incluidos reembolso y rechazo, contiene un origen desconocido, un destino distinto al fijado por su tipo o `aggregateVersion` menor o igual que 1
- **THEN** la validación de contrato falla e identifica el campo incompatible

### Requirement: Líneas e importe autosuficientes para consumidores

`OrderConfirmed` y `OrderCancelled` SHALL incluir líneas no vacías con `productId` UUID y `quantity` entera positiva, sin necesitar consultar ordering. `OrderConfirmed` SHALL incluir `fixedAmount` decimal no negativo, con hasta dos decimales y diecisiete dígitos enteros. Las cantidades SHALL representar las líneas del pedido, no stock disponible.

#### Scenario: Confirmación conserva líneas e importe exacto
- **WHEN** se valida una confirmación con dos unidades de un producto e importe fijado 25.30
- **THEN** contiene esas unidades y ese importe, sin recalcular precios ni consultar otros servicios
- **AND** el importe cero también es válido

#### Scenario: Líneas o importe inválidos se rechazan
- **WHEN** una confirmación carece de importe o líneas, contiene cantidad cero o fraccionaria, o su importe es negativo, texto, excede el rango o tiene más de dos decimales significativos
- **THEN** la validación falla

### Requirement: Datos personales identificados y uso restringido

El contrato y su documentación SHALL marcar `customerId` y `customerName` como datos personales destinados solo a consumidores internos de ordering. SHALL registrar la decisión de retención indefinida y las alternativas de producción. El contrato de consumo futuro de catalog SHALL excluir su mapeo.

#### Scenario: Decisión de privacidad documentada
- **WHEN** se revisan el contrato y su documentación
- **THEN** los dos campos personales se identifican junto a los consumidores internos de resumen y detalle que los necesitan
- **AND** un ADR nuevo registra su presencia en el topic compartido con `retention.ms=-1` y que Kafka no permite borrar un mensaje concreto de forma selectiva
- **AND** recoge topic interno separado del contrato público o borrado criptográfico como alternativas para producción
- **AND** se exige que el futuro consumidor de catalog no mapee esos campos, sin afirmar que eso impida acceder a los bytes del topic

### Requirement: Ejemplos verificables y evolución aditiva

La verificación del productor SHALL validar todos los ejemplos contra sus esquemas y fallar ante pares ausentes o contenido inválido. Los esquemas SHALL admitir campos adicionales para permitir evolución aditiva, manteniendo campos requeridos, tipos y nulabilidad. Esta verificación SHALL funcionar sin broker ni bases de datos.

#### Scenario: Todos los ejemplos validan sin infraestructura
- **WHEN** se ejecuta la verificación del productor con los cinco pares de contrato
- **THEN** todos los ejemplos validan, sin conectarse a infraestructura ni serializar eventos reales
- **AND** eliminar un ejemplo o introducir uno incompatible hace fallar la verificación

#### Scenario: Campos adicionales compatibles
- **WHEN** se añade un campo desconocido al sobre, al payload o a una línea de un ejemplo válido
- **THEN** la validación lo admite sin alterar el significado de los campos existentes

### Requirement: Compatibilidad acotada con las proyecciones existentes

Los datos de los cinco tipos SHALL permitir conservar snapshots, estados, versiones, fechas e importes de las proyecciones actuales mediante adaptación de transporte, sin cambiar su resultado. La documentación SHALL declarar importados, reembolsos y datos históricos incompletos como pendientes antes de migrar completamente las proyecciones.

#### Scenario: Correspondencia documentada sin prometer replay histórico completo
- **WHEN** se revisa la correspondencia del contrato con las necesidades de proyección
- **THEN** se identifica cómo obtener cabecera, estado, snapshot e importe desde los cinco tipos
- **AND** se documenta que los tipos importados y reembolsados y las confirmaciones históricas incompletas aún requieren resolución
- **AND** este change no sustituye los consumidores ni promete reconstruir todo el histórico únicamente con estos cinco tipos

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

### Requirement: Reembolso autosuficiente con líneas
`OrderRefunded` SHALL fijar `toStatus` a REFUNDED y SHALL incluir en `payload` las líneas no vacías del pedido con `productId` UUID y `quantity` entera positiva, sin necesitar consultar ordering. SHALL no incluir `fixedAmount` ni datos personales. El reembolso SHALL conservar el `fromStatus` real del pedido, PAID o SHIPPED, sin recalcular precios ni cantidades.

#### Scenario: Reembolso conserva estado previo y líneas
- **WHEN** se valida el ejemplo de reembolso
- **THEN** contiene `toStatus` REFUNDED, `fromStatus` el estado previo real y las líneas necesarias para revertir la venta
- **AND** no incluye importe ni datos personales

#### Scenario: Reembolso sin líneas o con cantidad inválida se rechaza
- **WHEN** un reembolso carece de líneas o contiene cantidad cero o fraccionaria
- **THEN** la validación falla e identifica el campo incompatible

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

### Requirement: Rechazo compatible con consumidores y productor activos

La documentación SHALL describir el productor activo de OrderRejected desde PENDING y su interpretación por Catálogo, resumen, detalle y ventas diarias. La verificación SHALL validar el ejemplo, su evolución aditiva y su aceptación por los cuatro consumidores. La compatibilidad de los consumidores SHALL preceder a la activación de productores.

#### Scenario: Contrato de rechazo y su productor activo
- **WHEN** se cotejan el contrato de rechazo y su documentación
- **THEN** figuran el productor activo, los cuatro consumidores, sagaId y motivo original en el contenido, y las reglas de interpretación del rechazo
- **AND** la documentación no promete una entrega sin productor; esta comprobación no modifica pedido ni stock

#### Scenario: Consumidores activos aceptan rechazo con campos adicionales
- **WHEN** Catálogo, resumen, detalle y ventas diarias reciben un rechazo válido con campos adicionales en el sobre y contenido
- **THEN** los cuatro lo aceptan conservando su interpretación vigente, sin consultas al productor ni cambios de contrato
- **AND** el pedido y el stock no cambian por interpretar el rechazo; solo se actualizan las vistas de cada consumidor
