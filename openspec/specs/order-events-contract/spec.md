# order-events-contract Specification

## Purpose
Proporcionar un contrato de integración versionado de los eventos de Pedidos, con ejemplos verificables y un topic apto para su futura distribución y reconstrucción de vistas.

## Requirements

### Requirement: Topic de Pedidos declarado por su productor

ordering-service SHALL declarar `ordering.order-events` con seis particiones, clave contractual `orderId`, `retention.ms=-1`, sin eliminación por tamaño ni compactación. La documentación SHALL identificar productor, consumidores y los ocho tipos, incluido OrderCheckoutProgressed. Los consumidores SHALL declarar sus DLT en su configuración propia, no en la declaración del topic del productor.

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

Cada tipo SHALL tener esquema y ejemplo JSON. El sobre SHALL requerir `eventId` y `orderId` UUID, `type`, `version`, `occurredAt` con zona, `aggregateVersion` entero positivo y `payload`. Los siete tipos de ciclo de vida conservan version 1; OrderCheckoutProgressed admite v1 y v2 con contratos separados. Su aggregateVersion observa el pedido sin incrementarlo; sagaVersion y stepIndex ordenan el progreso. SHALL no declarar un tipo de importación.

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
- **AND** pedido, stock y vistas permanecen sin cambios

#### Scenario: Solo el progreso incorpora versión contractual dos
- **WHEN** se validan un progreso v2 y una confirmación con version 2
- **THEN** el progreso es válido con su contrato v2 y la confirmación sigue siendo incompatible
- **AND** permanecen intactos los ocho pares v1 publicados y las validaciones no modifican pedido ni stock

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

### Requirement: Nuevo destino sin reescribir contratos publicados

Los siete esquemas v1 previos SHALL permanecer intactos al añadir el progreso. REJECTED SHALL seguir siendo solo destino fijo de OrderRejected, no estado de origen en contratos publicados. El nuevo evento de progreso SHALL no introducir destinos ni transiciones del pedido. La documentación SHALL mantener evolución aditiva y distinguir el vocabulario de SAGA.

#### Scenario: Rechazo terminal no amplía los orígenes publicados
- **WHEN** se comparan los contratos de ciclo de vida con la versión anterior a esta entrega
- **THEN** los siete pares publicados permanecen idénticos y solo se añade el par de progreso
- **AND** OrderRejected sigue admitiendo los seis orígenes previos y fijando REJECTED como destino, sin ampliar esos orígenes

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

### Requirement: Contrato aditivo de progreso de compra

OrderCheckoutProgressed v1 SHALL requerir sagaId, sagaVersion positiva, stepIndex no negativo, step cerrado, estado posterior y reintentos de 0 a 3 en payload. SHALL llevar motivo, compensación y plazo cuando correspondan al estado. SHALL admitir campos adicionales, sin importes, líneas ni datos personales en su producción. Los siete contratos previos SHALL permanecer intactos.

#### Scenario: Progreso v1 valida sin infraestructura
- **WHEN** se validan el esquema, ejemplo y eventos reales de cada paso
- **THEN** conservan el sobre de Pedidos y el progreso requerido, con estado posterior, motivos y plazos coherentes
- **AND** campos adicionales son admitidos; no se requiere broker ni almacenamiento

#### Scenario: Progreso incompleto o vocabulario desconocido no valida
- **WHEN** falta sagaId, sagaVersion, stepIndex, step, estado o reintentos, o son inválidos sus tipos, UUID, plazos, rangos o vocabulario
- **THEN** la validación falla e identifica el campo incompatible
- **AND** un motivo requerido ausente o null también falla y no se admite RESERVATION_CANCELLED como motivo interno

#### Scenario: Nuevo contrato no reescribe los siete anteriores
- **WHEN** se compara el conjunto contractual con el previo al despliegue
- **THEN** solo se añade el par de OrderCheckoutProgressed y los siete pares publicados permanecen idénticos
- **AND** la documentación distingue versión de contrato, versión observada de pedido y orden del progreso, sin prometer aumentar ETag por un paso de SAGA

### Requirement: Vocabulario cerrado de pasos y recuperación

step SHALL admitir CHECKOUT_STARTED, STOCK_RESERVED, STOCK_REJECTED, PAYMENT_CAPTURED, PAYMENT_DECLINED, INVENTORY_TIMEOUT, PAYMENT_TIMEOUT, REFUND_STARTED, RELEASE_STARTED, PAYMENT_REFUNDED, STOCK_RELEASED, COMPENSATION_RETRIED, COMPENSATION_STUCK y COMPENSATION_RELAUNCHED. SHALL no expresar un envío de compensación como confirmación del participante.

