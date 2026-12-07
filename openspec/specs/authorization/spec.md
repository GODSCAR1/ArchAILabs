# authorization Specification

## Purpose
Restringe las operaciones de la tienda por permisos derivados de roles, preservando las lecturas públicas y evitando que autenticar equivalga a autorizar.

## Requirements

### Requirement: Permisos explícitos por rol

El sistema SHALL conceder solo estos permisos y unirlos en cuentas multirrol. ADMIN SHALL no heredar los de CUSTOMER. order:confirm-own SHALL servir solo a la API de Pagos.

| Rol | Permisos |
|---|---|
| CUSTOMER | order:create, order:read-own, order:cancel-own, order:confirm-own |
| CATALOG_MANAGER | product:write, stock:reserve |
| SUPPORT | order:read-any, order:refund |
| ADMIN | product:write, stock:reserve, order:read-any, order:refund, order:retry-compensation, user:read, user:manage |

#### Scenario: ADMIN no puede crear pedidos por su rol
- **WHEN** ADMIN solicita POST `/api/orders` válido
- **THEN** responde HTTP 403 con type `https://api.master-acdc.dev/problems/forbidden`; pedido y stock no cambian

#### Scenario: Roles combinados suman permisos sin perder restricciones
- **WHEN** CUSTOMER+CATALOG_MANAGER con cliente asociado crea un pedido válido y después usa reserva directa
- **THEN** POST `/api/orders` responde HTTP 202 con Location y la reserva directa HTTP 201
- **AND** solo la reserva directa modifica stock síncronamente; crear inicia su compra sin autorizar pagos por HTTP

#### Scenario: Solo ADMIN incorpora permiso de relanzar compensación
- **WHEN** se derivan permisos para cada rol conocido y para SUPPORT combinado con un rol desconocido
- **THEN** solo ADMIN incluye order:retry-compensation; SUPPORT conserva exactamente order:read-any y order:refund
- **AND** ADMIN no gana permisos de CUSTOMER y el token sigue sin claims adicionales

### Requirement: Authorities derivadas exclusivamente de roles conocidos
El sistema SHALL derivar ROLE_<rol> y permisos solo de roles conocidos del bearer validado. Roles desconocidos SHALL no conceder ninguna authority. Los claims emitidos SHALL seguir siendo exactamente iss, sub, aud, iat, exp, jti, roles, sv, sin permisos ni identificador de cliente.

#### Scenario: Rol desconocido no concede acceso
- **WHEN** un bearer válido con solo un rol desconocido solicita GET `/api/orders?status=PAID`
- **THEN** responde HTTP 403 con type `https://api.master-acdc.dev/problems/forbidden`; pedidos y stock no cambian

#### Scenario: Rol desconocido no elimina un rol conocido
- **WHEN** un bearer válido con SUPPORT y un rol desconocido consulta GET `/api/orders/{ajeno}` existente
- **THEN** responde HTTP 200, sin modificar pedido ni stock

#### Scenario: Claims permanecen exactos tras login
- **WHEN** una cuenta válida inicia sesión mediante POST `/api/auth/login`
- **THEN** responde HTTP 200 y el access token contiene exactamente los ocho claims iss, sub, aud, iat, exp, jti, roles, sv, sin email, permisos ni customerId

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

### Requirement: Permisos antes de consultar propiedad

El sistema SHALL rechazar operaciones sin permiso antes de consultar el pedido o su propietario. `order:read-any` SHALL ampliar solo lecturas de listado, detalle y soporte; SHALL nunca ampliar escrituras ni conceder `order:cancel-own`, `order:create`, `order:refund` o `order:retry-compensation`.

#### Scenario: Ausencia de permiso de lectura oculta existencia
- **WHEN** CATALOG_MANAGER consulta GET `/api/orders/{id}` propio, ajeno o inexistente
- **THEN** responde siempre HTTP 403 con type `https://api.master-acdc.dev/problems/forbidden`, sin consultar la propiedad ni modificar pedidos o stock

