# ordering Specification

## Purpose
Permite a un cliente crear pedidos con líneas de producto y cantidad, reservando stock de forma todo o nada, y define los rechazos de la API con ProblemDetail.

## Requirements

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

### Requirement: Pedido con al menos una línea
El sistema SHALL rechazar la creación de pedido con código 422 y ProblemDetail type `https://api.master-acdc.dev/problems/empty-order` cuando el pedido no lleve ninguna línea. Ante este rechazo, el pedido no se crea y ningún stock queda reservado ni modificado.

#### Scenario: Pedido sin líneas
- **GIVEN** una cuenta CUSTOMER autenticada con cliente asociado
- **WHEN** envía un pedido sin líneas
- **THEN** responde HTTP 422 con type `https://api.master-acdc.dev/problems/empty-order`; no crea pedido ni modifica stock

### Requirement: Sin producto repetido entre líneas
El sistema SHALL rechazar la creación de pedido con código 422 y ProblemDetail type `https://api.master-acdc.dev/problems/duplicate-product` cuando el mismo producto aparezca en dos líneas distintas. Ante este rechazo, el pedido no se crea y ningún stock queda reservado ni modificado.

#### Scenario: Producto repetido en dos líneas
- **GIVEN** el producto A con stock 10
- **WHEN** el cliente envía un pedido con las líneas (A, 2) y (A, 3)
- **THEN** el sistema responde 422 con type `https://api.master-acdc.dev/problems/duplicate-product`
- **AND** no se crea ningún pedido y el stock de A sigue en 10

### Requirement: Rechazo de cantidad no positiva
El sistema SHALL rechazar la creación de pedido con código 422 y ProblemDetail type `https://api.master-acdc.dev/problems/invalid-quantity` cuando una línea tenga cantidad ≤ 0. Ante este rechazo, el pedido no se crea y ningún stock queda reservado ni modificado.

#### Scenario: Cantidad cero o negativa
- **GIVEN** el producto A con stock 10 y el producto B con stock 5
- **WHEN** el cliente envía un pedido con las líneas (A, 0) y (B, 2)
- **THEN** el sistema responde 422 con type `https://api.master-acdc.dev/problems/invalid-quantity`
- **AND** no se crea ningún pedido y el stock de A y B sigue sin cambios

### Requirement: Producto obligatorio en cada línea
El sistema SHALL rechazar la creación de pedido con código 422 y ProblemDetail type `https://api.master-acdc.dev/problems/invalid-line` cuando una línea no lleve `productId`. Ante este rechazo, el pedido no se crea y ningún stock queda reservado ni modificado.

#### Scenario: Línea sin producto
- **GIVEN** el producto A con stock 10
- **WHEN** el cliente envía un pedido con la línea (sin `productId`, 2) y la línea (A, 1)
- **THEN** el sistema responde 422 con type `https://api.master-acdc.dev/problems/invalid-line`
- **AND** no se crea ningún pedido y el stock de A sigue en 10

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

### Requirement: Cancelación de pedido inexistente o ajeno
Con permiso de cancelación, el sistema SHALL responder 404 con type `https://api.master-acdc.dev/problems/order-not-found` para id inválido, inexistente o fuera del alcance del solicitante, sin distinguir los casos. SHALL no modificar pedido ni stock.

#### Scenario: Pedido inexistente
- **WHEN** CUSTOMER solicita cancelación de un UUID inexistente con bearer válido
- **THEN** responde HTTP 404 con type `https://api.master-acdc.dev/problems/order-not-found`; pedidos y stock no cambian

#### Scenario: Cancelación con id de pedido que no es UUID
- **WHEN** CUSTOMER solicita cancelación de `no-uuid`
- **THEN** responde HTTP 404 con type `https://api.master-acdc.dev/problems/order-not-found`; pedidos y stock no cambian

#### Scenario: Pedido de otro cliente
- **WHEN** CUSTOMER solicita cancelación del pedido PENDING de otro cliente
- **THEN** responde HTTP 404 con type `https://api.master-acdc.dev/problems/order-not-found`; conserva el pedido PENDING y su stock

#### Scenario: Usuario multirrol no puede cancelar un pedido ajeno
- **GIVEN** una cuenta CUSTOMER+SUPPORT con order:cancel-own y order:read-any y un pedido PENDING de otro cliente
- **WHEN** solicita POST `/api/orders/{id}/cancellation` para ese pedido ajeno con bearer válido
- **THEN** responde HTTP 404 con type `https://api.master-acdc.dev/problems/order-not-found`; el pedido permanece PENDING y ningún stock se modifica

