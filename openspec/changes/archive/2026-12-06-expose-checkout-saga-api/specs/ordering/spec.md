# Spec Delta

## MODIFIED Requirements

### Requirement: Creación de pedido válido
El sistema SHALL aceptar POST `/api/orders` con `order:create`, cliente derivado de la cuenta y líneas válidas. SHALL responder HTTP 202 con id/status PENDING/lines, sin customerId, Location `/api/orders/{id}` y ETag `"1"`, tras confirmar conjuntamente pedido, evento inicial y compra con importe fijado. SHALL no esperar reserva ni cobro.

#### Scenario: Pedido creado con stock disponible
- **GIVEN** un CUSTOMER con cliente asociado y producto A con precio disponible y stock 10
- **WHEN** pide (A, 3) con bearer válido
- **THEN** recibe HTTP 202, cuerpo id/status PENDING/lines, Location del pedido y ETag `"1"`, sin customerId
- **AND** la compra queda iniciada con una solicitud durable de reserva; crear no descuenta stock ni solicita autorización HTTP

#### Scenario: Frontera: cantidad igual al stock disponible
- **WHEN** CUSTOMER pide (A, 10) con precio disponible y stock 10
- **THEN** responde HTTP 202 con PENDING y Location; tras aceptar Inventario la reserva el stock queda 0, nunca negativo

#### Scenario: Frontera: cantidad una unidad por encima del stock
- **WHEN** CUSTOMER pide (A, 11) con precio disponible y stock 10
- **THEN** responde HTTP 202 con PENDING y Location
- **AND** al rechazar Inventario la reserva queda REJECTED; conserva el stock 10 y no solicita cobro

### Requirement: Rechazo de producto desconocido en inventario
El sistema SHALL aceptar la creación con HTTP 202 si dispone de precios válidos aunque Inventario no conozca algún producto. El rechazo de reserva SHALL terminar la compra en FAILED y el pedido en REJECTED con motivo UNKNOWN_PRODUCT, conservando sus líneas, sin modificar stock ni solicitar cobro.

#### Scenario: Pedido con producto desconocido
- **GIVEN** precios disponibles de A y X, stock A = 10 y X sin registro de stock
- **WHEN** CUSTOMER pide (A, 3) y (X, 1)
- **THEN** responde HTTP 202 con PENDING y Location
- **AND** tras el rechazo de reserva queda REJECTED por UNKNOWN_PRODUCT; A sigue en 10 y no solicita cobro

### Requirement: Rechazo por stock insuficiente (todo o nada)
El sistema SHALL aceptar con HTTP 202 un pedido válido con precios disponibles sin comprobar disponibilidad síncronamente. Si Inventario rechaza alguna línea por insuficiencia, SHALL quedar REJECTED con motivo INSUFFICIENT_STOCK, sin descuentos parciales ni cobro.

#### Scenario: Una línea sin stock suficiente
- **GIVEN** precios válidos, A con stock 10 y B con stock 1
- **WHEN** CUSTOMER pide (A, 3) y (B, 2)
- **THEN** responde HTTP 202 con PENDING y Location
- **AND** tras el rechazo queda REJECTED; stocks 10 y 1 sin cambios, sin captura solicitada

### Requirement: Precedencia de errores de validación
El sistema SHALL comprobar autenticación, permiso y cliente, cuerpo y precios antes de crear: HTTP 401/403/422 y fallos de precios según su contrato. SHALL no crear pedido ni modificar stock ante esos rechazos. Producto desconocido y stock insuficiente en Inventario SHALL resolverse asíncronamente, con precedencia de desconocido.

#### Scenario: Precedencia: error de cabecera antes que cuerpo y stock
- **WHEN** CATALOG_MANAGER envía POST `/api/orders` con cantidad cero y otra línea sin stock
- **THEN** responde HTTP 403, type `https://api.master-acdc.dev/problems/forbidden`; pedidos y stock no cambian y no consulta precios

#### Scenario: Precedencia: error de cuerpo antes que stock
- **WHEN** CUSTOMER pide (A, 0) y (B, 2), con A = 10 y B = 1
- **THEN** responde HTTP 422, type `https://api.master-acdc.dev/problems/invalid-quantity`; no crea pedido ni compra, ni cambia stocks ni consulta precios

