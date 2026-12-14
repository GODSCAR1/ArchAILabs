# gateway-edge Specification

## Purpose
Definir la frontera HTTP externa de la tienda: autentica y limita peticiones, elimina identidad no fiable y conserva los contratos HTTP de los servicios sin decidir reglas de negocio.

## Requirements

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

### Requirement: Limitación de pedidos por sujeto

El gateway SHALL permitir como máximo el cupo configurado de peticiones a `/api/orders/**` por sujeto autenticado, con capacidad inicial completa y reposición del cupo por minuto. Todos los endpoints de pedidos SHALL compartir el cupo del mismo sujeto. Sujetos distintos SHALL disponer de cupos independientes. Todo rechazo por cupo SHALL responder HTTP 429 con cabecera `Retry-After`.

#### Scenario: Petición 61 del mismo sujeto se limita
- **WHEN** un mismo sujeto realiza 61 peticiones POST `/api/orders` dentro del mismo intervalo de un minuto, con cupo 60 y destino que responde HTTP 201
- **THEN** las primeras 60 responden HTTP 201 y la petición 61 responde HTTP 429 con type `https://api.master-acdc.dev/problems/too-many-requests` y cabecera `Retry-After`
- **AND** el servicio recibe exactamente 60 peticiones; el rechazo no crea otro pedido ni modifica stock

#### Scenario: Renovar el token no renueva el cupo
- **WHEN** un sujeto agota su cupo de pedidos y utiliza otro token válido con el mismo sujeto, en otra ruta de pedidos y antes de la reposición
- **THEN** recibe HTTP 429 con type `https://api.master-acdc.dev/problems/too-many-requests` y cabecera `Retry-After`, sin llamada adicional ni cambios en pedidos o stock
- **AND** otro sujeto con cupo disponible recibe HTTP 200 del destino simulado

#### Scenario: Cupo de pedidos se repone
- **WHEN** un sujeto agota su cupo y transcurre un minuto hasta su reposición
- **THEN** una nueva petición GET `/api/orders` alcanza el servicio y conserva su HTTP 200

### Requirement: Limitación del login por IP del socket

El gateway SHALL limitar únicamente POST `/api/auth/login` por la dirección remota de la conexión y el cupo configurado por minuto. SHALL ignorar `X-Forwarded-For` y otras cabeceras de forwarding al elegir esa clave. El cupo de login SHALL ser independiente del de pedidos y del resto de autenticación. Todo rechazo por cupo SHALL responder HTTP 429 con cabecera `Retry-After`.

#### Scenario: Login 11 de la misma IP se limita
- **WHEN** una IP realiza 11 POST `/api/auth/login` antes de reponer el cupo 10, cambiando `X-Forwarded-For` en cada petición y con destino que responde HTTP 200
- **THEN** las primeras 10 responden HTTP 200 y la número 11 responde HTTP 429 con type `https://api.master-acdc.dev/problems/too-many-requests` y cabecera `Retry-After`
- **AND** solo llegan 10 logins al servicio; el rechazo no modifica pedidos ni stock

#### Scenario: IP distinta y refresh conservan su acceso
- **WHEN** una IP agota el cupo de login y otra IP solicita login, o la primera solicita POST `/api/auth/refresh`, con destino que responde HTTP 200
- **THEN** ambas peticiones responden HTTP 200 y llegan al servicio sin consumir el cupo agotado

### Requirement: Identidad externa descartada sin alterar credenciales

El gateway SHALL eliminar, sin distinguir mayúsculas, las cabeceras externas de identidad documentadas en su frontera, en todas las rutas al servicio. SHALL incluir identificadores de cliente/usuario y roles/permisos, incluidas las familias de identidad de proxies documentadas. SHALL preservar `Authorization`, `Cookie` y `X-XSRF-TOKEN`; cada servicio SHALL seguir validando identidad y autorización.

#### Scenario: Cabeceras de identidad no llegan a ningún destino
- **WHEN** se solicita una ruta de cada grupo enrutado con token válido y cabeceras de identidad de la lista documentada, incluidas variantes de mayúsculas, y los destinos responden HTTP 200
- **THEN** responde HTTP 200 y ningún destino recibe esas cabeceras; el bearer original llega intacto

#### Scenario: Refresh y logout conservan cookies y CSRF
- **WHEN** se solicita POST `/api/auth/refresh` o `/api/auth/logout` con `Cookie` y `X-XSRF-TOKEN` originales y el servicio responde HTTP 200 o HTTP 204 respectivamente
- **THEN** el gateway conserva esos estados, ambas cabeceras de petición y las cabeceras `Set-Cookie` del servicio, sin exigir su propio CSRF

### Requirement: Transparencia de respuestas del servicio

El gateway SHALL conservar el estado y el cuerpo de cualquier respuesta HTTP del servicio, incluidos 4xx/5xx, así como su tipo de contenido. SHALL no sustituir un error de negocio por un problema propio ni reintentar automáticamente la petición.

