# Proposal

## Why

Los GET de pedidos todavía consultan PostgreSQL y el detalle consulta Catálogo, aunque `emit-order-events-to-outbox` ya conserva eventos versionados. El lab S21 necesita lecturas independientes del agregado, reproducibles desde ese historial y con una barrera explícita para quien acaba de pagar.

## What Changes

- Servir listado y detalle desde dos vistas MongoDB de ordering, alimentadas por consumidores independientes del historial.
- Proyectar snapshots inmutables, estado monótono por versión e historial idempotente, incluso cuando la creación llega después de una confirmación.
- Importar mediante V13 los pedidos sin evento placed ni imported con `order.imported.v1` en versión 1; recuperar el estado inicial desde fromStatus del evento v2 si existe, o desde el estado actual si no hay eventos. Las transiciones posteriores ganan por versión, sin consultar Catálogo.
- Añadir `minVersion` opcional al detalle: vista suficientemente reciente o HTTP 503, ProblemDetail propio y `Retry-After: 1`.
- **BREAKING (semántica, no estructura JSON):** las lecturas pasan a consistencia eventual; nombres de producto y cliente son snapshots. `catalogAvailable` indica nombres capturados, no disponibilidad actual de Catálogo.
- Separar controladores de consultas y comandos; mover puertos de consulta a `application.port`.
- Documentar índices, consistencia, importación, parada y reconstrucción; verificar cero SQL de datos de pedidos y cero llamadas a Catálogo por GET.
- Añadir pruebas contra MongoDB real y PIT de proyectores, incluida la muerte del mutante que elimina el filtro de versión.

## Capabilities

### New Capabilities

- `order-read-models`: proyección recuperable, importación histórica, idempotencia, consumo independiente y reconstrucción de vistas de pedidos.

### Modified Capabilities

- `ordering`: consultas eventualmente consistentes, nombres capturados y contrato de versión mínima, manteniendo permisos, alcance, ordenación y cuerpos existentes.

## Impact

Ordering raíz: servicios de consulta, puertos, adaptadores web/JPA/Mongo, configuración y fixtures. MongoDB compartido como servidor con Catálogo, pero base `ordering` propia; dependencias Mongo de producción y Testcontainers. V13 añade checkpoints, fallos e importación en PostgreSQL.

Actualizar durante apply `docs/lab-s21.md`, ADR 0018, mapa C4, descripción vigente de la relación con Catálogo y reglas de proyectores en `AGENTS.md`. El design enumera las rutas protegidas exactas; se requiere ventana humana antes de apply. Los contratos se regeneran desde código.

La spec vigente exige «Nombres actuales en el detalle del pedido»: este cambio la sustituye expresamente. El change anterior permanece como dependencia implementada, sin archivarlo ni duplicar su capability.

## Non-goals

- Cambiar decisiones de pago, stock, cancelación o reembolso, ni resolver hotspots de negocio abiertos.
- Event sourcing del agregado, broker, transacciones distribuidas o eliminación del outbox de confirmación existente.
- Paginar el listado, añadir campos al JSON de respuesta o exponer historial por una nueva API.
- Recuperar nombres históricos de producto inexistentes o fabricar transiciones previas a la importación.
- Implementar código en esta fase de propuesta.