#### Scenario: Precedencia: producto desconocido antes que stock insuficiente
- **GIVEN** precios de B y X disponibles, B con stock 1 y X sin registro de stock
- **WHEN** CUSTOMER pide (B, 2) y (X, 1)
- **THEN** responde HTTP 202 con Location y después queda REJECTED por UNKNOWN_PRODUCT
- **AND** stock B sigue en 1, sin cambios en otros pedidos ni captura solicitada

### Requirement: Concurrencia sobre la última unidad
Dos creaciones válidas que compitan por la última unidad SHALL responder HTTP 202 e iniciar compras distintas. La reserva asíncrona SHALL conceder una sola unidad: un pedido SHALL llegar a PAID con cobro aceptado y el otro a REJECTED sin cobro. El stock SHALL no ser negativo.

#### Scenario: Dos pedidos concurrentes por la última unidad
- **WHEN** dos clientes piden concurrentemente (A, 1), con precios disponibles y stock 1
- **THEN** ambos reciben HTTP 202 con Location distintos
- **AND** una sola reserva prospera; con cobro aceptado queda un PAID y un REJECTED, stock 0 y una sola captura solicitada

### Requirement: Rechazo de pedido no cancelable
La cancelación de PENDING con compra asociada, PAID, REJECTED, PAYING, SHIPPED, CANCELLED o REFUNDED SHALL responder HTTP 409, type `https://api.master-acdc.dev/problems/order-not-cancellable`. SHALL conservar pedido, versión, historial, progreso de compra, stock y dinero, sin comandos ni eventos nuevos por cancelar.

#### Scenario: Cancelación mientras el pago está en curso
- **GIVEN** una compra esperando aceptación de cobro y su pedido PENDING
- **WHEN** el propietario cancela y después llega la aceptación de cobro
- **THEN** cancelar responde HTTP 409, type `https://api.master-acdc.dev/problems/order-not-cancellable`, sin cambiar pedido, compra ni stock
- **AND** la respuesta posterior confirma normalmente PAID y COMPLETED, sin liberación ni captura adicional

#### Scenario: Frontera: pedido SHIPPED no cancelable
- **WHEN** CUSTOMER cancela su pedido SHIPPED y stock 9
- **THEN** responde HTTP 409, type `https://api.master-acdc.dev/problems/order-not-cancellable`; conserva pedido y stock 9

#### Scenario: Pedido ya cancelado
- **WHEN** CUSTOMER cancela su pedido CANCELLED y stock 10
- **THEN** responde HTTP 409, type `https://api.master-acdc.dev/problems/order-not-cancellable`; conserva pedido y stock 10

#### Scenario: Pedido reembolsado no cancelable
- **WHEN** CUSTOMER cancela su pedido REFUNDED
- **THEN** responde HTTP 409, type `https://api.master-acdc.dev/problems/order-not-cancellable`; pedido y stock no cambian

### Requirement: Concurrencia de cancelaciones del mismo pedido
Dos cancelaciones de un PENDING legado sin compra SHALL confirmar exactamente una y liberar stock una vez; la otra SHALL recibir HTTP 409 con type `https://api.master-acdc.dev/problems/order-not-cancellable`, sin segunda modificación.

#### Scenario: Dos cancelaciones concurrentes del mismo pedido
- **GIVEN** pedido propio PENDING sin compra asociada, (A, 1) y stock 9
- **WHEN** compiten dos cancelaciones del propietario
- **THEN** una responde HTTP 200 y otra HTTP 409 con type `https://api.master-acdc.dev/problems/order-not-cancellable`; queda CANCELLED y stock 10

### Requirement: Identidad de cliente derivada de la cuenta
El cliente SHALL obtenerse de la cuenta identificada por sub en cada petición, sin cache. La API SHALL no aceptar customerId como selector ni exponerlo. Una cuenta sin cliente SHALL no crear pedidos; sin lectura global SHALL obtener lista vacía o 404 al consultar un objeto. Cabeceras antiguas SHALL no alterar identidad.

