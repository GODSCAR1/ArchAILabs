# Proposal

## Why

El ADR 0017 separa la simulación de la pasarela del ciclo de pedidos. Hace falta implementar esa frontera sin alterar el contrato público ni la recuperación de los intentos de pago.

## What Changes

- Crear un servicio de autorización de pagos persistente, protegido por JWT e idempotente por sujeto y clave.
- Sustituir el cliente de pagos de pedidos por OpenFeign, conservando el puerto y traduciendo las respuestas y fallos al contrato existente.
- Documentar la topología efectiva y verificar cada servicio por separado antes del fast loop de la raíz.

## Capabilities

### New Capabilities

- `payment-authorizations`: autorización simulada, idempotencia y seguridad de la API de pagos.

### Modified Capabilities

Ninguna: la API y los requisitos de `order-payment` permanecen iguales.

## Impact

Nuevo servicio en `payments-service/`, adaptador y configuración de `ordering`, pruebas de integración y mapa C4. La fila 5 del mapa de contextos ya describe la relación autorizada por los ADR 0013, 0014 y 0017. La ventana protegida autoriza únicamente los archivos de tests listados para este cambio.

## Non-goals

- Separar el contexto de pagos y riesgo de Pedidos, capturar cobros reales o implementar reembolsos.
- Cambiar la API de pedidos, la matriz de seguridad de la raíz, dependencias o archivos protegidos.
- Implementar gateway, despliegue o migración posterior a `@HttpExchange`.