#### Scenario: Inicio y recuperación se distinguen de su confirmación
- **WHEN** una compra inicia una compensación, la reintenta, agota su presupuesto, se relanza y recibe su confirmación
- **THEN** los eventos distinguen inicio, reintento automático, atasco, relanzamiento y PAYMENT_REFUNDED o STOCK_RELEASED
- **AND** cada paso conserva su estado posterior y motivo original sin afirmar que se confirmó un efecto antes de recibir su respuesta

### Requirement: Progreso v2 preparado para emisión de factura

OrderCheckoutProgressed v2 SHALL conservar sobre y orden de progreso v1, añadiendo ISSUING_INVOICE y los pasos INVOICE_REQUESTED, INVOICE_RETRY_WARNING e INVOICE_ISSUED. La espera SHALL exigir plazo y no llevar motivo ni compensación. Los reintentos de factura SHALL admitir más de tres, sin ampliar el presupuesto de compensación. v1 SHALL permanecer intacto y el productor SHALL pasar a emitir v2 en esta entrega.

#### Scenario: Progreso v2 representa solicitud aviso y factura emitida
- **WHEN** se valida el contrato v2 y ejemplos de solicitud, aviso y emisión
- **THEN** INVOICE_REQUESTED tiene estado ISSUING_INVOICE, cero reintentos y plazo; INVOICE_RETRY_WARNING tiene el mismo estado con tres reintentos y plazo; INVOICE_ISSUED tiene COMPLETED sin plazo y conserva los reintentos observados
- **AND** se admiten reintentos mayores de tres en la emisión, pero las compensaciones siguen limitadas a tres; los índices de paso siguen entre cero y uno
- **AND** no hay datos personales, importes ni líneas y campos adicionales siguen admitidos

#### Scenario: Progreso v1 no adopta vocabulario de factura
- **WHEN** se validan progreso histórico v1 y variantes con estado o pasos exclusivos de factura
- **THEN** el histórico sigue validando con su contrato original y las variantes de factura fallan como antes
- **AND** el par v1 permanece idéntico y pedido, stock, progreso y dinero no cambian por validar mensajes

#### Scenario: Progreso v2 incoherente se rechaza
- **WHEN** v2 tiene vocabulario desconocido, reintentos negativos o fraccionarios, espera sin plazo, aviso sin tres vencimientos, emisión con plazo o motivo de compensación en una emisión
- **THEN** la validación identifica la incompatibilidad y el consumidor de detalle conserva el mensaje como rechazado
- **AND** pedido, stock, dinero y vistas permanecen sin cambios por ese rechazo

### Requirement: Consumidores compatibles con progreso v1 y v2 activo

El consumidor de detalle SHALL interpretar progreso v1 y v2. Resumen, ventas diarias y ventas de Catálogo SHALL aceptar ambas versiones del progreso sin modificar su contenido ni enviarlas al DLT. Los demás tipos y versiones SHALL conservar sus validaciones. El productor v2 SHALL estar activo para las compras reales.

#### Scenario: Cuatro consumidores aceptan el progreso aditivo
- **WHEN** los cuatro consumidores reciben el ejemplo nuevo, también con campos adicionales y duplicado
- **THEN** detalle conserva historia y progreso una sola vez; resumen, ventas diarias y ventas de Catálogo permanecen idénticos
- **AND** ninguno envía el evento válido al DLT y pedido y stock no cambian por consumirlo

#### Scenario: Cuatro consumidores aceptan progreso v2 del productor activo
- **WHEN** los cuatro consumidores reciben progreso v2 real del productor activo, duplicados, con campos adicionales y mezclados con v1
- **THEN** detalle conserva cada hecho una vez y ordena el último progreso por sagaVersion y stepIndex, sin retroceder por recibir un v1 antiguo
- **AND** resumen, ventas diarias y ventas de Catálogo no cambian; ningún progreso válido acaba en el DLT, ni se consulta al productor ni se modifica pedido, stock o dinero

#### Scenario: Versiones no soportadas conservan el rechazo previo
- **WHEN** llega progreso con version 99 o un evento de ciclo de vida con version 2
- **THEN** los consumidores lo conservan como rechazado sin admitir genéricamente nuevas versiones
- **AND** pedido, stock, dinero y vistas permanecen sin cambios

### Requirement: Motivos de indisponibilidad en el progreso de compra

El vocabulario de motivo del progreso de compra SHALL admitir, de forma aditiva, pasarela no disponible y capacidad excedida junto a los motivos existentes, sin alterar los valores previos. Los consumidores SHALL aceptar los motivos nuevos sin rechazar el progreso.

#### Scenario: Progreso con motivo de indisponibilidad valida
- **WHEN** se valida un progreso con motivo de pasarela no disponible o de capacidad excedida
- **THEN** el contrato admite el motivo nuevo y conserva los motivos anteriores
- **AND** pedido, stock, dinero y vistas permanecen sin cambios por validar el mensaje
