# Spec Delta

## ADDED Requirements

### Requirement: Progreso v2 preparado para emisión de factura

OrderCheckoutProgressed v2 SHALL conservar sobre y orden de progreso v1, añadiendo ISSUING_INVOICE y los pasos INVOICE_REQUESTED, INVOICE_RETRY_WARNING e INVOICE_ISSUED. La espera SHALL exigir plazo y no llevar motivo ni compensación. Los reintentos de factura SHALL admitir más de tres, sin ampliar el presupuesto de compensación. v1 SHALL permanecer intacto y el productor SHALL seguir emitiendo v1 en esta entrega.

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

## MODIFIED Requirements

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

### Requirement: Consumidores compatibles antes del productor

El consumidor de detalle SHALL interpretar progreso v1 y v2. Resumen, ventas diarias y ventas de Catálogo SHALL aceptar ambas versiones del progreso sin modificar su contenido ni enviarlas al DLT. Los demás tipos y versiones SHALL conservar sus validaciones. La compatibilidad SHALL demostrarse antes de activar el productor v2, sin consultas al productor ni cambios de stock.

#### Scenario: Cuatro consumidores aceptan el progreso aditivo
- **WHEN** los cuatro consumidores reciben el ejemplo nuevo, también con campos adicionales y duplicado
- **THEN** detalle conserva historia y progreso una sola vez; resumen, ventas diarias y ventas de Catálogo permanecen idénticos
- **AND** ninguno envía el evento válido al DLT y pedido y stock no cambian por consumirlo

#### Scenario: Cuatro consumidores aceptan progreso v2 sin activar su productor
- **WHEN** los cuatro consumidores reciben fixtures contractuales v2, duplicados, con campos adicionales y mezclados con v1
- **THEN** detalle conserva cada hecho una vez y ordena el último progreso por sagaVersion y stepIndex, sin retroceder por recibir un v1 antiguo
- **AND** resumen, ventas diarias y ventas de Catálogo no cambian; ningún progreso válido acaba en el DLT, ni se consulta al productor ni se modifica pedido, stock o dinero
- **AND** las compras reales de esta entrega siguen produciendo exclusivamente progreso v1 y ningún comando de factura

#### Scenario: Versiones no soportadas conservan el rechazo previo
- **WHEN** llega progreso con version 99 o un evento de ciclo de vida con version 2
- **THEN** los consumidores lo conservan como rechazado sin admitir genéricamente nuevas versiones
- **AND** pedido, stock, dinero y vistas permanecen sin cambios