### Requirement: Precedencia de errores de cancelación
El sistema SHALL comprobar autenticación (401), permiso (403), existencia dentro del alcance (404) y estado (409), en ese orden, sin modificar pedido ni stock en rechazos.

#### Scenario: Precedencia: cabecera antes que existencia
- **GIVEN** el nombre histórico del escenario se conserva para trazabilidad; ahora se verifica permiso en vez de cabecera de cliente
- **WHEN** SUPPORT solicita cancelar un UUID inexistente
- **THEN** responde HTTP 403 con type `https://api.master-acdc.dev/problems/forbidden`; pedidos y stock no cambian

#### Scenario: Precedencia: propiedad antes que estado
- **WHEN** CUSTOMER solicita cancelar un pedido ajeno SHIPPED
- **THEN** responde HTTP 404 con type `https://api.master-acdc.dev/problems/order-not-found`; pedido SHIPPED y stock no cambian

### Requirement: Concurrencia de cancelaciones del mismo pedido
Dos cancelaciones de un PENDING legado sin compra SHALL confirmar exactamente una y liberar stock una vez; la otra SHALL recibir HTTP 409 con type `https://api.master-acdc.dev/problems/order-not-cancellable`, sin segunda modificación.

#### Scenario: Dos cancelaciones concurrentes del mismo pedido
- **GIVEN** pedido propio PENDING sin compra asociada, (A, 1) y stock 9
- **WHEN** compiten dos cancelaciones del propietario
- **THEN** una responde HTTP 200 y otra HTTP 409 con type `https://api.master-acdc.dev/problems/order-not-cancellable`; queda CANCELLED y stock 10

### Requirement: Listado de pedidos por estado

GET `/api/orders?status=<estado>` SHALL exigir `order:read-own` o `order:read-any` y filtrar en la consulta por cliente de la cuenta, salvo `order:read-any`. SHALL responder 200 sin paginar con resúmenes id/customerName/lineCount/totalUnits de vistas completas visibles coincidentes, eventualmente consistentes. Los requisitos de estado obligatorio, válido y exacto siguen vigentes tras autorizar. El nombre del cliente SHALL ser el capturado en el snapshot.

#### Scenario: Pedidos PAID listados con nombre y métricas
- **GIVEN** las vistas de los pedidos han alcanzado los eventos de confirmación
- **WHEN** CUSTOMER consulta PAID con pedidos propios y ajenos PAID
- **THEN** responde HTTP 200 solo con propios, id/customerName/lineCount/totalUnits correctos, sin cambiar pedidos ni stock

#### Scenario: Lectura global de pedidos por estado
- **GIVEN** las vistas han alcanzado los eventos de confirmación
- **WHEN** SUPPORT o ADMIN sin cliente asociado consulta PAID
- **THEN** responde HTTP 200 con todos los pedidos PAID y sus métricas, sin cambiar pedidos ni stock

#### Scenario: Cliente sin pedidos visibles
- **WHEN** CUSTOMER consulta PAID y solo existen vistas completas de pedidos ajenos PAID
- **THEN** responde HTTP 200 con [], sin cambiar pedidos ni stock

### Requirement: El filtro limita el estado devuelto
El sistema SHALL incluir únicamente pedidos cuyo estado sea exactamente el valor solicitado en `status`.

#### Scenario: Un pedido PENDING no aparece al solicitar PAID
- **WHEN** se solicita `GET /api/orders?status=PAID` y existen pedidos PAID y PENDING
- **THEN** el sistema responde 200 y la lista contiene los pedidos PAID pero no el pedido PENDING
- **AND** no se modifica ningún pedido ni ningún stock

### Requirement: Listado vacío para un estado sin pedidos
El sistema SHALL responder 200 con una lista JSON vacía cuando no existan pedidos del estado solicitado.

#### Scenario: Sin pedidos PAID
- **WHEN** se solicita `GET /api/orders?status=PAID` y no existe ningún pedido PAID
- **THEN** el sistema responde 200 con `[]`
- **AND** no se modifica ningún pedido ni ningún stock

### Requirement: Estado válido y comparación exacta en el filtro
El sistema SHALL aceptar únicamente valores de `status` que coincidan exactamente con los nombres de los estados de pedido y SHALL rechazar los demás con 400 y ProblemDetail type `https://api.master-acdc.dev/problems/invalid-order-status`.

