# Proposal

## Why

La SAGA de checkout ya tiene dominio puro, pero carece de contratos de transporte y sus consumidores todavía ignoran el rechazo del pedido. El paso 4, primera mitad, del lab S22 debe fijar esos contratos y preparar las lecturas antes de habilitar cualquier productor, conforme al ADR 0021.

## What Changes

- Definir diez contratos v1 de checkout: cuatro comandos remotos y seis respuestas, con esquema autónomo y ejemplo por tipo, sobre común y correlación/partición por `sagaId`.
- Documentar tres topics y sus DLT futuros, grupos, responsables y retención de siete días; no declararlos ni arrancar consumidores nuevos.
- Añadir `OrderRejected` v1 a los contratos de `ordering.order-events`, con motivo, líneas y `payload.sagaId`, sin modificar los seis esquemas v1 publicados.
- Preparar Catálogo para liberar la reserva proyectada, resumen/detalle para REJECTED e historial, y ventas diarias para reconocer el rechazo sin efecto.
- **BREAKING:** ampliar el vocabulario de estado HTTP con REJECTED al añadirlo a `OrderStatus`; generar el contrato HTTP y someterlo a oasdiff, con aceptación PERSONA si corresponde. No añadir el motivo a las respuestas.
- Añadir pruebas de contrato, documentación, compatibilidad de consumidores, idempotencia, desorden y lectura; contratos protegidos y aceptaciones son trabajo PERSONA.

## Capabilities

### New Capabilities

- `checkout-messaging-contracts`: forma versionada de comandos/respuestas, correlación, límites de importe, traducción contractual de reserva cancelada y topología documentada.

### Modified Capabilities

- `order-events-contract`: séptimo evento v1, rechazo autosuficiente y evolución sin reescribir esquemas publicados.
- `product-sales-view`: interpretar el rechazo como liberación de la reserva proyectada, también con duplicados y desorden.
- `order-read-models`: consumir el rechazo antes del productor y consultar REJECTED sin exponer todavía su motivo.

## Impact

- Fuente contractual protegida: `api/events/` (once pares ya aportados por PERSONA, pendientes de verificar con los tests de contrato; no editarlos).
- Documentación: `docs/events.md`; planificación de declaraciones para pagos 3a, inventario 3b y orquestador.
- Código futuro de este change: `OrderStatus`, adaptadores de entrada de eventos de ordering y catalog-service, y tests/fixtures estrictamente necesarios.
- API: ampliación de enums de respuesta derivados de `OrderStatus`; `api/openapi.yaml` se obtiene del generador, nunca se edita a mano.
- Sin dependencias, puertos entre contextos, tablas, colecciones, índices ni migraciones nuevas. La V18 sigue reservada para `checkout_saga`.

## Non-goals

- No producir comandos/respuestas ni publicar `OrderRejected`; no crear `Order.reject()` ni un evento de dominio productor.
- No implementar listeners de checkout, casos de uso del orquestador, outbox de pagos, persistencia de la SAGA, compensaciones de participantes ni API 202.
- No cambiar el dominio `ordering.domain.checkout`, los comandos locales ni exponer/persistir el motivo en las vistas HTTP; esto último queda para el paso 8.
- No declarar topics/DLT ni cambiar manejadores de errores, dependencias o configuración protegida.
- No modificar `handle-stock-shortage-after-payment` ni `specify-checkout-saga-domain`; no sincronizar ni archivar specs.
