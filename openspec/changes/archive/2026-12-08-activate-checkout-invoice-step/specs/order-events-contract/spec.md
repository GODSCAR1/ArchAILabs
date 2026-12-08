# Spec Delta

## REMOVED Requirements

### Requirement: Consumidores compatibles antes del productor
**Reason**: La activación hace falso que las compras reales sigan produciendo «exclusivamente progreso v1» y que la compatibilidad deba demostrarse «antes de activar el productor v2»: el productor v2 ya está activo. El requisito se sustituye por «Consumidores compatibles con progreso v1 y v2 activo».
**Migration**: El escenario «Cuatro consumidores aceptan progreso v2 sin activar su productor» pasa a «Cuatro consumidores aceptan progreso v2 del productor activo»; `CheckoutProgressConsumersIT` y `CheckoutProgressV2ConsumerIT` de Catálogo verifican la aceptación con el productor real en lugar de fixtures de preparación.

## ADDED Requirements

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

## MODIFIED Requirements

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
