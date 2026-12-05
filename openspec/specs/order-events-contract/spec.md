# order-events-contract Specification

## Purpose
Proporcionar un contrato de integración versionado de los eventos de Pedidos, con ejemplos verificables y un topic apto para su futura distribución y reconstrucción de vistas.

## Requirements

### Requirement: Topic de Pedidos declarado por su productor

ordering-service SHALL declarar `ordering.order-events` con seis particiones, clave contractual `orderId`, `retention.ms=-1`, sin eliminación por tamaño ni compactación. La documentación SHALL identificar productor, consumidores previstos y los cinco tipos de esta versión. El DLT SHALL quedar a cargo de catalog-service en otro change.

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
Los eventos de transición SHALL llevar `aggregateVersion` entero mayor que 1 y `fromStatus` en PENDING, PAYING, PAID, SHIPPED, CANCELLED o REFUNDED, sin restringir el origen por tipo. `toStatus` SHALL ser PAYING para inicio, PENDING para abandono, PAID para confirmación, CANCELLED para cancelación y REFUNDED para reembolso. SHALL conservar `occurredAt` para el historial. El contrato valida la forma; las transiciones permitidas corresponden al dominio.

#### Scenario: Estados de origen independientes de la transición
- **WHEN** se valida cada tipo de transición, incluido el reembolso, con cualquiera de los seis estados de origen conocidos, su destino fijo y una versión de agregado mayor que 1
- **THEN** el contrato admite todos esos orígenes, incluido un reembolso desde PAYING
- **AND** aceptar la forma del evento no autoriza esa operación en el dominio

#### Scenario: Forma de transición incompatible se rechaza
- **WHEN** una transición, incluido un reembolso, contiene un origen desconocido, un destino distinto al fijado por su tipo o `aggregateVersion` menor o igual que 1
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
