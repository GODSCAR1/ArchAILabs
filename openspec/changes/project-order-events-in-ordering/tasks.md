# Tasks

Prerrequisitos externos (los edita una persona; ver `proposal.md` — no son tareas del agente):
`application.properties` (consumidor de los tres grupos + propiedad `shop.projections.legacy-rebuild-on-startup`),
`application-test.properties` (sin scheduler de proyecciones, grupos fijos y pasada legada desactivada), la
`@Configuration` del `DefaultErrorHandler` y el `NewTopic` `ordering.order-events-dlt`, `IntegrationTest`
(`awaitOrderProjections` → pasada del relay + esperar lag 0 de los tres grupos; retirar sembrado de checkpoints
y `projectionControl`), la regla ArchUnit (`@KafkaListener` solo en `adapters.in.messaging`) y `verify-quality.sh`
si cambia la lista de ITs. Las tareas siguientes asumen que están aplicados; si falta alguno, apply se detiene.

## 1. Mensaje del consumidor y mapper

- [x] 1.1 Añadir `OrderEventMessage` (sobre + `payload` con `customerId`, `customerName`, `placedAt`, `productName` por línea y `fixedAmount` anulables) en `ordering.infrastructure.adapters.in.messaging`, sin cabeceras de tipo. Verifica: se deserializan los ejemplos de `api/events/` en `OrderEventMessageContractTest`.
- [x] 1.2 Añadir `OrderProjectionEventMapper` (estático) que traduce los seis tipos a `OrderProjectionEvent` según la tabla de la decisión 3 y lanza `OrderProjectionRejectedException` con código saneado en `version != 1`, creación con `occurredAt != placedAt` o líneas vacías/duplicadas, y transición con `aggregateVersion < 2`. Verifica con `OrderProjectionEventMapperTest` y `@DisplayName` de los escenarios "La creación produce un snapshot completo", "El inicio de pago no cambia la vista", "El abandono de pago no cambia la vista", "La confirmación conserva el importe fijado", "La cancelación conserva el estado previo", "El reembolso conserva el estado previo" y "Versión de contrato no soportada va al topic de fallos sin reintentos".

## 2. Listeners

- [x] 2.1 Añadir `OrderSummaryProjectionListener` (`@KafkaListener`, grupo `order-summary-projector`) que mapea y llama a `ProjectOrderSummary.project`. Verifica con el IT de la Sección 36 reescrito que lo ejercita.
- [x] 2.2 Añadir `OrderDetailProjectionListener` (grupo `order-detail-projector`) que mapea y llama a `ProjectOrderDetail.project`. Verifica con el IT de reconstrucción del detalle reescrito.
- [x] 2.3 Añadir `DailySalesProjectionListener` (grupo `daily-sales-projector`) que mapea y llama a `ProjectDailySales.project`. Verifica con `DailySalesProjectionRunnerIT` reescrito.

## 3. Pasada legada

- [x] 3.1 Simplificar `OrderProjectionEnvelope` a `(orderId, version, type, payload, occurredAt)` (retirar `id` y `eligible`), sin tocar `OrderProjectionPayloadMapper` ni `OrderProjectionJson`. Verifica: compila y `OrderProjectionPayloadMapperTest` sigue en verde.
- [x] 3.2 Añadir `LegacyOrderProjectionPass` (bean en `adapters.in.projection`, existe siempre, con método público `int run()` que devuelve cuántos eventos rechazó): pagina por `id` dentro de la ejecución (variable local, sin persistir) las filas de `outbox_event` con `message IS NULL` ordenadas por `id`, las mapea con `OrderProjectionPayloadMapper` y aplica a los tres proyectores; registra en el log los rechazos (código saneado); sin `@Scheduled`, sin checkpoint y sin margen. El disparo al arrancar lo hace un `ApplicationRunner` condicional aparte controlado por `shop.projections.legacy-rebuild-on-startup`. Verifica con `LegacyOrderProjectionPassIT` y `@DisplayName("La pasada legada procesa solo los eventos fuera del topic")` y `@DisplayName("La pasada legada informa cuántos eventos rechazó")`.