#### Scenario: Status inválido
- **WHEN** se solicita `GET /api/orders?status=FOO`
- **THEN** el sistema responde 400 con ProblemDetail type `https://api.master-acdc.dev/problems/invalid-order-status`
- **AND** no se modifica ningún pedido ni ningún stock

#### Scenario: Status en minúsculas
- **WHEN** se solicita `GET /api/orders?status=paid`
- **THEN** el sistema responde 400 con ProblemDetail type `https://api.master-acdc.dev/problems/invalid-order-status`
- **AND** no se modifica ningún pedido ni ningún stock

### Requirement: Status obligatorio en el filtro
El sistema SHALL rechazar la ausencia del parámetro `status` con 400 y ProblemDetail type `https://api.master-acdc.dev/problems/missing-order-status`, en lugar de listar todos los pedidos.

#### Scenario: Sin parámetro status
- **WHEN** se solicita `GET /api/orders` sin parámetro `status`
- **THEN** el sistema responde 400 con ProblemDetail type `https://api.master-acdc.dev/problems/missing-order-status`
- **AND** no se modifica ningún pedido ni ningún stock

### Requirement: Cliente no encontrado en la consulta
El sistema SHALL conservar el pedido en el listado y representar `customerName` como `null` cuando no exista información de nombre para su `customerId`.

#### Scenario: Pedido cuyo cliente no existe
- **WHEN** se solicita `GET /api/orders?status=PAID` y un pedido PAID referencia un cliente sin nombre registrado
- **THEN** el sistema responde 200, incluye el pedido y establece `customerName` en `null`
- **AND** no se modifica ningún pedido ni ningún stock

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

### Requirement: Detalle de pedido limitado por propiedad

GET `/api/orders/{id}` SHALL exigir permiso de lectura antes de consultar y devolver HTTP 200 con id/status/lines sin customerId para vistas completas visibles. La consulta SHALL limitar por cliente salvo `order:read-any`. Sin `minVersion`, id inválido, vista ausente o incompleta, o pedido ajeno SHALL producir el mismo 404 con type `https://api.master-acdc.dev/problems/order-not-found`. El detalle SHALL ser eventualmente consistente.

#### Scenario: Detalle propio y lectura global
- **GIVEN** una vista completa del pedido
- **WHEN** CUSTOMER consulta su pedido o SUPPORT/ADMIN consulta cualquier pedido existente
- **THEN** responde HTTP 200 con id/status/lines sin customerId, sin modificar pedidos ni stock

#### Scenario: Detalle ajeno o inexistente
- **WHEN** CUSTOMER consulta sin minVersion un pedido ajeno, inexistente o un id no UUID
- **THEN** responde HTTP 404 con type `https://api.master-acdc.dev/problems/order-not-found`; pedidos y stock no cambian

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

### Requirement: Ordenación restringida del listado de pedidos
GET `/api/orders` SHALL aceptar `sort` solo como un campo de la lista `id`, `customerName`, `lineCount`, `totalUnits`, opcionalmente seguido de ASC o DESC. Sin dirección SHALL usar ASC y sin sort SHALL usar `id ASC`. SHALL añadir id como criterio final estable, sin duplicarlo si ya es el campo solicitado. SHALL mantener permisos, alcance, métricas y clientes sin nombre.

#### Scenario: Ordenación permitida conserva unidades descendentes
- **GIVEN** un bearer SUPPORT vigente y pedidos PAID con distintos totales y empates
- **WHEN** solicita GET `/api/orders?status=PAID&sort=totalUnits%20DESC`
- **THEN** responde HTTP 200 con totales descendentes y empates ordenados por id ASC
- **AND** pedidos y stock no cambian

#### Scenario: Campos permitidos y orden predeterminado
- **GIVEN** un bearer con permiso de lectura y pedidos visibles
- **WHEN** solicita GET `/api/orders?status=PAID` sin sort o con cada campo permitido y direcciones ASC/DESC
- **THEN** responde HTTP 200 con el orden solicitado, usando ASC si se omite dirección e id ASC si se omite sort
- **AND** pedidos y stock no cambian

### Requirement: Rechazo de ordenación arbitraria sin efectos
El sistema SHALL rechazar campos, direcciones y fragmentos de ordenación fuera del contrato con HTTP 400 y ProblemDetail type `https://api.master-acdc.dev/problems/invalid-order-sort`, antes de ejecutar la consulta de listado. SHALL no interpretar entrada de usuario como instrucciones y SHALL conservar pedidos y stock.