#### Scenario: Cuenta sin cliente no crea pedido
- **WHEN** CUSTOMER sin cliente asociado solicita POST `/api/orders`
- **THEN** responde HTTP 403, type `https://api.master-acdc.dev/problems/forbidden`; no crea pedido ni compra y no modifica stock

#### Scenario: Cabecera antigua no suplanta identidad
- **WHEN** CUSTOMER crea un pedido válido enviando X-Customer-Id de otro cliente
- **THEN** responde HTTP 202 con Location, pertenece al cliente del bearer y no expone customerId
- **AND** crear no reserva síncronamente; la compra contiene solo las líneas solicitadas

#### Scenario: Cambio de asociación se observa con el mismo token
- **WHEN** cambia la asociación entre dos GET `/api/orders?status=PAID` con el mismo bearer
- **THEN** ambas respuestas son HTTP 200 y la segunda contiene solo pedidos de la asociación vigente; pedido y stock no cambian

#### Scenario: Cliente ausente no abre el alcance
- **WHEN** CUSTOMER sin cliente consulta GET `/api/orders?status=PAID` y GET `/api/orders/{id}` existente
- **THEN** recibe HTTP 200 con [] y HTTP 404 con type `https://api.master-acdc.dev/problems/order-not-found`; pedido y stock no cambian

### Requirement: Reembolso de pedido pagado o enviado
POST `/api/orders/{id}/refund` SHALL conservar `order:refund`, transición atómica PAID/SHIPPED a REFUNDED y HTTP 200 con id/status/lines sin customerId, sin modificar stock. Inexistente SHALL responder 404 y otro estado 409. La cancelación concurrente de PAID SHALL rechazarse sin impedir el reembolso existente.

#### Scenario: Reembolso desde PAID o SHIPPED
- **WHEN** SUPPORT o ADMIN reembolsa PAID o SHIPPED
- **THEN** responde HTTP 200 con REFUNDED; stock sin cambios

#### Scenario: Reembolso rechazado por estado
- **WHEN** SUPPORT o ADMIN reembolsa PENDING, CANCELLED o REFUNDED
- **THEN** responde HTTP 409, type `https://api.master-acdc.dev/problems/order-not-refundable`; pedido y stock no cambian

#### Scenario: Reembolso de pedido inexistente
- **WHEN** SUPPORT o ADMIN reembolsa un id inexistente o no UUID
- **THEN** responde HTTP 404, type `https://api.master-acdc.dev/problems/order-not-found`; pedido y stock no cambian

#### Scenario: Reembolsos concurrentes no repiten transición
- **WHEN** compiten dos reembolsos de PAID
- **THEN** uno responde HTTP 200 y otro HTTP 409 con type `https://api.master-acdc.dev/problems/order-not-refundable`; queda REFUNDED con stock intacto

#### Scenario: Cancelación y reembolso concurrentes
- **WHEN** compiten cancelación del propietario y reembolso autorizado sobre PAID
- **THEN** el reembolso responde HTTP 200 y cancelar HTTP 409 con type `https://api.master-acdc.dev/problems/order-not-cancellable`
- **AND** queda REFUNDED, stock intacto y sin evento ni liberación por cancelar

### Requirement: Versión mínima en consulta de detalle
GET `/api/orders/{id}` SHALL aceptar minVersion positivo y devolver HTTP 200 solo con vista completa visible de versión suficiente. Ausente, incompleta o retrasada SHALL responder HTTP 503, type `https://api.master-acdc.dev/problems/order-projection-pending`, Retry-After `1`. SHALL conservar autorización, propiedad y lectura sin efectos.

#### Scenario: Versión mínima alcanzada devuelve la vista
- **WHEN** el propietario consulta minVersion 3 sobre una vista completa de versión 3
- **THEN** responde HTTP 200 con la vista, sin campos nuevos ni modificaciones de pedido o stock

#### Scenario: Vista ausente o retrasada solicita reintento
- **WHEN** un alcance autorizado consulta minVersion 3 y la vista es ausente, incompleta o versión 2
- **THEN** responde HTTP 503, type `https://api.master-acdc.dev/problems/order-projection-pending`, Retry-After `1`, sin datos antiguos ni cambios en pedido o stock

