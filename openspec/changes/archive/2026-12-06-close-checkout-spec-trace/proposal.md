# Proposal

## Why

El archivo de las entregas 1–4b del lab S22 dejó nueve escenarios sin trazabilidad exacta: mezcla contratos temporales ya superados, pruebas parciales y aceptación de entregas futuras. Hay que restablecer una correspondencia honesta entre especificación y evidencia y recuperar `verify-quality.sh --fast`, sin modificar ni eludir `scripts/spec-trace.sh`.

## What Changes

- Sustituir los requisitos temporales de ausencia de consumidores, productor de rechazo futuro y confirmación HTTP por los contratos vigentes, conservando sus garantías aplicables.
- Añadir pruebas completas de atomicidad con reentrega, compensaciones de ambos participantes y rechazo de cancelación PAID con y sin SAGA; no renombrar pruebas parciales como si cubrieran todo.
- Añadir primero una regresión roja de limpieza del seguimiento en memoria de Pagos y después replicar la solución local de ordering 4a, sin cambiar clasificación, esperas ni presupuestos.
- Retirar por decisión expresa de la persona la aceptación integrada de reinicio con cobro único hasta el change 6 y las invariantes completas de fallos hasta el change del paso 9. No retirar pruebas de dominio, persistencia ni participantes.
- Usar `REMOVED` y requisitos de reemplazo cuando proceda, autorizado por la persona: el gate actual solo reconoce retiradas de requirements completos en changes activos. Mantener intactos los escenarios todavía válidos y probar también todos los escenarios añadidos en los deltas.

## Capabilities

### New Capabilities

Ninguna.

### Modified Capabilities

- `checkout-messaging-contracts`: reemplazar la prohibición temporal de consumidores por la política documental de fallos con consumidores activos.
- `checkout-saga`: diferir explícitamente el requisito de aceptación integrada de recuperación e invariantes, manteniendo el resto de garantías.
- `order-event-publication`: sustituir el requisito mixto HTTP/orquestado por confirmación orquestada con importe y origen reales, sin alterar contratos históricos.
- `order-events-contract`: reemplazar la preparación previa al productor por el contrato de rechazo con productor activo y consumidores compatibles.

## Impact

Tests de `ordering` e `inventory` en la raíz y tests y manejador de fallos de `payments-service`. `ordering` y `payments-checkout` conservan sus requisitos: se completa su evidencia, por lo que no necesitan deltas artificiales. Se reutilizan las pruebas de consumidores de Catálogo sin modificarlo.

No hay endpoints, topics, tablas, dependencias ni relaciones entre módulos nuevas. Las verificaciones Java se ejecutarán en el homelab. Cualquier edición necesaria de guardianes o configuración protegida será tarea PERSONA, nunca una supresión.

## Non-goals

- Implementar reinicio integrado del orquestador, scheduler de timeouts, aceptación end-to-end del paso 9 o cancelación con devolución.
- Reabrir decisiones de negocio H4, H7 o H8, cambiar importes, permisos, contratos de eventos o autenticación.
- Tocar scripts, gates, umbrales, configuración protegida, specs principales o archivos archivados.
- Sincronizar o archivar este change: lo hará una persona tras revisar el PR.
