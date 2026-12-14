# service-metrics Specification

## Purpose
Definir las métricas que permiten observar los cuatro servicios y el checkout asíncrono con etiquetas acotadas, histogramas y una exportación verificable.

## Requirements

### Requirement: Identidad uniforme de las métricas
Cada servicio SHALL exportar sus métricas con la etiqueta común `application` igual a su nombre de aplicación: `ordering-service`, `catalog-service`, `payments-service` o `gateway`.

#### Scenario: Scrape identifica cada servicio
- **WHEN** se consulta GET `/actuator/prometheus` sin credenciales en el puerto de gestión de cada servicio
- **THEN** responde HTTP 200 y sus series llevan el valor de `application` correspondiente
- **AND** las series de ordering no se identifican como `master-acdc`

### Requirement: Histogramas HTTP de servidor y cliente
Los servicios SHALL exportar histogramas de duración HTTP de servidor y cliente cuando esas operaciones se produzcan, incluyendo buckets, cuenta y suma, con rutas parametrizadas y etiquetas sin identificadores de negocio.

#### Scenario: Peticiones producen histogramas utilizables
- **GIVEN** tráfico HTTP entrante y llamadas HTTP salientes completadas por los clientes que utiliza cada servicio
- **WHEN** se consulta GET `/actuator/prometheus` en su puerto de gestión
- **THEN** responde HTTP 200 con `http_server_requests_seconds_bucket`, `http_server_requests_seconds_count`, `http_server_requests_seconds_sum` y sus equivalentes `http_client_requests_seconds_*`
- **AND** los buckets incluyen `le` y permiten calcular percentiles

### Requirement: Etiquetas de negocio cerradas
Las métricas de negocio SHALL aceptar únicamente `method=card`. El contador de rechazos SHALL usar `reason` igual a `PAYMENT_DECLINED`, `PAYMENT_TIMEOUT`, `PAYMENT_GATEWAY_UNAVAILABLE` o `PAYMENT_CAPACITY_EXCEEDED`. SHALL no usar ids, tokens, datos personales ni mensajes de error como etiquetas.

#### Scenario: Valores de negocio no generan cardinalidad libre
- **WHEN** se observan compras con distintos identificadores y los cuatro motivos de rechazo admitidos
- **THEN** las métricas conservan solo `method=card` y los motivos enumerados, además de la etiqueta común `application`
- **AND** los identificadores y los textos libres no aparecen como nombres ni valores de etiquetas

### Requirement: Cobros aceptados observados en ordering
Ordering SHALL incrementar `shop.orders.paid` una vez cuando una respuesta `PAYMENT_CAPTURED` válida hace avanzar la SAGA y se confirma la transacción, sin esperar a su estado terminal.

#### Scenario: Captura aceptada cuenta antes de completar la compra
- **WHEN** se confirma una captura aceptada y la compra queda pendiente de factura
- **THEN** `shop.orders.paid` aumenta en uno con `method=card` y la duración terminal todavía no añade una muestra

#### Scenario: Captura duplicada o tardía no vuelve a contar
- **WHEN** se recibe de nuevo una captura ya aplicada o una captura tardía mientras la compra está en compensación
- **THEN** el contador de cobros no aumenta y la observación no modifica pedido ni stock

### Requirement: Rechazos de pago al terminar la SAGA
Ordering SHALL incrementar `shop.payments.rejected` al confirmar una transición a `FAILED` por uno de los cuatro motivos de pago permitidos, conservando el motivo literal de la SAGA. SHALL no contar fallos de inventario ni anticipar el rechazo mientras se compensa.

#### Scenario: Fallo de pago cuenta tras terminar la compensación
- **WHEN** una compra alcanza `FAILED` por cada uno de los cuatro motivos de pago admitidos
- **THEN** el contador aumenta en uno con `method=card` y el `reason` exacto correspondiente
- **AND** registrar la métrica no añade modificaciones al pedido ni al stock

#### Scenario: Inventario y compensación incompleta no cuentan como rechazo de pago
- **WHEN** una compra falla por `INSUFFICIENT_STOCK`, `UNKNOWN_PRODUCT` o `INVENTORY_TIMEOUT`, o permanece compensando o en `COMPENSATION_STUCK`
- **THEN** el contador de rechazos de pago no aumenta
- **AND** registrar la observación no modifica pedido ni stock

