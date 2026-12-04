# Lab S24 — eventos de dominio en Kafka: procedimiento y evidencias

Complementa `docs/lab-s24-enunciado.md`. Decisiones: [ADR 0019](adr/0019-datos-personales-en-eventos-de-pedidos.md)
(eventos de pedidos) y [ADR 0020](adr/0020-publicacion-de-stock-por-eventos.md) (stock). Contratos y topics:
[events.md](events.md).

## Pasos 7 y 8 con Docker Compose (3 de diciembre de 2026)

Stack completo (`compose.yaml` + `compose.local.yaml`, variables de `~/.acdc-secrets/compose.env.sh`,
`COMPOSE_DISABLE_ENV_FILE=1`). Los comandos están en `docker/lab-s24.py` (cliente, productos y pedidos
por el gateway; exportación de `product_sales_view`; lag y reset de grupos).

Datos: dos productos con stock 50; 3 pedidos confirmados, 2 cancelados y 1 pendiente, con líneas en los
dos productos. Ranking antes de las pruebas: A `unitsSold=6, reserved=1`; B `unitsSold=3, reserved=2`.

### Paso 7: reconstrucción de la vista desde el topic

| Prueba | Procedimiento | Resultado |
|---|---|---|
| Reconstrucción | Exportar, parar catalog-service, `drop` de `product_sales_view`, `--reset-offsets --to-earliest` del grupo `catalog-service`, arrancar | Lag 0 en **7,1 s**; 2 = 2 documentos, exportación **idéntica** (`diff` vacío) |
| Reprocesar sin borrar | Parar, reset al principio, arrancar | Lag 0 en **12,4 s**; exportación **idéntica**: el consumidor idempotente no cambia nada |

La exportación ordena `appliedEvents`: los pedidos van en particiones distintas y, al reprocesar, el orden de
llegada entre pedidos cambia; el conjunto no. `lastOrderAt` usa `$max` por la misma razón.

### Paso 8: retirada de la llamada provisional y resiliencia

| Prueba | Procedimiento | Resultado |
|---|---|---|
| Catálogo parado | Con catalog-service parado, cancelar 3 pedidos pendientes | 200 en 34–55 ms; lag `catalog-service` = **3** (los tres `OrderCancelled`, partición 0) y `catalog-service-stock` = 6 (dos líneas por pedido → dos saldos liberados) |
| Catálogo vuelve | Arrancar catalog-service | Lag 0 en **8,1 s**; `best-sellers` refleja las cancelaciones (`reserved` vuelve a 1 y 2, `lastOrderAt` actualizado) |
| Ordering muere antes del relay | Kafka en pausa, cancelar un pedido, `kill` de ordering-service, reanudar Kafka, arrancar ordering | Antes: filas 30 (`order.placed.v1`) y 31 (`order.cancelled.v1`) con `published_at` nulo. Tras reiniciar: las dos publicadas; el log-end de su partición pasa de 3 a 5 y catalog-service las consume (lag 0) |
| Ficha por eventos | `GET /api/products/{sku}` frente a `stock` de Inventario | A: ficha 43 = Inventario 43 (`stock_version` 17); B: 45 = 45 (17). Ningún escritor HTTP: `PUT /internal/catalog/stock` está retirado y denegado (`CatalogSecurityMatrixIT`) |

Diferencia con el enunciado: el paso 8 pide **confirmar** tres pedidos con catalog-service parado. En este
repo crear un pedido consulta nombres y confirmar consulta precios a catalog-service de forma síncrona
(ADR 0017), así que sin catálogo responden 503 por diseño. La prueba usa **cancelaciones**, que no consultan
al catálogo y producen evento de pedido y de stock. El desacoplamiento probado es el de los efectos (vista de
ventas y disponibilidad); el de las consultas sigue siendo síncrono y está documentado en el ADR 0017.

Matar ordering "justo después de confirmar y antes del relay" no se puede hacer a mano: el relay pasa cada
segundo. Se fuerza el hueco pausando Kafka (`docker compose pause kafka`); al reanudarlo, el healthcheck tarda
en volver a `healthy` y compose no arranca ordering hasta entonces.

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

## Prueba de punta a punta del stock

Hecha en el paso 8 (tabla de arriba): pedidos creados y cancelados por el gateway, productores y consumidores
drenados, fichas con el saldo de Inventario y ninguna escritura HTTP de stock.
