# payment-authorizations Specification

## Purpose
Simular la autorización de pagos con persistencia idempotente y acceso restringido a clientes autorizados.

## Requirements

### Requirement: Autorización simulada
El servicio SHALL aceptar POST `/api/payments/authorizations` con `Idempotency-Key`, `amount` y `currency`, y rechazar importes superiores al máximo configurado.

#### Scenario: Importe autorizado
- **WHEN** un cliente autorizado solicita un importe válido no superior al máximo con clave nueva
- **THEN** responde HTTP 200 con `{"status":"AUTHORIZED"}` y registra una autorización.

#### Scenario: Importe superior al máximo
- **WHEN** un cliente autorizado solicita un importe superior al máximo con clave nueva
- **THEN** responde HTTP 402 con type `https://api.master-acdc.dev/problems/payment-declined` y motivo en `detail`; pedido y stock no cambian.

### Requirement: Idempotencia de autorización
El servicio SHALL asociar cada par de sujeto del JWT y clave al cuerpo y al resultado, incluso si se rechaza, y reproducir la respuesta original sin crear otra autorización para peticiones equivalentes del mismo sujeto, también bajo concurrencia.

#### Scenario: Repetición idéntica
- **WHEN** el mismo sujeto repite una solicitud previamente procesada con la misma clave y cuerpo
- **THEN** responde con el mismo HTTP y cuerpo que la primera solicitud, ya sea HTTP 200 o HTTP 402 con type `https://api.master-acdc.dev/problems/payment-declined`, sin crear otra autorización; pedido y stock no cambian.

#### Scenario: Conflicto de idempotencia
- **WHEN** el mismo sujeto reutiliza una clave con otro importe o moneda
- **THEN** responde HTTP 409 con type `https://api.master-acdc.dev/problems/idempotency-conflict`; el resultado original, pedido y stock no cambian.

#### Scenario: Misma clave de otro usuario
- **WHEN** otro sujeto autorizado usa una clave ya utilizada por un usuario distinto con un importe válido no superior al máximo
- **THEN** responde HTTP 200 con `{"status":"AUTHORIZED"}` y registra una autorización independiente sin devolver el resultado del primer usuario.

### Requirement: Acceso a pagos
El servicio SHALL validar JWT de usuario con el emisor, audiencia y claves públicas de Identidad, y autorizar el cobro solo con `order:confirm-own`. Los errores 401 y 403 SHALL ser ProblemDetail; 401 SHALL conservar el desafío Bearer.

#### Scenario: Matriz de autorización de pagos
- **WHEN** se solicita una autorización válida como anónimo, CUSTOMER, CATALOG_MANAGER, SUPPORT o ADMIN
- **THEN** anónimo recibe HTTP 401 con type `https://api.master-acdc.dev/problems/unauthorized`, CUSTOMER HTTP 200 y los demás HTTP 403 con type `https://api.master-acdc.dev/problems/forbidden`; los rechazos no crean autorizaciones ni cambian pedido o stock.

#### Scenario: Token inválido o claves no disponibles
- **WHEN** se solicita una autorización con JWT inválido, emisor o audiencia incorrectos, o no hay claves disponibles ni en caché
- **THEN** responde HTTP 401 con type `https://api.master-acdc.dev/problems/unauthorized`; no crea autorización ni cambia pedido o stock.

#### Scenario: Health público
- **WHEN** cualquiera de los actores de la matriz consulta GET `/actuator/health` con dependencias sanas
- **THEN** responde HTTP 200.