## 4. Retirar la maquinaria de checkpoint

- [x] 4.1 Borrar `OrderSummaryProjectionRunner`, `OrderDetailProjectionRunner`, `DailySalesProjectionRunner`, `OrderProjectionProcessorAdapter`, `TransactionalOrderProjectionBatch`, los puertos `OrderProjectionBatch`/`OrderProjectionProcessor`, `CoordinatedOrderProjections` y `OrderProjectionControl`; retirar de `OrderReadModelConfiguration` y `DailySalesProjectionConfiguration` sus beans y dejar solo el ensamblado de los proyectores y sus consultas. Verifica: compila y ninguna clase de `src/main` referencia `projection_checkpoint` ni `projection_failure` (las tablas no se tocan).
- [x] 4.2 Verificar que no queda ningún lector del margen de antigüedad ni del checkpoint en `src/main`. Verifica: `grep` de `projection_checkpoint`/`projection_failure`/`interval '2 seconds'` vacío en `src/main`.

## 5. Reescribir los ITs de la Sección 36

Los ITs conservan `@DisplayName` y aserciones; solo cambia el estímulo (producir al topic y esperar lag 0 de los grupos) y la espera.

- [x] 5.1 Reescribir `OrderProjectionRunnerIT`: conservar y re-estimular `should_replay_imported_snapshot_when_history_started_before_version_twelve`, `should_finish_partial_mongo_steps_when_storage_failure_interrupts_history_update`, `should_replay_all_supported_types_when_history_contains_snapshots_and_transitions` y `should_repeat_mongo_write_when_postgres_progress_rolls_back`; reescribir `should_skip_corrupt_payload_when_next_event_is_valid` como DLT (`@DisplayName("Payload corrupto no bloquea el siguiente evento")`), `should_skip_locked_progress_when_other_projection_can_advance` como grupos independientes (`@DisplayName("Consumidores concurrentes no comparten un progreso")`), `should_keep_progress_when_mongo_is_unavailable` como `@DisplayName("Mongo caído no manda eventos al topic de fallos y al volver se proyectan")` (sin ir al DLT) y `should_rollback_progress_when_failure_record_cannot_be_stored` como `@DisplayName("Si el topic de fallos no acepta el mensaje, el offset no avanza y se reprocesa")`; retirar solo `should_register_sanitized_failure_when_payload_metadata_disagrees_with_envelope` (invariante específica del outbox) y `should_stop_at_first_recent_event_when_later_id_is_already_eligible` (margen). Verifica: la clase pasa con los escenarios conservados.
- [x] 5.2 Reescribir `OrderProjectionRecoveryIT.should_recover_all_commands_when_projection_is_reenabled` (parar el contenedor del listener en lugar de `projectionControl.setEnabled(false)`). Verifica con `@DisplayName("Cinco comandos durante una parada se recuperan")`.
- [x] 5.3 Reescribir `OrderProjectionRebuildIT`: `should_rebuild_new_destination_when_original_remains_available` (grupo nuevo + colección nueva) y `should_rebuild_detail_when_only_its_destination_and_checkpoint_are_reset` (vaciar + reiniciar grupo a `earliest` + pasada legada); conservar `should_rebuild_same_models_when_history_rows_are_marked_published` como caso de pasada legada. Verifica con los `@DisplayName("Reconstrucción de resúmenes en un destino v2")` y `@DisplayName("Reconstrucción del detalle tras vaciado y reinicio")`.
- [x] 5.4 Reescribir `DailySalesProjectionRunnerIT`: conservar y re-estimular `should_project_confirmation_when_runner_is_enabled`, `should_not_advance_progress_when_projection_is_paused`, `should_count_each_sale_once_when_two_consumers_are_coordinated`, `should_repair_partial_write_when_confirmation_is_retried` y `should_keep_one_sale_when_progress_rolls_back_and_confirmation_is_repeated`; reescribir `should_register_one_failure_when_confirmation_has_no_amount` y `should_reject_invalid_amounts_when_confirmation_is_consumed` como DLT; reescribir `should_keep_other_projection_progress_when_daily_sales_advances` como grupos independientes; reescribir `should_not_advance_progress_when_failure_record_cannot_be_stored` como `@DisplayName("Si el topic de fallos no acepta el mensaje, el offset no avanza y se reprocesa")` y `should_not_classify_storage_failure_as_invalid_event_when_mongo_is_unavailable` como `@DisplayName("Mongo caído no manda eventos al topic de fallos y al volver se proyectan")` (sin ir al DLT). Verifica: la clase pasa con los escenarios conservados.
- [x] 5.5 Reescribir `DailySalesRebuildIT.should_rebuild_same_totals_and_failures_when_projection_is_replayed_from_history` (topic + pasada legada). Verifica con `@DisplayName("Pausa y reconstrucción conservan el resultado")`.
- [x] 5.6 Aislar los tests del topic compartido (el `KafkaContainer` se reutiliza y el topic no se vacía entre tests): usar `orderId`/`productId` únicos por test (resumen y detalle ya están aislados por `orderId`) y, para ventas diarias, una fecha `occurredAt` única por test, de modo que los totales por día no se contaminen con confirmaciones de otros tests del mismo día. Verifica: los ITs pasan en suite completa, sin interferencia entre tests.