#### Scenario: Ordenación inyectada se rechaza y conserva pedidos
- **GIVEN** un bearer SUPPORT vigente y pedidos PAID persistidos
- **WHEN** solicita GET `/api/orders?status=PAID` con `sort=totalUnits; drop table orders--`
- **THEN** responde HTTP 400 con type `https://api.master-acdc.dev/problems/invalid-order-sort`
- **AND** todos los pedidos siguen existiendo y conservan datos, el stock no cambia y un listado válido posterior responde HTTP 200

#### Scenario: Campo dirección o fragmento no permitido
- **GIVEN** un bearer con permiso de lectura
- **WHEN** solicita GET `/api/orders?status=PAID` con sort vacío, campo desconocido, dirección distinta de ASC/DESC o fragmentos adicionales
- **THEN** responde HTTP 400 con type `https://api.master-acdc.dev/problems/invalid-order-sort`
- **AND** pedidos y stock no cambian

### Requirement: PAYING es visible en consultas
El sistema SHALL reconocer PAYING en el detalle y como valor exacto del filtro de estado, preservando las reglas de alcance y ordenación existentes.

#### Scenario: Listado de pedidos en pago
- **WHEN** CUSTOMER solicita GET `/api/orders?status=PAYING` con pedidos propios y ajenos en ese estado
- **THEN** responde HTTP 200 con solo los propios; pedidos y stock no cambian

### Requirement: Nombres capturados en el detalle del pedido

GET `/api/orders/{id}` SHALL conservar `productName` por línea y `catalogAvailable`. Los nombres SHALL proceder del snapshot de creación o importación y no cambiar con Catálogo. `catalogAvailable` SHALL ser true si todas las líneas tienen nombre capturado, false si falta alguno. Un nombre ausente SHALL representarse como null, conservando los demás. Estas lecturas SHALL no modificar pedidos ni stock.

#### Scenario: Detalle conserva nombres aunque cambie Catálogo
- **GIVEN** una vista completa con todos los nombres capturados
- **WHEN** cambia el nombre de un producto en Catálogo y el propietario consulta el detalle
- **THEN** responde HTTP 200 con los nombres capturados y `catalogAvailable: true`, sin contactar con Catálogo; pedido y stock no cambian

#### Scenario: Captura parcial conserva los nombres disponibles
- **GIVEN** una vista completa con nombre capturado en una línea y nombre ausente en otra
- **WHEN** el propietario consulta el detalle
- **THEN** responde HTTP 200 con el nombre disponible, null para el ausente y `catalogAvailable: false`; pedido y stock no cambian

#### Scenario: Pedido importado no inventa nombres de producto
- **GIVEN** una vista completa procedente de importación histórica
- **WHEN** un usuario autorizado consulta el detalle
- **THEN** responde HTTP 200 con `productName: null` en todas las líneas y `catalogAvailable: false`; pedido y stock no cambian

#### Scenario: Caída actual de Catálogo no altera nombres capturados
- **GIVEN** una vista completa con nombres capturados y Catálogo caído
- **WHEN** el propietario consulta el detalle
- **THEN** responde HTTP 200 con los mismos nombres e indicador que antes de la caída; pedido y stock no cambian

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

### Requirement: Cancelación legada sin compra asociada
El sistema SHALL exigir `order:cancel-own`, filtrar consulta y modificación por propietario y permitir cancelar únicamente PENDING sin compra asociada. SHALL responder HTTP 200 con id/status CANCELLED/lines y ETag, sin customerId, y liberar una sola vez el stock legado.

#### Scenario: Pedido PENDING cancelado libera stock de todas sus líneas
- **GIVEN** pedido propio PENDING anterior sin compra asociada, con (A, 3), (B, 2) y stocks 7 y 8
- **WHEN** su propietario lo cancela
- **THEN** responde HTTP 200 con CANCELLED sin customerId y stocks 10 y 10

### Requirement: Creación con precios disponibles y lecturas autónomas
Crear SHALL requerir precios antes de persistir: actuales de Catálogo o, si Catálogo no responde, el último precio conocido de cada línea con antigüedad máxima de 15 minutos. Sin precio utilizable SHALL rechazar sin pedido, compra ni cambios de stock. Con el último precio conocido la respuesta SHALL incluir `pricesFromCache: true`; con precios actuales SHALL omitirlo. Sin nombres SHALL seguir creando si hay precios, y las lecturas SHALL funcionar sin Catálogo.

