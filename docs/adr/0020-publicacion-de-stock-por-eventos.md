# ADR 0020 — El stock se publica por eventos: outbox de Inventario y topic compactado

- Estado: aceptado (lab S24, 2026-12-03; decisión de Oscar Torrens durante la propuesta del change `publish-stock-levels-to-kafka`)
- Sustituye: las filas de stock de la tabla de interacciones del ADR 0017 ("Provisional: llamada HTTP … → Evento (Sección 39)") y lo que sus apartados 4, 6 y 7 dicen de la publicación de stock. El resto del ADR 0017 (precios por HTTP, gateway, servicios) sigue vigente.
- Evidencias: `docs/lab-s24-enunciado.md` (paso 8), `openspec/changes/publish-stock-levels-to-kafka/design.md`, `docs/events.md`
- Relacionados: ADR 0013 (contextos), 0014 (integración y propiedad de tablas), 0017 (servicios), 0019 (eventos de pedidos)

## Contexto

- El ADR 0017 dejó dos llamadas provisionales de Inventario a `PUT /internal/catalog/stock`: la del relay de `order_confirmation_outbox` tras confirmar un pedido y la de `StockReconciliationJob`. Las dos acoplaban la disponibilidad de los servicios y no protegían a Catálogo de valores viejos.
- El stock es de Inventario: cambia por reservas, liberaciones y ajustes, no solo por pedidos confirmados. La vista de ventas de Catálogo (ADR 0019, `product_sales_view`) no puede sustituirlo.
- Confirmar un pedido no modifica `available`: la reserva ocurre al crear el pedido (ADR 0015).
- La compactación de Kafka conserva el último registro de cada clave, no el de mayor versión. Si una captura vieja llegara al topic después de una nueva, reconstruir desde el topic compactado daría un saldo viejo aunque el consumidor filtre por versión.

## Decisión

1. Inventario publica el saldo absoluto como `StockLevelChanged` v1 (`api/events/stock-level-changed.v1.*`) en `inventory.stock-levels`: clave `productId`, seis particiones, `cleanup.policy=compact`. Cada evento lleva `available` y `stockVersion`.
2. `stockVersion` es un contador persistente por producto (`stock.stock_version`), que sube en uno con cada cambio real de `available`. Una escritura que no cambia el saldo no lo incrementa. No es `@Version` ni una marca de tiempo.
3. La captura vive en el adaptador de persistencia de Inventario (`StockRepositoryAdapter`), sin triggers: en la misma transacción en que cambia `available`, el adaptador incrementa la versión e inserta la fila en `inventory_stock_outbox`. Cubre los cuatro caminos de escritura (reserva al crear un pedido, reserva directa, liberación y ajuste). Si falla el outbox, se revierte el cambio de saldo.
4. `inventory_stock_outbox` es de Inventario (ADR 0014). No se reutiliza `outbox_event`, que es de Pedidos. Un relay propio publica con las garantías de `OutboxKafkaRelay`: bloqueo durante el envío, ACK antes de marcar, identidad estable y versiones no decrecientes por producto al publicar.
5. La migración V16 añade la versión, crea el outbox y encola un evento por cada saldo existente, incluidos los de cero, para que el topic no arranque vacío.
6. `StockReconciliationJob` se queda como red de seguridad: vuelve a encolar el saldo y la versión actuales sin incrementarla.
7. Se retira el flujo de `order_confirmation_outbox` (escritura al confirmar, relay y su configuración) sin puente. La tabla se conserva con sus datos históricos. **Enmienda (2026-12-05):** se borra en la V17, el contraer del lab S24 (en dos pasos, ADR 0018); su histórico no tenía lectores (el stock confirmado ya está en `inventory.stock-levels`).
8. catalog-service consume `inventory.stock-levels` (grupo `catalog-service-stock`) y actualiza disponibilidad y `stockVersion` en una sola operación atómica, solo si la versión recibida es mayor que la guardada. Los fallos van a `inventory.stock-levels-dlt`, con el mismo manejador de errores que los eventos de pedidos y el destino resuelto por topic de origen.
9. Se retiran `PUT /internal/catalog/stock` (la ruta se deniega), `CatalogStockClient`, `StockProjectionAdapter` y el envío HTTP. Las consultas de precios por HTTP siguen como en el ADR 0017.

Cómo se comprueba: los escenarios del change `publish-stock-levels-to-kafka` (captura atómica por camino de escritura, carga inicial, orden por producto, versión vieja ignorada, duplicado sin efecto, DLT propio, retirada del PUT y reconstrucción desde el topic compactado), `TableOwnershipTest` (dueño de `inventory_stock_outbox`) y `CatalogSecurityMatrixIT` (el PUT ya no acepta ni al rol `SERVICE`).

## Consecuencias

- (+) Inventario y Catálogo dejan de acoplarse en el tiempo: con catalog-service parado, los cambios de stock esperan en el topic y se aplican al volver.
- (+) Catálogo ya no puede quedarse con un saldo viejo: la versión ordena las escrituras y el topic compactado permite reconstruir la disponibilidad.
- (+) Desaparece la deuda de las filas 6 y 6b del mapa de contextos y la ruta interna de escritura de catalog-service.
- (−) Dos outbox y dos relays en la misma raíz: más tablas que mantener y que purgar. En este change no se purga ninguno.
- (−) La disponibilidad visible es eventualmente consistente: entre el cambio de saldo y su proyección hay al menos una pasada del relay y del consumidor.
- (−) Toda escritura del saldo tiene que pasar por `StockRepositoryAdapter`. Una escritura directa por SQL fuera del adaptador no generaría evento ni versión.
- (−) Retirar el PUT es un cambio incompatible del contrato interno de catalog-service: oasdiff lo señala y se acepta de forma explícita en el PR.

## Alternativas

- Reutilizar `outbox_event`: descartada, porque mezcla datos de Inventario en la tabla de Pedidos (ADR 0014).
- Capturar con triggers de PostgreSQL: descartada, porque esconde la regla en la base de datos y fuera del hexágono.
- Derivar la disponibilidad de los eventos de pedidos: descartada, porque no ve las reposiciones ni los ajustes.
- Mantener el PUT junto a los eventos: descartada, porque un escritor sin versión deshace la protección frente a valores viejos.
