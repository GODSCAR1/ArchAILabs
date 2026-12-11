# Spec Delta

## MODIFIED Requirements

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
