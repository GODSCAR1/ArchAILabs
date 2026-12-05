# Spec Delta

## MODIFIED Requirements

### Requirement: Confirmación y autorización del pago
El sistema SHALL permitir POST `/api/orders/{id}/confirmation` para un pedido propio PENDING con `order:confirm-own`, reservando el estado PAYING antes de solicitar autorización. Una autorización aceptada SHALL finalizar en PAID y registrar un evento de confirmación en la misma transacción. Confirmar SHALL no modificar el saldo de Inventario: el saldo se descontó al crear el pedido y su publicación sale del cambio de saldo, no de la confirmación.

#### Scenario: Pago autorizado confirma pedido y proyecta stock
- **WHEN** el propietario confirma un pedido PENDING y la pasarela autoriza
- **THEN** responde HTTP 200 con id, status PAID y líneas, sin customerId; existe exactamente un evento de confirmación y el stock reservado no cambia

#### Scenario: Pedido no pendiente no inicia pago
- **WHEN** el propietario confirma un pedido PAYING, PAID o CANCELLED
- **THEN** responde HTTP 409 con type `https://api.master-acdc.dev/problems/order-not-confirmable`; pedido y stock no cambian y no se solicita autorización

#### Scenario: Pedido ajeno o inexistente no inicia pago
- **WHEN** un cliente confirma un pedido ajeno o inexistente
- **THEN** responde HTTP 404 con type `https://api.master-acdc.dev/problems/order-not-found`; pedido y stock no cambian y no se solicita autorización

#### Scenario: Fallo al registrar confirmación revierte ambos cambios
- **WHEN** la pasarela autoriza pero falla el registro del evento de confirmación, mediante un spy del puerto de outbox compartido en `IntegrationTest`
- **THEN** no se confirma la transición a PAID ni se registra evento; el stock no cambia y el pedido permanece PAYING

### Requirement: Llamadas remotas sin transacción de base de datos
El sistema SHALL consultar precios y autorizar pagos sin mantener activa una transacción de base de datos durante la llamada remota. SHALL conservar el registro atómico de pedido confirmado y evento.

#### Scenario: Confirmación libera transacciones antes de solicitar precios y pago
- **WHEN** el propietario confirma un pedido y los servicios remotos responden correctamente
- **THEN** las consultas remotas ocurren sin transacción de base de datos activa; responde HTTP 200 con pedido PAID, registra confirmación e identifica un único intento, sin cambiar el stock reservado

### Requirement: Recuperación de confirmación tras caída de catálogo
El sistema SHALL permitir reintentar por el gateway la confirmación que falló por catálogo caído cuando este se recupere, sin reiniciar Pedidos ni reservar stock otra vez.

#### Scenario: Catálogo caído se recupera sin reiniciar pedidos
- **WHEN** el catálogo está parado y el propietario confirma por el gateway un pedido sin importe fijado
- **THEN** recibe HTTP 503 con type `https://api.master-acdc.dev/problems/catalog-unavailable` y `Retry-After: 1`; el pedido sigue PENDING y stock, contador e importe permanecen sin cambios
- **AND** tras arrancar catálogo, reintentar responde HTTP 200 con PAID y una autorización efectiva; el stock no se reserva de nuevo

## REMOVED Requirements

### Requirement: Entrega recuperable de confirmación
**Reason:** La confirmación deja de publicar stock al catálogo; no existe un flujo de confirmaciones pendientes hacia el catálogo.
**Migration:** Sustituido por el evento `StockLevelChanged` que emite cada cambio de saldo y por la reconciliación periódica como red de seguridad.

### Requirement: Registro seguro de fallos de publicación de stock
**Reason:** El relay HTTP de confirmaciones se retira y `StockReconciliationJob` deja de llamar por HTTP; no queda publicación HTTP de stock que registrar.
**Migration:** El registro seguro de fallos sigue vigente en los adaptadores de salida restantes (precios y pagos) sin cambios.