#### Scenario: Conflicto del servicio llega intacto
- **WHEN** Pedidos responde a POST `/api/orders` con HTTP 409 y `application/problem+json`, type `https://api.master-acdc.dev/problems/order-conflict`, y un cuerpo concreto
- **THEN** el cliente recibe exactamente HTTP 409, ese tipo de contenido y el mismo cuerpo y type; solo se ha enviado una petición
- **AND** el gateway no realiza cambios adicionales en pedidos ni stock

#### Scenario: Error 5xx del servicio no se reescribe
- **WHEN** Catálogo responde a GET `/api/products/SKU-1` con HTTP 503 y un cuerpo `application/problem+json` de type `https://api.master-acdc.dev/problems/catalog-unavailable`
- **THEN** el cliente recibe HTTP 503 con el mismo cuerpo y type, sin reintentos ni cambios en pedidos o stock

### Requirement: Fallos de transporte como problemas HTTP

Si no existe respuesta HTTP del servicio, el gateway SHALL convertir timeouts en 504 y conexiones
fallidas en 503, con los types indicados en los escenarios y `application/problem+json`, sin exponer
detalles internos, y SHALL añadir la cabecera `Retry-After`. SHALL no añadir reintentos propios ni repetir peticiones no idempotentes; se
admite como máximo una repetición del transporte para GET o HEAD.

#### Scenario: Servicio supera el timeout de lectura
- **WHEN** se solicita GET `/api/products/SKU-1` y el servicio tarda más que el timeout de lectura configurado
- **THEN** responde HTTP 504 en `application/problem+json` con type `https://api.master-acdc.dev/problems/gateway-timeout` y cabecera `Retry-After: 1`
- **AND** no hay reintento ni cambios en pedidos o stock

#### Scenario: Conexión de lectura al servicio falla
- **WHEN** se solicita GET `/api/products/SKU-1` y la conexión al destino se corta sin respuesta HTTP
- **THEN** responde HTTP 503 en `application/problem+json` con type `https://api.master-acdc.dev/problems/service-unavailable` y cabecera `Retry-After: 1`
- **AND** hay como máximo una repetición del transporte, sin cambios en pedidos o stock

#### Scenario: Conexión de escritura al servicio falla
- **WHEN** se solicita POST `/api/orders` con token válido y la conexión al destino se corta sin respuesta HTTP
- **THEN** responde HTTP 503 en `application/problem+json` con type `https://api.master-acdc.dev/problems/service-unavailable` y cabecera `Retry-After: 1`
- **AND** el destino recibe exactamente una petición; no se garantiza que el pedido no haya cambiado

### Requirement: Transparencia de la aceptación del checkout
El gateway SHALL conservar HTTP 202, cuerpo PENDING, Location y ETag de Pedidos sin esperar el resultado de la compra, inventar identidad de cliente ni repetir la creación.

#### Scenario: Aceptación de compra conserva Location y ETag
- **WHEN** un usuario autenticado solicita POST `/api/orders` y Pedidos responde HTTP 202 con Location `/api/orders/{id}`, ETag `"1"` y su cuerpo JSON
- **THEN** el cliente recibe HTTP 202, ambas cabeceras y el mismo cuerpo; Pedidos recibe una sola petición y conserva Authorization
- **AND** el proxy no añade cambios a pedido ni stock

### Requirement: Compresión negociada entre cliente y servicio
El gateway SHALL no negociar compresión con el servicio de destino en nombre del cliente: SHALL reenviar `Accept-Encoding` y `Content-Encoding` sin descomprimir ni reescribir el ETag, de modo que cliente y servicio acuerden la representación.

#### Scenario: La compresión la negocian cliente y servicio, no el proxy
- **WHEN** un usuario autenticado solicita POST `/api/orders` sin `Accept-Encoding` y Pedidos responde con ETag `"1"`
- **THEN** recibe el cuerpo identity y ETag `"1"`, sin `Content-Encoding`
- **AND** cuando el mismo cliente envía `Accept-Encoding: gzip`, el gateway lo reenvía, Pedidos comprime y recibe `Content-Encoding: gzip`, el cuerpo gzip y ETag `"1--gzip"`, coherentes entre sí

### Requirement: Ruta de confirmación retirada sin lógica en el proxy
El gateway SHALL seguir aplicando su autenticación y reenviar las rutas de pedidos por su grupo existente. SHALL no implementar confirmación ni sustituir el error de la operación retirada.

#### Scenario: Confirmación retirada conserva el rechazo de Pedidos
- **WHEN** un usuario autenticado solicita POST `/api/orders/{id}/confirmation` y Pedidos responde HTTP 404 con type `about:blank`
- **THEN** recibe HTTP 404 con el cuerpo y tipo de contenido originales, con un solo reenvío; pedido y stock no cambian
- **AND** sin bearer el gateway responde HTTP 401 con type `https://api.master-acdc.dev/problems/unauthorized`, sin reenviar ni modificar pedido o stock