#### Scenario: Pagar y consultar inmediatamente no devuelve el estado anterior
- **GIVEN** una compra cuyo cobro aceptado ha confirmado pedido PAID de versión 2
- **WHEN** el propietario consulta inmediatamente GET `/api/orders/{id}?minVersion=2`
- **THEN** recibe HTTP 200 con PAID o HTTP 503 con type `https://api.master-acdc.dev/problems/order-projection-pending` y Retry-After `1`, nunca PENDING ni PAYING
- **AND** al alcanzar la vista recibe HTTP 200 con PAID; las consultas no cambian pedido ni stock

#### Scenario: Versión mínima inválida se rechaza
- **WHEN** un usuario autorizado consulta minVersion cero, negativo, no entero o fuera de rango
- **THEN** responde HTTP 400, type `https://api.master-acdc.dev/problems/invalid-order-min-version`; pedido y stock no cambian

#### Scenario: Versión mínima no amplía la propiedad
- **WHEN** CUSTOMER consulta una vista ajena de propietario conocido con minVersion superior
- **THEN** responde HTTP 404, type `https://api.master-acdc.dev/problems/order-not-found`; no revela datos ni modifica pedido o stock

#### Scenario: Sin cliente asociado no se espera una proyección
- **WHEN** CUSTOMER sin cliente consulta minVersion válido
- **THEN** responde HTTP 404, type `https://api.master-acdc.dev/problems/order-not-found`; pedido y stock no cambian

## ADDED Requirements

### Requirement: Cancelación legada sin compra asociada
El sistema SHALL exigir `order:cancel-own`, filtrar consulta y modificación por propietario y permitir cancelar únicamente PENDING sin compra asociada. SHALL responder HTTP 200 con id/status CANCELLED/lines y ETag, sin customerId, y liberar una sola vez el stock legado.

#### Scenario: Pedido PENDING cancelado libera stock de todas sus líneas
- **GIVEN** pedido propio PENDING anterior sin compra asociada, con (A, 3), (B, 2) y stocks 7 y 8
- **WHEN** su propietario lo cancela
- **THEN** responde HTTP 200 con CANCELLED sin customerId y stocks 10 y 10

### Requirement: Creación con precios disponibles y lecturas autónomas
Crear SHALL requerir precios actuales antes de persistir; sin ellos SHALL rechazar sin pedido ni compra nuevos ni cambios de stock. La ausencia de nombres SHALL seguir siendo tolerable si hay precios. Las lecturas SHALL seguir disponibles sin Catálogo.

#### Scenario: Crear pedido con catálogo caído
- **WHEN** CUSTOMER crea por el gateway con Catálogo caído
- **THEN** recibe HTTP 503, type `https://api.master-acdc.dev/problems/catalog-unavailable`, Retry-After `1`; no crea pedido ni compra y no modifica stock

#### Scenario: Consultar pedidos con catálogo caído
- **WHEN** CUSTOMER consulta por el gateway detalle propio y listado PENDING con Catálogo caído y vistas completas
- **THEN** ambas respuestas son HTTP 200 con formato y alcance existentes; pedido y stock no cambian

### Requirement: Inicio HTTP sin efectos parciales
Aceptar una compra SHALL confirmar conjuntamente pedido, evento inicial, progreso de compra y primera solicitud de reserva. Ante fallo antes del commit SHALL no quedar ninguno de esos efectos ni modificarse stock. La aceptación SHALL no depender de que Pagos o los participantes estén disponibles.

#### Scenario: Fallo al iniciar SAGA revierte la creación HTTP
- **WHEN** falla la persistencia del progreso después de guardar provisionalmente el pedido
- **THEN** POST `/api/orders` no devuelve HTTP 202 y falla como error interno HTTP 500, sin cuerpo de negocio nuevo obligatorio; si hay ProblemDetail estándar, su type es `about:blank`
- **AND** no queda pedido, evento inicial, compra ni solicitud de reserva y el stock no cambia

