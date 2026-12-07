# Spec Delta

## MODIFIED Requirements

### Requirement: Permisos explícitos por rol
El sistema SHALL conceder únicamente los permisos siguientes y unirlos en cuentas multirrol. ADMIN SHALL no heredar permisos CUSTOMER. El permiso order:confirm-own SHALL conservarse para la API propia de Pagos, aunque se retire la confirmación HTTP de Pedidos.

| Rol | Permisos |
|---|---|
| CUSTOMER | order:create, order:read-own, order:cancel-own, order:confirm-own |
| CATALOG_MANAGER | product:write, stock:reserve |
| SUPPORT | order:read-any, order:refund |
| ADMIN | product:write, stock:reserve, order:read-any, order:refund, user:read, user:manage |

#### Scenario: ADMIN no puede crear pedidos por su rol
- **WHEN** ADMIN solicita POST `/api/orders` válido
- **THEN** responde HTTP 403 con type `https://api.master-acdc.dev/problems/forbidden`; pedido y stock no cambian

#### Scenario: Roles combinados suman permisos sin perder restricciones
- **WHEN** CUSTOMER+CATALOG_MANAGER con cliente asociado crea un pedido válido y después usa reserva directa
- **THEN** POST `/api/orders` responde HTTP 202 con Location y la reserva directa HTTP 201
- **AND** solo la reserva directa modifica stock síncronamente; crear inicia su compra sin autorizar pagos por HTTP

### Requirement: Matriz de acceso por endpoint y rol
El sistema SHALL aplicar esta matriz con recursos válidos e independientes. 401 SHALL usar type `https://api.master-acdc.dev/problems/unauthorized`, 403 `https://api.master-acdc.dev/problems/forbidden`, 404 el del recurso. Los rechazos SHALL conservar pedido y stock. La cancelación exitosa SHALL usar un PENDING legado sin compra.

#### Scenario: Matriz de acceso con recursos válidos

| Endpoint | Anónimo | CUSTOMER | CATALOG_MANAGER | SUPPORT | ADMIN |
|---|---|---|---|---|---|
| GET /api/products/A01 | 200 | 200 | 200 | 200 | 200 |
| POST /api/products | 401 | 403 | 201 | 403 | 201 |
| PUT /api/products/{id} | 401 | 403 | 200 | 403 | 200 |
| POST /api/products/{id}/reservations | 401 | 403 | 201 | 403 | 201 |
| POST /api/orders | 401 | 202 | 403 | 403 | 403 |
| GET /api/orders?status=PAID | 401 | 200 | 403 | 200 | 200 |
| GET /api/orders/{propio} | 401 | 200 | 403 | 200 | 200 |
| GET /api/orders/{ajeno} | 401 | 404 | 403 | 200 | 200 |
| POST /api/orders/{propio}/cancellation | 401 | 200 | 403 | 403 | 403 |
| POST /api/orders/{ajeno}/cancellation | 401 | 404 | 403 | 403 | 403 |
| POST /api/orders/{id}/refund | 401 | 403 | 403 | 200 | 200 |
| GET /api/admin/users | 401 | 403 | 403 | 403 | 200 |
| POST /api/admin/users/{id}/block | 401 | 403 | 403 | 403 | 204 |
| POST /api/admin/users/{id}/unblock | 401 | 403 | 403 | 403 | 204 |
| GET /actuator/health | 200 | 200 | 200 | 200 | 200 |
| GET /actuator/metrics | 401 | 401 | 401 | 401 | 401 |

- **GIVEN** fixtures independientes, precios disponibles, cliente asociado para pedidos propios, PENDING sin compra para cancelar y PAID para reembolsar; objetivos independientes de gestión, habilitados para bloquear y bloqueados para desbloquear; versión de sesión vigente
- **WHEN** se ejecuta cada combinación con bearer real en las columnas autenticadas
- **THEN** devuelve el HTTP de la celda y su type de error; 404 de pedidos usa `https://api.master-acdc.dev/problems/order-not-found` y 404 de usuarios `https://api.master-acdc.dev/problems/user-not-found`
- **AND** todos los rechazos conservan cuentas, versiones, familias, pedidos, compras, comandos, productos y stock
- **AND** cada éxito aplica solo su efecto; crear devuelve Location y no modifica stock dentro de la petición; lecturas no modifican datos, gestión no modifica negocio y metrics no acepta bearer de API

## REMOVED Requirements

### Requirement: Permiso de confirmación de pedido propio
**Reason**: SHALL retirarse la operación de confirmación HTTP de Pedidos, no el permiso usado por la API propia de Pagos.
**Migration**: CUSTOMER inicia la compra con `order:create`; se conservan permisos de consulta, cancelación y autorización propia de Pagos.

## ADDED Requirements

### Requirement: Protección de la ruta de confirmación retirada
POST `/api/orders/{id}/confirmation` SHALL seguir exigiendo bearer por la frontera general. Con identidad válida SHALL responder 404 estándar, sin resolver permiso de confirmación ni propiedad y sin efectos. SHALL no reintroducirse un endpoint de retirada ni autorización HTTP de pagos.

#### Scenario: La ruta de confirmación retirada exige bearer
- **WHEN** se solicita POST `/api/orders/{id}/confirmation` sin bearer válido
- **THEN** responde HTTP 401 con type `https://api.master-acdc.dev/problems/unauthorized` y challenge Bearer
- **AND** no consulta pedido o SAGA, no solicita pago ni modifica pedido, historial, comandos o stock

#### Scenario: La ruta de confirmación retirada responde 404 sin efectos
- **WHEN** CUSTOMER, CATALOG_MANAGER, SUPPORT, ADMIN o CUSTOMER+SUPPORT solicita la ruta retirada con bearer válido, para id propio, ajeno, inexistente o no UUID y cualquier estado previo
- **THEN** recibe HTTP 404 estándar (si hay ProblemDetail, type `about:blank`), sin distinguir existencia ni propiedad
- **AND** no consulta pedido o SAGA, no solicita pago y conserva pedido, versión, historial, importe histórico, comandos y stock, incluso al repetir la petición

### Requirement: Matriz de cancelación de compra orquestada
Autenticación, permiso y propiedad SHALL preceder al bloqueo semántico. Un propietario autorizado SHALL recibir 409 para cualquier PENDING con compra, PAID o REJECTED; un cliente ajeno SHALL recibir 404 y los roles sin permiso SHALL recibir 403, sin cambiar pedido ni stock.

#### Scenario: Matriz de cancelación de SAGA respeta permisos y propiedad
- **GIVEN** PENDING con compra en curso, PAID con compra COMPLETED o REJECTED con compra FAILED
- **WHEN** se solicita POST `/api/orders/{id}/cancellation` con cada identidad
- **THEN** aplica la tabla siguiente; pedido, compra, versión, eventos, comandos, dinero y stock no cambian

| Identidad | HTTP | ProblemDetail type |
|---|---|---|
| Anónimo | 401 | https://api.master-acdc.dev/problems/unauthorized |
| CUSTOMER propietario | 409 | https://api.master-acdc.dev/problems/order-not-cancellable |
| CUSTOMER ajeno | 404 | https://api.master-acdc.dev/problems/order-not-found |
| CUSTOMER+SUPPORT ajeno | 404 | https://api.master-acdc.dev/problems/order-not-found |
| CATALOG_MANAGER | 403 | https://api.master-acdc.dev/problems/forbidden |
| SUPPORT | 403 | https://api.master-acdc.dev/problems/forbidden |
| ADMIN | 403 | https://api.master-acdc.dev/problems/forbidden |
