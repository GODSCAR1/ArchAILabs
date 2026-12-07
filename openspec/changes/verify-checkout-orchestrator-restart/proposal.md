# Proposal

## Why

El paso 7 del lab S22 sigue sin una prueba integrada de recuperación del orquestador: reconstruir el dominio no demuestra que se consuma una respuesta conservada durante una interrupción. Tras los changes 1–5, falta comprobarlo desde la entrada HTTP y documentar el reinicio de proceso con el participante real de Pagos (ADR 0021).

## What Changes

- Añadir un IT que cree la compra por `POST /api/orders`, alcance CAPTURING_PAYMENT, detenga los listeners, publique la respuesta contractual de Pagos y los arranque de nuevo. Verificará COMPLETED, pedido PAID y una única solicitud durable `CapturePayment` para esa sagaId.
- Restaurar aceptación integrada en `checkout-saga` con un único escenario automático de nombre honesto. No se recupera literalmente «Reinicio real con cobro único», retirado por `close-checkout-spec-trace`: este IT no reinicia la JVM ni ejecuta payments-service.
- Garantizar la recuperación de los listeners en `finally`, también ante fallos del IT, sin crear otro contexto de Spring.
- Preparar un script de drill y el procedimiento en `docs/lab-s22.md`, usando un compose derivado y recursos exclusivos de `acdc-s22-restart`, sin editar `compose.yaml`.
- Reservar la ejecución del drill y la incorporación de su salida saneada a PERSONA. La evidencia de cobro único combina el IT de ordering, las garantías existentes de `payments-checkout` y el drill; no añade un escenario manual ni cambia `spec-trace`.

## Capabilities

### New Capabilities

Ninguna.

### Modified Capabilities

- `checkout-saga`: aceptación integrada de la recuperación tras detener y arrancar los consumidores del orquestador, sin volver a solicitar captura.

## Impact

- Prueba nueva en `src/test/java/com/codeja/master_acdc/ordering/CheckoutOrchestratorRestartIT.java`, reutilizando `CheckoutHttpSupport` → `CheckoutSupport` → `IntegrationTest` y `CheckoutKafka`.
- Documentación en `docs/lab-s22.md` y script nuevo en `scripts/verify-checkout-restart.py` (tarea PERSONA por ser `scripts/` zona protegida).
- Sin cambios de producción, tablas, contratos HTTP/Kafka, dependencias, configuración común, guardianes ni código de payments-service.
- La regresión incluye todos los IT de ordering e identity y los IT existentes de captura, duplicados y reinicio de Pagos, ejecutados secuencialmente en el homelab.

## Non-goals

- Historial de pasos del checkout, proyección de estado para el cliente, endpoint de soporte y relanzamiento de COMPENSATION_STUCK (change 6b).
- Matriz de fallos, cien compras aleatorias e invariantes del paso 9.
- `handle-stock-shortage-after-payment`, cancelación con devolución o nuevas reglas de precios.
- Afirmar exactly-once de Kafka, un reinicio real de proceso mediante el IT del monolito o un cargo bancario real mediante la pasarela simulada.
- Ejecutar el drill automáticamente, tocar contenedores existentes `acdc-*` o `pihole`, archivar o sincronizar specs.
