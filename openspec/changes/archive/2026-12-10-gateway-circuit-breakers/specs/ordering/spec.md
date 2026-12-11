# Spec Delta

## ADDED Requirements

### Requirement: Límite de concurrencia en la creación de pedido

El sistema SHALL limitar el número de creaciones de pedido simultáneas en Pedidos. Cuando el límite está ocupado, POST `/api/orders` SHALL responder HTTP 503 con ProblemDetail y cabecera `Retry-After`, sin crear pedido, iniciar la SAGA ni reservar stock. El límite SHALL ser global (no por usuario) y SHALL no afectar a las creaciones en curso.

#### Scenario: Cupo de creación agotado se rechaza
- **WHEN** el límite de creaciones simultáneas está ocupado y llega otra petición POST `/api/orders` con token válido
- **THEN** responde HTTP 503 con type `https://api.master-acdc.dev/problems/checkout-capacity-exceeded` y cabecera `Retry-After: 1`
- **AND** no se crea un pedido nuevo, no se inicia la SAGA ni se reserva stock; pedidos y stock no cambian y las creaciones en curso no se ven afectadas

#### Scenario: El límite es global entre sujetos
- **WHEN** varios sujetos distintos ocupan a la vez todo el límite de creaciones simultáneas
- **THEN** la siguiente petición POST `/api/orders`, de cualquier sujeto, responde HTTP 503 con type `https://api.master-acdc.dev/problems/checkout-capacity-exceeded` y cabecera `Retry-After: 1`, sin crear pedido ni reservar stock
