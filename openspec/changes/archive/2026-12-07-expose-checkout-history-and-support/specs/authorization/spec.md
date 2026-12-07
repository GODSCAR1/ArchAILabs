# Spec Delta

## MODIFIED Requirements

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

### Requirement: Permisos antes de consultar propiedad

El sistema SHALL rechazar operaciones sin permiso antes de consultar el pedido o su propietario. `order:read-any` SHALL ampliar solo lecturas de listado, detalle y soporte; SHALL nunca ampliar escrituras ni conceder `order:cancel-own`, `order:create`, `order:refund` o `order:retry-compensation`.

#### Scenario: Ausencia de permiso de lectura oculta existencia
- **WHEN** CATALOG_MANAGER consulta GET `/api/orders/{id}` propio, ajeno o inexistente
- **THEN** responde siempre HTTP 403 con type `https://api.master-acdc.dev/problems/forbidden`, sin consultar la propiedad ni modificar pedidos o stock

#### Scenario: Lectura global no concede cancelación
- **WHEN** SUPPORT solicita POST `/api/orders/{id}/cancellation` para cualquier pedido
- **THEN** responde HTTP 403 con type `https://api.master-acdc.dev/problems/forbidden`; pedidos y stock no cambian

## ADDED Requirements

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
