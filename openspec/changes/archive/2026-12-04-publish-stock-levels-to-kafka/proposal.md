# Proposal

## Why

Las dos publicaciones provisionales de stock por HTTP del ADR 0017 acoplan Inventario con Catálogo y no protegen frente a valores antiguos. El paso 8 del lab S24 las sustituye por eventos de saldo absoluto, versionados y durables, para actualizar y reconstruir la disponibilidad sin llamar por HTTP a Catálogo.

## What Changes

- Publicar `StockLevelChanged` v1 en `inventory.stock-levels`, clave `productId`, seis particiones y `cleanup.policy=compact`, con `available` absoluto y `stockVersion` persistente por producto.
- Registrar cada cambio real de saldo en el adaptador de persistencia de Inventario: en la misma transacción que cambia `available`, incrementar `stock_version` e insertar la fila en `inventory_stock_outbox`. Caminos de escritura cubiertos: reserva de pedidos (`discountIfAvailable`), reserva directa (`save`), liberación (`release`) y ajuste autorizado (`save`). El fallo del registro del evento revierte el cambio de saldo.
- Usar `inventory_stock_outbox`, propiedad exclusiva de Inventario, y un relay propio con las garantías de `OutboxKafkaRelay`: ACK antes de marcar, identidad estable, entrega al menos una vez y versiones no decrecientes por producto, también con varios workers.
- **BREAKING:** retirar el flujo `order_confirmation_outbox` completo —la escritura en la confirmación, `OrderConfirmationRelay`, `ScheduledConfirmationRelay` y su configuración—, sin puente: confirmar no cambia `available` y cada cambio real ya emite su evento. No se borra la tabla ni su histórico.
- Conservar `StockReconciliationJob` como red de seguridad por lotes: republica el saldo y la versión actuales sin incrementar la versión.
- Proponer una migración transaccional que inicialice versiones y encole todos los saldos existentes, incluidos los de cero. No depender del primer ciclo programado para poblar el topic.
- Consumir con grupo `catalog-service-stock` y actualizar disponibilidad y versión conjuntamente solo si la versión recibida es mayor. Mantener invalidación de caché únicamente cuando cambia la disponibilidad.
- Declarar `inventory.stock-levels-dlt` en catalog-service. Reutilizar el manejador del change `project-order-events-in-catalog`, resolviendo el DLT por topic de origen y admitiendo los dos tipos de mensaje y bytes ilegibles.
- **BREAKING:** retirar `PUT /internal/catalog/stock`, `CatalogStockClient`, `StockProjectionAdapter` y el envío HTTP asociado. Regenerar OpenAPI; una persona modifica la matriz y los guardianes afectados y aprueba la retirada del contrato interno.
- Documentar topics, versión, carga inicial, corte, replay y reconstrucción. Probar publicación transaccional, concurrencia, valores antiguos, duplicados, caída/reinicio y reconstrucción con los últimos registros compactados.

## Capabilities

### New Capabilities

- `stock-level-events`: contrato de saldo absoluto, publicación durable ordenada, carga inicial, consumo, DLT y reconstrucción desde un topic compactado.

### Modified Capabilities

- `inventory`: añadir la garantía de versión y evento atómicos con cada cambio real del saldo, conservando atomicidad, bloqueos y respuestas existentes.
- `catalog-service-integration`: sustituir publicación interna HTTP, ciclos periódicos y recuperación por eventos versionados; retirar la operación HTTP y conservar las consultas de precios y las garantías de caché.
- `order-payment`: la confirmación deja de publicar stock; el pago conserva sus reglas y el saldo se publica al cambiar.
- `order-event-history`: la publicación de stock sale del cambio de saldo, no de la confirmación.

## Impact

- **Raíz / ordering-service:** persistencia de Inventario, migración nueva posterior a V15, nuevo outbox/relay/topic, reconciliación y retirada del relay de confirmaciones. El histórico `outbox_event` sigue siendo exclusivo de Pedidos.
- **catalog-service:** entrada Kafka, proyección Mongo atómica, metadato interno `stockVersion`, configuración de errores y retirada de la entrada HTTP. Sin cambiar la forma pública de ficha/buscador ni `product_sales_view`.
- **Contratos:** nuevos `api/events/stock-level-changed.v1.schema.json` y `.example.json`; ejemplos propios en tests de Catálogo; retirada generada de la operación y `StockRequest` de `catalog-service/api/openapi.yaml`.
- **Documentación:** `docs/events.md`, `docs/caching.md`, `docs/catalog-model.md`, `docs/architecture/workspace.dsl`, evidencias en `docs/lab-s24.md` y reglas de eventos en ambos `AGENTS.md`.
- **Prerrequisitos humanos:** nuevo ADR que sustituya las filas de stock y las partes correspondientes de los apartados 4, 6 y 7 del ADR 0017; actualización previa de `docs/domain/context-map.md` con el dueño de la nueva tabla y la relación por eventos; revisión de esta propuesta. El ADR debe aprobar también la captura transaccional en persistencia descrita en el diseño.
- **Protegidos y guardianes:** el inventario exacto de rutas y modificaciones humanas está en `design.md`, sección «Archivos protegidos y guardianes». Incluye migración esperada en `SchemaIT`, dueño en `TableOwnershipTest`, limpieza común, matriz, validador Mongo, manejador de errores y pruebas HTTP de stock. No basta con autorizar la tabla.
- Kafka, PostgreSQL, MongoDB y sus dependencias de test ya están instalados. No se propone una dependencia nueva.

## Non-goals

- Cambiar el cálculo o la consulta HTTP de precios: confirmar por primera vez sigue necesitando Catálogo para fijar el importe. La prueba de consumidor detenido pausa el consumidor de stock, no promete confirmar sin el servicio de precios.
- Crear un caso de uso de reposición ni resolver H11 (quién ajusta el saldo tras una rotura). Se captura un ajuste autorizado cuando ocurre; no se decide cuándo debe ocurrir.
- Cambiar reglas de reservas, cancelación, cobro, ventas, expiración o reembolso.
- Migrar las proyecciones CQRS de Pedidos a Kafka, publicar `OrderRefunded`, compartir persistencia entre contextos o generalizar `OutboxKafkaRelay`.
- Reconstruir productos, precios o reseñas desde stock; se reconstruyen únicamente disponibilidad y versión sobre productos existentes.
- Retirar tablas históricas o el emisor de tokens de servicio de Identidad en este change. El transporte de stock deja de utilizarlo y la separación de audiencias sigue vigente.
- Automatizar la prueba de punta a punta: la prueba E2E es manual (pasos 7 y 8 con Compose y el gateway) y la registra una persona en `docs/lab-s24.md`.

## Review boundary

Estos artefactos son planificación. La aprobación de outbox propio y versión persistente no autoriza a modificar zonas protegidas ni a implementar. Primero una persona revisa el ADR, el mapa, el corte y los cambios de guardianes; la implementación requiere una nueva petición explícita de apply.
