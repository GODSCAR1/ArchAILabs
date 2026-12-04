# Tasks

Prerrequisitos (no son tareas del agente):

- **Orden de despliegue**: desplegar catalog-service antes que ordering-service (decisión 3 de la propuesta). Si se despliega ordering primero, el consumidor descartaría `OrderRefunded` por tipo desconocido y confirmaría el offset.
- No hay tareas de zona protegida (PERSONA): no se añaden dependencias a `pom.xml`, no hay migración Flyway (por tanto `SchemaIT` no cambia), no se tocan guardianes de test ni configuración de seguridad. Las filas de reembolso con `message` nulo se dejan huérfanas por decisión de la persona.

## 1. ordering: evento de dominio con líneas

- [x] 1.1 Añadir `List<OrderLine> lines` como segunda componente del record `OrderRefunded` con constructor compacto `lines = List.copyOf(lines)`, y que `Order.refund()` lo rellene con `this.lines`. Verifica con `OrderTest` (`should_refund_preserving_order_data_when_status_is_refundable`, actualizando `new OrderRefunded(order.id(), order.lines(), 8, NOW, status)`) y `RefundOrderServiceTest` (actualizando `new OrderRefunded(id, order.lines(), 2, NOW, status)`).

## 2. ordering: contrato `OrderRefunded`

- [x] 2.1 Añadir `api/events/order-refunded.v1.schema.json` (type const `OrderRefunded`, `toStatus` const `REFUNDED`, `payload.required` `["fromStatus","toStatus","lines"]`, `aggregateVersion` mínimo 2, líneas con `productId`/`quantity`, sin `fixedAmount`) y `order-refunded.v1.example.json`. Verifica con `OrderEventsContractTest.should_validate_all_examples_without_infrastructure_when_running_producer_check`.
- [x] 2.2 Actualizar `OrderEventsContractTest`: añadir `OrderRefunded` a `CONTRACTS` y a `realEvents()`; cambiar el `@DisplayName` a `"Los seis tipos tienen contrato y ejemplo"` y su aserción a los seis tipos; incluir `OrderRefunded` en `should_admit_every_known_origin_when_validating_each_transition` y en `should_reject_transition_when_origin_destination_or_version_is_incompatible` (destino distinto de REFUNDED y `aggregateVersion` 0/1/1.5). Verifica con `OrderEventsContractTest`.

## 3. ordering: traducción de integración

- [x] 3.1 Añadir el caso `OrderRefunded` y el método `refunded(...)` en `OrderIntegrationEventMapper` (sobre con `header(...)` y `transitionPayload(fromStatus, REFUNDED, lines)`; lanza `IllegalArgumentException` si `lines` está vacío). Actualizar `OrderIntegrationEventMapperTest`: sustituir `should_return_no_message_when_event_is_a_refund` por un test que verifique el sobre con `type` `OrderRefunded`, `toStatus` `REFUNDED` y líneas (constructor con líneas) y añadir el escenario `@DisplayName("Reembolso sin líneas revierte la transacción")` que verifique el rechazo de un `OrderRefunded` con líneas vacías. Verifica con `OrderIntegrationEventMapperTest` y `OrderEventsContractTest.should_validate_every_real_event_when_serialized_by_the_producer`.
- [x] 3.2 Actualizar `OrderEventsAdapterTest`: el reembolso ahora persiste `message` no nulo (sustituir `should_keep_refund_without_message_when_refund_is_published`; constructor con líneas). Verifica con `OrderEventsAdapterTest`.

## 4. ordering: IT de publicación y documentación de contrato

- [x] 4.1 Rehacer `OrderEventsKafkaPublicationIT.should_publish_later_version_when_refund_has_no_message` (hoy `@DisplayName("El reembolso no bloquea la publicación de otras versiones")`): ahora el reembolso tiene `message` y se publica en orden; verificar que el topic recibe `OrderRefunded` en la versión correcta y valida contra su esquema. Verifica con `OrderEventsKafkaPublicationIT` y el escenario `@DisplayName("Reembolso publica un registro válido contra el esquema")`.
- [x] 4.2 Actualizar `OrderEventsContractDocumentationTest`: que `docs/events.md` liste `order-refunded.v1.schema.json` y `order-refunded.v1.example.json` y que la sección "Pendientes" conserve el reembolso reescrito (message nulo / no está en el topic). Verifica con `OrderEventsContractDocumentationTest`.

## 5. catalog: consumidor mapea el reembolso

- [x] 5.1 Añadir `case "OrderRefunded" -> Optional.of(command(message, SalesAction.REVERT))` en `OrderEventMessageMapper`. Actualizar `OrderEventMessageMapperTest`: sustituir el tipo `OrderRefunded` usado en `should_ignore_when_event_type_is_unknown` por un tipo realmente desconocido y añadir el escenario `@DisplayName("El reembolso revierte la venta")`. Verifica con `OrderEventMessageMapperTest`.
- [x] 5.2 Copiar `order-refunded.v1.example.json` a `catalog-service/src/test/resources/events/`, añadir `order-refunded` a `EXAMPLES` de `OrderEventMessageContractTest` y cambiar el tipo desconocido de `should_ignore_unknown_type_when_event_is_not_projected` a uno no proyectado. Verifica con `OrderEventMessageContractTest`.

## 6. catalog: ranking sin unidades negativas

- [x] 6.1 Añadir el filtro `unitsSold >= 0` a `BestSellersMongoAdapter.findTop` para no devolver solo productos con saldo negativo. Verifica con el test del adaptador: escenario `@DisplayName("Un producto con unidades negativas no aparece en el ranking")` y un caso con `unitsSold = 0` que sí aparece (Testcontainers MongoDB).

## 7. catalog: idempotencia del reembolso

- [x] 7.1 Añadir a `ProductSalesViewIdempotencyIT` (paquete `adapters.out.mongo`, para que `pit-sales-view` lo recoja) el escenario `@DisplayName("El mismo reembolso dos veces aplica una sola vez")`: el mismo evento de reembolso entregado dos veces decrementa `unitsSold` una sola vez y registra el `eventId` una vez. Verifica con `ProductSalesViewIdempotencyIT` y la ejecución PIT `pit-sales-view` (el mutante que elimina `appliedEvents: { $ne: eventId }` muere).

## 8. Documentación

- [x] 8.1 Actualizar `docs/events.md`: añadir `OrderRefunded` a la tabla de tipos y a "Tipos y archivos" (`order-refunded.v1.schema.json` / `order-refunded.v1.example.json`), actualizar "Publicación" (los reembolsos ya no se conservan sin `message`; las filas históricas con `message` nulo se dejan sin publicar) y reescribir en "Pendientes antes de migrar las proyecciones" la línea de reembolsos como "los reembolsos anteriores a este change tienen message nulo y no están en el topic: un replay desde Kafka no los ve". Verifica con `OrderEventsContractDocumentationTest` y la lectura del diff.

## Workflow follow-up

- Una persona sincroniza las deltas a `openspec/specs/` y archiva el change tras revisar el PR.
