# Spec Delta

## MODIFIED Requirements

### Requirement: Topic de Pedidos declarado por su productor

ordering-service SHALL declarar `ordering.order-events` con seis particiones, clave contractual `orderId`, `retention.ms=-1`, sin eliminación por tamaño ni compactación. La documentación SHALL identificar productor, consumidores y los ocho tipos, incluido OrderCheckoutProgressed. Los consumidores SHALL declarar sus DLT en su configuración propia, no en la declaración del topic del productor.

#### Scenario: Topic disponible con historial retenido
- **WHEN** arranca ordering-service configurado contra un broker local disponible y se describe su topic
- **THEN** existe `ordering.order-events` con seis particiones, `retention.ms=-1`, `retention.bytes=-1` y `cleanup.policy=delete`

#### Scenario: Declaración exclusiva del topic del productor
- **WHEN** se inspecciona la declaración de topics de ordering
- **THEN** declara `ordering.order-events` con seis particiones y sin límite de retención ni compactación
- **AND** la declaración no crea `ordering.order-events-dlt`

### Requirement: Sobre versionado de los eventos de Pedidos

Cada tipo SHALL tener esquema y ejemplo JSON. El sobre SHALL requerir `eventId` y `orderId` UUID, `type`, `version` 1, `occurredAt` con zona, `aggregateVersion` entero positivo y `payload`. En los siete tipos previos, aggregateVersion identifica la transición del pedido; en OrderCheckoutProgressed conserva la versión observada del pedido, sin incrementarla. Su progreso SHALL ordenarse por sagaVersion y stepIndex. SHALL no declarar un tipo de importación.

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

### Requirement: Nuevo destino sin reescribir contratos publicados

Los siete esquemas v1 previos SHALL permanecer intactos al añadir el progreso. REJECTED SHALL seguir siendo solo destino fijo de OrderRejected, no estado de origen en contratos publicados. El nuevo evento de progreso SHALL no introducir destinos ni transiciones del pedido. La documentación SHALL mantener evolución aditiva y distinguir el vocabulario de SAGA.

#### Scenario: Rechazo terminal no amplía los orígenes publicados
- **WHEN** se comparan los contratos de ciclo de vida con la versión anterior a esta entrega
- **THEN** los siete pares publicados permanecen idénticos y solo se añade el par de progreso
- **AND** OrderRejected sigue admitiendo los seis orígenes previos y fijando REJECTED como destino, sin ampliar esos orígenes

## ADDED Requirements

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

### Requirement: Consumidores compatibles antes del productor

El consumidor de detalle SHALL interpretar el progreso. Resumen, ventas diarias y ventas de Catálogo SHALL aceptar el nuevo tipo v1 sin modificar su contenido ni enviarlo al DLT. La compatibilidad SHALL demostrarse antes de activar el productor, sin introducir consultas al productor ni cambios de stock.

#### Scenario: Cuatro consumidores aceptan el progreso aditivo
- **WHEN** los cuatro consumidores reciben el ejemplo nuevo, también con campos adicionales y duplicado
- **THEN** detalle conserva historia y progreso una sola vez; resumen, ventas diarias y ventas de Catálogo permanecen idénticos
- **AND** ninguno envía el evento válido al DLT y pedido y stock no cambian por consumirlo
