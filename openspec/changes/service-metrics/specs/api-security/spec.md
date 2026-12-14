# Spec Delta

## REMOVED Requirements

### Requirement: Operaciones aisladas de los bearer de API
**Reason**: La protección de los endpoints de Actuator con Basic de OPS se sustituye por la exposición de `health` y `prometheus` únicamente en un puerto de gestión sin credenciales; `/actuator/metrics` se retira.
**Migration**: `GET /actuator/prometheus` se consulta en el puerto de gestión (8081), accesible solo desde la red interna (Prometheus). El acceso del operador con Basic deja de tener efecto; `health` sigue siendo público.

## MODIFIED Requirements

### Requirement: Errores de seguridad interoperables
El sistema SHALL devolver los errores 401/403 como application/problem+json con type, title, status, detail e instance. SHALL conservar WWW-Authenticate donde el protocolo requiera challenge, incluido Bearer en API, y no revelar secretos ni datos personales en errores o logs.

#### Scenario: Error bearer conserva challenge y formato
- **WHEN** se llama GET `/api/orders?status=PAID` con bearer inválido
- **THEN** responde HTTP 401 con type `https://api.master-acdc.dev/problems/unauthorized`, los cinco campos, instance de la petición, Content-Type application/problem+json y WWW-Authenticate Bearer
- **AND** no modifica pedidos ni stock

#### Scenario: Error CSRF conserva formato de problema
- **WHEN** se solicita logout sin protección CSRF válida
- **THEN** responde HTTP 403 con type `https://api.master-acdc.dev/problems/forbidden` y los cinco campos en application/problem+json, sin modificar familias, pedidos ni stock

## ADDED Requirements

### Requirement: Actuator expuesto únicamente por el puerto de gestión
Los cuatro servicios SHALL exponer GET `/actuator/health` y GET `/actuator/prometheus` en un puerto de gestión propio (8081 en despliegue), sin exigir JWT ni Basic. GET `/actuator/prometheus` SHALL ser anónimo solo cuando la petición entra por el puerto de gestión. El puerto principal SHALL no servir prometheus. SHALL no exponerse otros endpoints de gestión. Las credenciales Basic de operaciones SHALL no autenticar la API.

#### Scenario: Health público
- **WHEN** se consulta GET `/actuator/health` sin credenciales y las dependencias están sanas
- **THEN** responde HTTP 200 sin detalles internos

#### Scenario: Prometheus anónimo solo por el puerto de gestión
- **WHEN** se consulta GET `/actuator/prometheus` sin credenciales por el puerto de gestión de cualquiera de los cuatro servicios
- **THEN** responde HTTP 200 con métricas y sin challenge de autenticación

#### Scenario: El puerto principal no sirve prometheus
- **WHEN** se consulta GET `/actuator/prometheus` sin credenciales por el puerto principal
- **THEN** no expone métricas: ordering-service responde HTTP 404 porque Actuator vive solo en el puerto de gestión, y los demás servicios responden HTTP 401 con challenge de autenticación; pedidos y stock permanecen sin cambios

#### Scenario: Otros endpoints de gestión no se exponen
- **WHEN** se consulta GET `/actuator/env`, GET `/actuator/configprops` o GET `/actuator/metrics` en el puerto de gestión
- **THEN** no devuelve configuración ni métricas: ordering-service responde HTTP 404 y los demás servicios responden HTTP 401 con challenge porque su cadena de seguridad intercepta antes de que falte el handler; pedidos y stock permanecen sin cambios

#### Scenario: Basic de operaciones no autentica la API
- **WHEN** se consulta GET `/api/orders?status=PAID` con Basic de OPS pero sin bearer en el puerto principal
- **THEN** responde HTTP 401 con type `https://api.master-acdc.dev/problems/unauthorized` y challenge Bearer, sin modificar pedidos ni stock