#### Scenario: Lectura global no concede cancelación
- **WHEN** SUPPORT solicita POST `/api/orders/{id}/cancellation` para cualquier pedido
- **THEN** responde HTTP 403 con type `https://api.master-acdc.dev/problems/forbidden`; pedidos y stock no cambian

### Requirement: Matriz de acceso para recuperación y exports
El sistema SHALL ampliar la matriz vigente con las filas siguientes para peticiones válidas y datos independientes por combinación. Los rechazos SHALL conservar cuentas, versiones, familias, archivos, pedidos y stock; 401 SHALL usar type `https://api.master-acdc.dev/problems/unauthorized` y challenge Bearer; 403 SHALL usar type `https://api.master-acdc.dev/problems/forbidden`.

#### Scenario: Matriz de recuperación y descarga administrativa

| Endpoint | Anónimo | CUSTOMER | CATALOG_MANAGER | SUPPORT | ADMIN |
|---|---|---|---|---|---|
| POST /api/auth/password-reset/request | 202 | 202 | 202 | 202 | 202 |
| POST /api/auth/password-reset/confirm | 204 | 204 | 204 | 204 | 204 |
| GET /api/admin/exports?name=pedidos.csv | 401 | 403 | 403 | 403 | 200 |

- **GIVEN** una cuenta de recuperación habilitada distinta del actor, token vigente para confirmar, un export existente y bearer vigente en las columnas autenticadas
- **WHEN** se ejecuta cada combinación de endpoint y rol de la tabla
- **THEN** devuelve el HTTP de la celda y el type indicado en rechazos; ningún rechazo cambia cuentas, versiones, familias, archivos, pedidos ni stock
- **AND** request solo notifica y registra la solicitud; confirm solo cambia las credenciales y el estado de recuperación y sesión de su destinatario; la descarga no cambia datos; pedidos y stock permanecen sin cambios en todas las combinaciones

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

### Requirement: Matriz de soporte y recuperación de compras

Los endpoints nuevos SHALL exigir los permisos acordados antes de consultar recursos. 401 SHALL usar type `https://api.master-acdc.dev/problems/unauthorized` y challenge Bearer; 403 SHALL usar type `https://api.master-acdc.dev/problems/forbidden`. Las denegaciones SHALL conservar pedido, SAGA, historial, comandos y stock. Lectura global y permiso de reembolso SHALL no conceder relanzamiento.

#### Scenario: Matriz de soporte y relanzamiento respeta autoridades

| Endpoint | Recurso | Anónimo | CUSTOMER | CATALOG_MANAGER | SUPPORT | ADMIN |
|---|---|---|---|---|---|---|
| GET /api/orders/{id}/support | propio completo | 401 | 403 | 403 | 200 | 200 |
| GET /api/orders/{id}/support | ajeno completo | 401 | 403 | 403 | 200 | 200 |
| POST /api/orders/{id}/checkout/compensation-retry | propio atascado | 401 | 403 | 403 | 403 | 202 |
| POST /api/orders/{id}/checkout/compensation-retry | ajeno atascado | 401 | 403 | 403 | 403 | 202 |

- **GIVEN** recursos independientes y válidos, con vista completa para leer y SAGA COMPENSATION_STUCK para relanzar
- **WHEN** se ejecuta cada celda con bearer real para cada rol autenticado
- **THEN** responde el HTTP literal de la tabla; los rechazos usan el type indicado y conservan todos los datos
- **AND** GET no modifica pedido ni stock y POST solo confirma la recuperación durable del paso atascado, sin cambiar pedido o stock dentro de la petición

#### Scenario: Permisos de soporte ocultan existencia al no autorizado
- **WHEN** CUSTOMER, CATALOG_MANAGER o UNKNOWN consulta GET `/api/orders/{id}/support` propio, ajeno o inexistente, o SUPPORT y CUSTOMER+SUPPORT intenta POST `/api/orders/{id}/checkout/compensation-retry` para esos destinos
- **THEN** responde siempre HTTP 403 con type `https://api.master-acdc.dev/problems/forbidden` antes de consultar el recurso
- **AND** conserva pedido, SAGA, historial, comandos y stock; ni lectura global ni reembolso habilitan el relanzamiento