#### Scenario: Crear pedido con catálogo caído y último precio en cache
- **WHEN** CUSTOMER crea por el gateway con Catálogo caído y el último precio conocido de cada línea tiene menos de 15 minutos
- **THEN** recibe HTTP 202 con id/status PENDING/lines, Location, ETag `"1"` y `pricesFromCache: true`; crea pedido y compra y no modifica stock

#### Scenario: Crear pedido con catálogo caído
- **WHEN** CUSTOMER crea por el gateway con Catálogo caído y sin último precio conocido de alguna línea
- **THEN** recibe HTTP 503, type `https://api.master-acdc.dev/problems/catalog-unavailable`, Retry-After `1`; no crea pedido ni compra y no modifica stock

#### Scenario: Crear pedido con catálogo caído y precio en cache caducado
- **WHEN** CUSTOMER crea por el gateway con Catálogo caído y el último precio conocido de alguna línea con 15 minutos o más de antigüedad
- **THEN** recibe HTTP 503, type `https://api.master-acdc.dev/problems/catalog-unavailable`, Retry-After `1`; no crea pedido ni compra y no modifica stock

#### Scenario: Consultar pedidos con catálogo caído
- **WHEN** CUSTOMER consulta por el gateway detalle propio y listado PENDING con Catálogo caído y vistas completas
- **THEN** ambas respuestas son HTTP 200 con formato y alcance existentes; pedido y stock no cambian

#### Scenario: Circuito abierto crea con precio en cache sin esperar timeouts
- **WHEN** el circuito de Catálogo está abierto y CUSTOMER crea con el último precio conocido de cada línea con menos de 15 minutos
- **THEN** recibe HTTP 202 con `pricesFromCache: true` sin esperar los timeouts de precios ni de nombres; crea pedido y compra, no modifica stock y tolera la ausencia de nombres

#### Scenario: Circuito abierto informa Retry-After del tiempo de apertura
- **WHEN** el circuito de Catálogo está abierto y CUSTOMER crea sin último precio conocido vigente
- **THEN** recibe HTTP 503, type `https://api.master-acdc.dev/problems/catalog-unavailable`, con `Retry-After` igual al tiempo que el circuito sigue abierto; no crea pedido ni compra y no modifica stock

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

### Requirement: Errores de precios 4xx no activan el precio en cache
Cuando Catálogo rechaza la consulta de precios con un 4xx, la creación SHALL conservar su contrato sin usar el último precio conocido ni degradar a 503, por muchas veces que se repita.

#### Scenario: 404 product-not-found repetido no usa el precio en cache
- **WHEN** CUSTOMER crea con un producto desconocido y Catálogo responde 404 `product-not-found` repetidamente
- **THEN** cada intento responde HTTP 422, type `https://api.master-acdc.dev/problems/payment-price-unavailable`; no crea pedido ni compra y no modifica stock

#### Scenario: Otro 4xx repetido no usa el precio en cache
- **WHEN** CUSTOMER crea y Catálogo responde un 4xx distinto de `product-not-found` repetidamente
- **THEN** cada intento responde HTTP 500, type `https://api.master-acdc.dev/problems/catalog-call-failed`; no crea pedido ni compra y no modifica stock

### Requirement: Límite de concurrencia en la creación de pedido

El sistema SHALL limitar el número de creaciones de pedido simultáneas en Pedidos. Cuando el límite está ocupado, POST `/api/orders` SHALL responder HTTP 503 con ProblemDetail y cabecera `Retry-After`, sin crear pedido, iniciar la SAGA ni reservar stock. El límite SHALL ser global (no por usuario) y SHALL no afectar a las creaciones en curso.

#### Scenario: Cupo de creación agotado se rechaza
- **WHEN** el límite de creaciones simultáneas está ocupado y llega otra petición POST `/api/orders` con token válido
- **THEN** responde HTTP 503 con type `https://api.master-acdc.dev/problems/checkout-capacity-exceeded` y cabecera `Retry-After: 1`
- **AND** no se crea un pedido nuevo, no se inicia la SAGA ni se reserva stock; pedidos y stock no cambian y las creaciones en curso no se ven afectadas

#### Scenario: El límite es global entre sujetos
- **WHEN** varios sujetos distintos ocupan a la vez todo el límite de creaciones simultáneas
- **THEN** la siguiente petición POST `/api/orders`, de cualquier sujeto, responde HTTP 503 con type `https://api.master-acdc.dev/problems/checkout-capacity-exceeded` y cabecera `Retry-After: 1`, sin crear pedido ni reservar stock
