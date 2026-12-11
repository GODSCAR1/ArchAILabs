# gateway-circuit-breaker Specification

## Purpose
Cortocircuitar por servicio las rutas del gateway y devolver una respuesta de indisponibilidad correcta cuando un servicio no responde, sin afectar al resto.

## Requirements

### Requirement: Circuito independiente por servicio

El gateway SHALL mantener un circuit breaker por servicio enrutado: `ordering` (pedidos, autenticación, identidad y reservas de inventario), `catalog` y `payments`. Un fallo de un servicio SHALL abrir solo su circuito y SHALL no afectar a los demás.

#### Scenario: Fallo de Pedidos no corta el catálogo
- **WHEN** Pedidos deja de responder a POST `/api/orders` con token válido y su circuito se abre
- **THEN** cada petición a Pedidos responde HTTP 503 con type `https://api.master-acdc.dev/problems/service-unavailable` y cabecera `Retry-After`, sin llegar a Pedidos una vez abierto el circuito
- **AND** GET `/api/products/SKU-1` sigue llegando a Catálogo y conserva su HTTP 200; el fallback no crea pedidos ni modifica stock

#### Scenario: Circuitos separados por servicio
- **WHEN** el circuito de Catálogo está abierto y el de Pedidos sigue cerrado
- **THEN** GET `/api/products/SKU-1` responde HTTP 503 del fallback y POST `/api/orders` sigue llegando a Pedidos y conserva su HTTP 201
- **AND** ninguno de los dos fallbacks modifica pedidos ni stock

### Requirement: Clasificación de fallo del circuito

Solo los errores de transporte y los timeouts del gateway SHALL abrir el circuito. Una respuesta HTTP rápida del servicio (4xx, 401, 429 o un 503 de negocio como `catalog-unavailable`) SHALL pasar intacta y SHALL no abrir el circuito.

#### Scenario: Respuesta 4xx del servicio no abre el circuito
- **WHEN** Pedidos responde a POST `/api/orders` con HTTP 409 y type `https://api.master-acdc.dev/problems/order-conflict`, repetido muchas veces
- **THEN** el cliente recibe HTTP 409 con el cuerpo y type originales en cada petición y el circuito de Pedidos permanece cerrado
- **AND** cada petición se reenvía una sola vez; pedidos y stock no cambian

#### Scenario: Respuesta 503 de negocio no abre el circuito
- **WHEN** Catálogo responde a GET `/api/products/SKU-1` con HTTP 503 y type `https://api.master-acdc.dev/problems/catalog-unavailable`, repetido muchas veces
- **THEN** el cliente recibe HTTP 503 con el cuerpo y type originales y el circuito de Catálogo permanece cerrado

### Requirement: Fallback de indisponibilidad

Cuando el circuito está abierto o falla el transporte, el gateway SHALL responder mediante `/fallback/unavailable` con ProblemDetail y cabecera `Retry-After`, nunca con un HTTP 200 de cuerpo vacío. Los timeouts SHALL responder 504 `gateway-timeout`; los fallos de conexión y un circuito abierto SHALL responder 503 `service-unavailable`.

#### Scenario: Servicio caído responde 503 con Retry-After y abre el circuito
- **WHEN** Pedidos deja de responder (conexión fallida) y su circuito se abre
- **THEN** las peticiones a `/api/orders/**` responden HTTP 503 con type `https://api.master-acdc.dev/problems/service-unavailable` y cabecera `Retry-After`, sin llegar a Pedidos
- **AND** el fallback nunca responde HTTP 200 con cuerpo vacío; pedidos y stock no cambian

#### Scenario: Timeout responde 504 con Retry-After
- **WHEN** un servicio tarda más que el read-timeout del gateway
- **THEN** responde HTTP 504 con type `https://api.master-acdc.dev/problems/gateway-timeout` y cabecera `Retry-After: 1`
- **AND** no hay reintento; pedidos y stock no cambian

#### Scenario: Petición directa al fallback se rechaza
- **WHEN** un cliente llama directamente a GET o POST `/fallback/unavailable`, sin pasar por una ruta con circuito
- **THEN** el gateway responde HTTP 403 y no hay respuesta 503 de fallback; el fallback solo atiende el forward interno del filtro
