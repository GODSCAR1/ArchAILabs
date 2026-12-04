# Lab S24 — publicación de stock por eventos: procedimiento y evidencias

Complementa `docs/lab-s24-enunciado.md`. Las decisiones están en el
[ADR 0020](adr/0020-publicacion-de-stock-por-eventos.md) y el contrato en
[events.md](events.md).

## Corte de la publicación HTTP

1. Desplegar V16 (`stock_version`, `inventory_stock_outbox` y carga inicial) junto con el nuevo
   `StockRepositoryAdapter`. El backfill encola todos los saldos existentes, incluidos los ceros.
2. Activar `InventoryStockKafkaRelay` y su scheduler. El relay publica pendientes con clave
   `productId`; un broker caído deja las filas pendientes y no modifica saldos ni pedidos.
3. Arrancar el consumidor de Catálogo (`catalog-service-stock`) con el topic
   `inventory.stock-levels`. La proyección actualiza `availableStock` y `stockVersion` en una sola
   operación y solo con versión mayor.
4. Retirar el escritor HTTP antes de dar el corte por terminado: `PUT /internal/catalog/stock`
   responde 401 sin JWT y 403 con cualquier audiencia aceptada, incluida SERVICE. No queda ningún
   `CatalogStockClient` ni `StockProjectionAdapter`.
5. Confirmar que el flujo de confirmación ya no escribe `order_confirmation_outbox`; la tabla se
   conserva con su histórico y `OrderConfirmed` sigue en `outbox_event`.

## Replay

1. Anotar los offsets finales de `inventory.stock-levels` y el estado de la proyección
   (`availableStock` y `stockVersion` por producto, más las fichas cacheadas).
2. Parar el contenedor del listener de stock y reiniciar el grupo `catalog-service-stock` desde el
   principio. Los duplicados y los valores viejos se descartan por `stockVersion`.
3. Consumir hasta los offsets anotados y comparar: disponibilidad, versión, resto del producto y
   fichas cacheadas no cambian.

## Reconstrucción desde el topic compactado

1. Exportar, solo desde Catálogo, la disponibilidad y `stockVersion` de los productos existentes.
2. Reinicializar esos dos campos y las cachés de fichas.
3. Reproducir únicamente el último registro retenido de cada producto en un topic de prueba
   compactado, incluidos los agotados (`available: 0`).
4. Comparar con la exportación: deben coincidir exactamente, sin consultar Inventario y sin
   modificar pedidos, precios, reseñas ni ventas.

Medición local de `StockLevelReplayIT` (PostgreSQL, MongoDB, Redis y Kafka de Testcontainers, sin
caché de resultados): replay con el grupo de stock parado y reanudado desde el principio, 0,75 s;
reconstrucción desde el topic compactado, 0,80 s; último saldo con cero, 1,70 s.

## Pendiente de evidencia manual

La prueba de punta a punta con Compose y el gateway (crear producto y saldo, crear y confirmar un
pedido, drenar productores y consumidores, GET de ficha con el saldo esperado y evidencia de cero
PUT de stock) la registra una persona. No se automatiza en este change.