#### Scenario: Fallo al encolar reserva revierte la creación HTTP
- **WHEN** falla el registro del primer comando después de guardar provisionalmente pedido y compra
- **THEN** POST `/api/orders` no devuelve HTTP 202 y falla como error interno HTTP 500, sin cuerpo de negocio nuevo obligatorio; si hay ProblemDetail estándar, su type es `about:blank`
- **AND** no queda pedido, evento inicial, compra ni comando y el stock no cambia

#### Scenario: Pagos indisponible no impide aceptar la compra
- **WHEN** CUSTOMER crea con precios disponibles y el servicio de Pagos no responde
- **THEN** responde HTTP 202 con Location y pedido PENDING; no llama a autorización HTTP ni cambia stock al crear
- **AND** la compra conserva sus comandos durables y puede esperar su respuesta

### Requirement: Bloqueo semántico de cancelación
La existencia de una compra asociada SHALL impedir cancelar PENDING, incluidos esperas, compensaciones y atasco. La decisión SHALL basarse en datos de escritura confirmados, nunca en vistas eventualmente consistentes, y SHALL no consumir ni invalidar respuestas posteriores.

#### Scenario: Pedido PAID no admite cancelación con ni sin SAGA
- **WHEN** el propietario cancela su pedido PAID, con o sin compra asociada
- **THEN** responde HTTP 409, type `https://api.master-acdc.dev/problems/order-not-cancellable`
- **AND** conserva pedido, versión, historial, compra, stock y dinero, sin liberar ni devolver

#### Scenario: Cancelar esperando reserva no cancela el pedido
- **WHEN** el propietario cancela PENDING mientras espera reserva
- **THEN** responde HTTP 409, type `https://api.master-acdc.dev/problems/order-not-cancellable`; pedido, versión, compra, eventos, comandos y stock no cambian
- **AND** una aceptación de reserva posterior continúa la compra normalmente

#### Scenario: Cancelar esperando pago permite el rechazo posterior
- **WHEN** el propietario cancela PENDING esperando cobro y después llega un rechazo del pago
- **THEN** cancelar responde HTTP 409, type `https://api.master-acdc.dev/problems/order-not-cancellable`, sin cambiar pedido, compra ni stock
- **AND** el rechazo posterior libera mediante la compensación existente y termina FAILED/REJECTED con stock inicial, nunca CANCELLED

#### Scenario: Cancelar durante compensación no altera la compra
- **WHEN** el propietario cancela PENDING esperando anulación, liberación o con compensación atascada
- **THEN** responde HTTP 409, type `https://api.master-acdc.dev/problems/order-not-cancellable`; pedido, compra, eventos, comandos, dinero y stock no cambian

#### Scenario: Cancelar una compra terminada no cambia sus efectos
- **WHEN** el propietario cancela PAID con compra COMPLETED o REJECTED con compra FAILED
- **THEN** responde HTTP 409, type `https://api.master-acdc.dev/problems/order-not-cancellable`; estado, versiones, eventos, comandos, stock y dinero no cambian

#### Scenario: Pedido PENDING anterior sin SAGA conserva cancelación
- **GIVEN** un pedido anterior PENDING sin compra asociada y tres unidades reservadas, stock 7
- **WHEN** su propietario solicita cancelación
- **THEN** responde HTTP 200 con CANCELLED y ETag de la transición, devuelve stock a 10 una sola vez y no crea compra ni comandos de compensación

## REMOVED Requirements

### Requirement: Cancelación de pedido cancelable
**Reason**: La regla anterior permitía cancelar PAID sin devolver el cobro; ya no es válida.
**Migration**: Usar Cancelación legada sin compra asociada para PENDING sin SAGA; PAID y compras asociadas siguen el Bloqueo semántico de cancelación. Cancelación con devolución queda fuera de alcance.

### Requirement: Creación y lectura independientes del catálogo
**Reason**: Crear ahora requiere fijar el importe con precios actuales; solo las lecturas siguen siendo independientes.
**Migration**: Usar Creación con precios disponibles y lecturas autónomas, con 503 sin efectos ante indisponibilidad de precios.
