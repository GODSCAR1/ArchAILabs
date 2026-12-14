# Spec Delta

## MODIFIED Requirements

### Requirement: Enrutamiento externo explícito

El gateway SHALL enviar pedidos y autenticación a Pedidos; reservas, administración y usuarios a Pedidos; productos a Catálogo y pagos a Pagos. La ruta de reservas SHALL tener prioridad sobre productos. SHALL conservar método, ruta, consulta y cuerpo. SHALL no enrutar `/internal/**`, `/.well-known/**`, `/actuator/**` ni rutas no declaradas.

#### Scenario: Producto público llega a Catálogo
- **WHEN** se solicita GET `/api/products/SKU-1?locale=es` sin token y Catálogo responde HTTP 200
- **THEN** el cliente recibe HTTP 200 con el cuerpo original y solo Catálogo recibe esa petición con su consulta intacta

#### Scenario: Reserva llega a Pedidos y no a Catálogo
- **WHEN** se solicita POST `/api/products/SKU-1/reservations` con token válido y Pedidos responde HTTP 201
- **THEN** el cliente recibe HTTP 201 y solo Pedidos recibe el método, ruta y cuerpo originales

#### Scenario: Rutas declaradas alcanzan su servicio
- **WHEN** se solicitan con token válido GET `/api/orders`, POST `/api/auth/login`, GET `/api/admin/users`, GET `/api/users/me`, GET `/api/products` y POST `/api/payments/authorizations`, con destinos simulados que responden HTTP 200
- **THEN** todas responden HTTP 200, llegan exclusivamente al destino declarado y cada petición se reenvía una sola vez

#### Scenario: Contratos internos no se exponen
- **WHEN** se solicita con token válido PUT `/internal/catalog/stock` o GET `/.well-known/jwks.json`
- **THEN** el gateway responde HTTP 404 con type `about:blank` y ningún servicio recibe la petición; pedidos y stock permanecen sin cambios

#### Scenario: Actuator nunca se reenvía
- **WHEN** se solicita con token válido GET `/actuator/prometheus`, `/actuator/health`, `/actuator/metrics` o `/actuator/env` en el puerto principal del gateway
- **THEN** responde HTTP 404 con type `about:blank` y ningún servicio recibe esas peticiones; pedidos y stock permanecen sin cambios
- **AND** GET `/actuator/prometheus` sin credenciales en su puerto de gestión responde HTTP 200 con métricas locales del gateway y cero reenvíos

### Requirement: Autenticación stateless en el borde

En el puerto principal el gateway SHALL admitir anónimos solo en GET `/api/products/**` y POST `/api/auth/register`, `/api/auth/login`, `/api/auth/refresh`, `/api/auth/logout`, `/api/auth/password-reset/request`, `/api/auth/password-reset/confirm`. El resto SHALL requerir JWT válido de usuario. Health y prometheus SHALL ser públicos solo en el puerto de gestión. SHALL no crear sesión HTTP ni decidir roles, permisos o propiedad.

#### Scenario: Pedido anónimo se rechaza antes del proxy
- **WHEN** se solicita POST `/api/orders` sin bearer, incluso aportando cookies o cabeceras de identidad
- **THEN** responde HTTP 401 en `application/problem+json`, type `https://api.master-acdc.dev/problems/unauthorized` y challenge `WWW-Authenticate: Bearer`
- **AND** ningún servicio recibe la petición; pedidos y stock permanecen sin cambios

#### Scenario: Pedido autenticado conserva Authorization
- **WHEN** se solicita POST `/api/orders` con token válido y el servicio responde HTTP 201
- **THEN** responde HTTP 201 con el cuerpo original y Pedidos recibe exactamente el valor original de `Authorization`, sin sesión HTTP del gateway

#### Scenario: Matriz de rutas públicas
- **WHEN** se consulta cada combinación pública de método y ruta sin token o con token válido, usando el puerto de gestión para health y prometheus y el principal para la API
- **THEN** health y prometheus responden HTTP 200 localmente y las demás conservan los HTTP 200 de los destinos simulados; no se exige un rol ni se crea sesión HTTP

#### Scenario: Matriz de rutas privadas
- **WHEN** se solicita POST `/api/orders`, POST `/api/products`, POST `/api/products/SKU-1/reservations`, POST `/api/payments/authorizations`, GET `/api/admin/users`, GET `/api/users/me`, GET `/api/auth/private` o GET `/api/categories` sin token
- **THEN** cada petición responde HTTP 401 con type `https://api.master-acdc.dev/problems/unauthorized`, `application/problem+json` y challenge Bearer, sin llamadas a servicios ni cambios en pedidos o stock
- **AND** con un token válido sin roles las rutas declaradas conservan HTTP 200 del destino simulado y `/api/categories` responde HTTP 404 con type `about:blank`, sin reenviarse ni modificar pedidos o stock

### Requirement: Validación completa del JWT

En la API del puerto principal, el gateway SHALL validar firma RS256 contra las claves públicas de Identidad, vigencia, emisor configurado y pertenencia de la audiencia de usuario configurada. SHALL rechazar bearer inválido incluso en rutas públicas de la API. Todo rechazo SHALL ser HTTP 401 con `application/problem+json`, type `https://api.master-acdc.dev/problems/unauthorized`, campos de problema y challenge Bearer, sin reenviar la petición.

#### Scenario: Matriz de tokens inválidos en cada ruta
- **WHEN** se solicita cada ruta pública y privada de la API en el puerto principal con token caducado, firma ajena, otro emisor o sin la audiencia de usuario esperada
- **THEN** cada combinación responde HTTP 401 con type `https://api.master-acdc.dev/problems/unauthorized`, los campos `type`, `title`, `status`, `detail`, `instance` y challenge Bearer
- **AND** ningún servicio de negocio recibe la petición; pedidos y stock permanecen sin cambios; solo se permite obtener las claves públicas para validar