### Requirement: Duración de la compra desde su creación persistida
Ordering SHALL registrar una muestra de `shop.checkout.duration` al confirmar la primera transición a `COMPLETED` o `FAILED`, medida desde el instante persistido de creación de la SAGA. SHALL exportar un histograma con `method=card` y no registrar muestras terminales para estados intermedios.

#### Scenario: Duración sobrevive a la reconstrucción de la SAGA
- **GIVEN** una compra creada en un instante conocido y recargada tras reiniciar su procesamiento
- **WHEN** alcanza `COMPLETED` o `FAILED` en otro instante conocido
- **THEN** la duración registrada es la diferencia entre ambos instantes, incluyendo esperas y compensaciones

#### Scenario: Estados no terminales y duplicados no añaden duración
- **WHEN** se observan estados intermedios, `COMPENSATION_STUCK` o respuestas repetidas tras finalizar
- **THEN** no se añade una nueva muestra de duración

### Requirement: Las observaciones respetan la confirmación transaccional
Los contadores y el temporizador de negocio SHALL observar únicamente transiciones confirmadas. Un rollback o una respuesta ignorada SHALL no producir incrementos ni muestras. Estas métricas SHALL ser telemetría de proceso, no un registro contable durable.

#### Scenario: Rollback no publica una medición
- **WHEN** una transición que produciría métricas revierte antes de confirmar
- **THEN** los contadores y el temporizador mantienen sus valores previos y pedido y stock conservan el estado anterior a la transacción

### Requirement: Pendientes de todos los relays locales
`shop.outbox.pending` SHALL ser un único gauge sin etiquetas propias que sume los mensajes pendientes de publicación de los relays activos de Pedidos, Facturación e Inventario alojados en ordering-service. SHALL excluir históricos sin mensaje publicable y registros ya publicados, y reflejar el estado actual en cada scrape.

#### Scenario: El gauge suma pendientes y baja tras publicar
- **GIVEN** mensajes pendientes en los cinco outboxes activos, registros publicados e históricos no publicables
- **WHEN** se consulta GET `/actuator/prometheus` en el puerto de gestión de ordering antes y después de publicar algunos pendientes
- **THEN** ambas consultas responden HTTP 200 y `shop_outbox_pending` refleja el total pendiente correspondiente, con solo la etiqueta común `application`
- **AND** no suma outboxes de otros procesos ni el antiguo flujo de confirmación retirado

### Requirement: Series técnicas de las dependencias utilizadas
Los servicios SHALL exportar estado de circuitos, llamadas de retry, conexiones activas y máximas del pool y lag de consumidores cuando utilizan esas capacidades. SHALL conservar los nombres de instancias existentes, sin crear circuitos o retries para producir métricas.

#### Scenario: Scrape contiene las dependencias reales
- **GIVEN** tráfico que activa los circuitos y retries existentes, conexiones de base de datos y consumidores con particiones asignadas
- **WHEN** se consulta GET `/actuator/prometheus` en el puerto de gestión de los servicios
- **THEN** responde HTTP 200 con `resilience4j_circuitbreaker_state` para `catalog` en ordering, `paymentGateway` en payments y `ordering`, `catalog`, `payments` en gateway
- **AND** payments exporta las llamadas de retry de `paymentGateway` por `kind`, ordering y payments exportan `hikaricp_connections_active` y `hikaricp_connections_max`, y ordering, catalog y payments exportan lag de sus consumidores

### Requirement: Contrato de series de negocio para el panel
Ordering SHALL exportar los contadores como `shop_orders_paid_total` y `shop_payments_rejected_total`, la duración como `shop_checkout_duration_seconds_bucket`, `_count` y `_sum`, y el gauge como `shop_outbox_pending`, con tipos y etiquetas compatibles con sus significados.

#### Scenario: Scrape de negocio permite las consultas del panel
- **GIVEN** una captura aceptada, un rechazo terminal de pago y una compra finalizada
- **WHEN** se consulta GET `/actuator/prometheus` en el puerto de gestión de ordering
- **THEN** responde HTTP 200 con las series de negocio especificadas, sus tipos, `method=card`, el motivo literal en el rechazo y `le` en los buckets
