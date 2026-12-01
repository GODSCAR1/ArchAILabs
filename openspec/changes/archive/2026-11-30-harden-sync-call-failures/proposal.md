# Proposal

## Why

El paso 6 del lab S23 exige distinguir indisponibilidad transitoria de errores de integración: hoy el cliente de precios convierte también los 4xx inesperados en 503 reintentables. Falta una prueba HTTP propia del adaptador y una comprobación reproducible de caída y recuperación por el gateway.

## What Changes

- Clasificar precios por estado HTTP y `type`, nunca por `detail`: 200 válido calcula el importe; producto omitido o 404 de producto conocido conserva 422 `payment-price-unavailable`, el «UnknownProduct» de la tabla del lab en este contrato, sin renombrar la excepción ni alterar guardianes.
- Un 4xx inesperado pasa de 503 `catalog-unavailable` a 500 `catalog-call-failed`, sin `Retry-After` y con log de error seguro.
- Mantener 5xx, timeout y conexión reiniciada como 503 `catalog-unavailable` con `Retry-After`. Verificar que un retraso de 3 s termina antes de 2,5 s con el timeout de lectura existente de 2 s.
- Conservar el unitario del cálculo y añadir un IT HTTP con WireMock para toda la tabla.
- Verificar sin modificar `PaymentsAdapterIT`: ya cubre conexión reiniciada y 402/409. Por decisión humana, «declined con el motivo» significa motivo interno en los logs seguros existentes; no cambia el resultado, el puerto ni la respuesta pública.
- Corregir el registro de fallos HTTP de publicación de stock del relay de confirmaciones y de `StockReconciliationJob`: solo estado y `type` del problema si existe, nunca cuerpo ni mensaje de la excepción HTTP; verificar ambos caminos con WireMock y captura de logs.
- Añadir el IT de confirmación para comprobar precios y autorización sin transacción activa en el hilo llamante. El relay conserva la cobertura de `OutboxRelayIdempotencyIT`; para reconciliación se documenta la evidencia de código, sin nuevos IT del límite transaccional de estos dos caminos.
- Añadir aceptación Compose en `docker/`: caída de catálogo, confirmación 503, creación y lectura operativas, reconciliación tolerante al fallo y recuperación, restaurando siempre catálogo.
- Trazar cada escenario del delta con un test Java ejecutado por Verify y su `@DisplayName` exacto; la recuperación 503→200 tiene además un IT con WireMock. Compose y los guardianes intactos aportan evidencia complementaria, no sustituyen esa traza.
- Documentar en `docs/lab-s23.md` las decisiones de pagos y reseñas y la diferencia con el enunciado: los precios se consultan al confirmar, no al crear.

## Capabilities

### New Capabilities

Ninguna.

### Modified Capabilities

- `order-payment`: traducción de fallos de precios conservando el 422 existente para producto ausente, aislamiento transaccional de llamadas remotas y recuperación de proyección.
- `ordering`: creación y lecturas independientes de la disponibilidad de catálogo.

## Impact

Cliente de catálogo de la raíz, nueva excepción de fallo de integración y su traducción web, pruebas de checkout y del límite transaccional de confirmación; registro seguro de publicación de stock, verificación existente del relay y documentación de reconciliación; script de aceptación y documentación del lab. No se añaden dependencias, tablas, migraciones, puertos entre contextos ni relaciones del mapa arquitectónico. No se modifica código de otros servicios ni archivos protegidos.

## Non-goals

Contratos del paso 7; endpoint y degradación del paso 8; fallback de reseñas; circuit breakers o reintentos nuevos; política de precios, caducidad de reservas y demás hotspots abiertos; cambios en pagos, seguridad, configuración protegida, guardianes o infraestructura común de tests. Exponer motivos de pago requeriría otro change y un ADR.