## 6. ITs nuevos de fuentes disjuntas, DLT y reconstrucción manual

- [x] 6.1 Añadir el IT de fuentes disjuntas: un pedido con un evento `message IS NULL` (legado) y otro publicado en el topic; ejecutar la pasada legada y consumir; las tres vistas convergen sin duplicar. Verifica con `@DisplayName("Un pedido con eventos en ambas fuentes converge sin duplicar")` (resumen/detalle) y `@DisplayName("Un pedido con eventos en ambas fuentes no duplica sus ventas")` (ventas diarias).
- [x] 6.2 Añadir el IT de DLT (Testcontainers Kafka): mensaje no deserializable → `ordering.order-events-dlt` y el siguiente se proyecta; `version: 99` → DLT sin reintentos; confirmación sin importe (ventas diarias) → DLT sin reintentos. Verifica con `@DisplayName("Payload corrupto no bloquea el siguiente evento")`, `@DisplayName("Versión de contrato no soportada va al topic de fallos sin reintentos")`, `@DisplayName("Confirmación histórica sin importe registra incidencia")` e `@DisplayName("Importe inválido no altera ventas")`.
- [x] 6.3 Añadir el IT de reconstrucción manual: vaciar `order_details`, reiniciar el grupo `order-detail-projector` a `earliest` y la pasada legada, y reprocesar sin vaciar. Verifica con `@DisplayName("Reconstrucción del detalle tras vaciado y reinicio")` y `@DisplayName("Reprocesar el topic sin vaciar no cambia la vista")`.

## 7. Documentación

- [x] 7.1 Añadir a la sección "Eventos de Pedidos y relay Kafka" del `AGENTS.md` de la raíz la regla: `@KafkaListener` solo en `ordering.infrastructure.adapters.in.messaging`, los tres grupos de proyección, la idempotencia y la pasada legada sin estado. Verifica con la lectura del diff y `bash ./verify-quality.sh --fast`.

## Workflow follow-up

- Tras la revisión del PR, una persona actualiza `verify-quality.sh` si cambió la lista de ITs de CQRS, y documenta el procedimiento de reconstrucción manual en `docs/lab-s24.md`.
- En un change posterior (contraer), una persona añade la migración que retira `projection_checkpoint` y `projection_failure` y actualiza `SchemaIT` y `db/checks/daily_sales_checkpoint.sql`.
