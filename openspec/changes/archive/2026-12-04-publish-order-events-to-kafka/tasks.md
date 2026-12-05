# Tasks

## 1. Evento de dominio con líneas

- [x] 1.1 Cambiar `OrderConfirmed` para llevar `List<OrderLine> lines` en lugar de `productIds`, con `List.copyOf` en el constructor compacto, y `Order.registerPayment` pasa las líneas en lugar de mapear identificadores. Verificación: `OrderTest`, `OrderPaymentPhasesServiceTest` y `OrderEventOutboxAtomicityIT` en verde con las aserciones de firma actualizadas (mismo contenido lógico).
- [x] 1.2 Actualizar `OrderEventMapper` y `OrderEventsAdapter.append` para derivar los `productId` de `event.lines()`, produciendo el mismo `payload` interno y el mismo `order_confirmation_outbox`. Verificación: `OrderEventMapperTest` y `OrderEventsAdapterTest` en verde sin cambiar los JSON esperados.
- [x] 1.3 Confirmar que la API y las proyecciones no cambian. Verificación: `OrderApiCharacterizationIT` y los `*IT` de proyecciones de ordenación en verde sin editar sus fixtures ni respuestas.

## 2. Traducción al contrato y persistencia del mensaje

- [x] 2.1 Añadir el mapper de integración (clase final, métodos estáticos) que produce el sobre `eventId`/`type`/`version`/`occurredAt`/`orderId`/`aggregateVersion`/`payload` para los cinco tipos, con `fixedAmount` decimal y `quantity` entero; `OrderRefunded` sin mensaje. Verificación: test unitario del mapper con los cinco tipos y el caso de importe nulo.
- [x] 2.2 Extender `OrderEventsAdapter` para escribir `event_id` (UUID estable por evento) y `message` en la misma transacción, lanzando excepción si `OrderConfirmed.fixedAmount` es null para revertir. Verificación: `OrderEventsAdapterTest` con aserción de `event_id`, `message` y revertir ante importe nulo, con `@DisplayName("Importe ausente revierte la confirmación")`.
- [x] 2.3 Conservar `OrderRefunded` en el historial con `event_id` y sin `message` ni `published_at`. Verificación: `OrderEventsAdapterTest` con `@DisplayName("Reembolso no se publica pero se conserva")`.

## 3. Migración V15

- [x] 3.1 Crear `V15__order_event_publication.sql` con `event_id uuid NOT NULL DEFAULT gen_random_uuid()`, `message jsonb` y `published_at timestamptz`, y marcar las filas existentes con `published_at = now()` sin tocar `payload`. Verificación: test de migración con base aislada hasta V14, datos de pedidos con y sin eventos previos, y comprobación de columnas y marcas, con `@DisplayName("Migración marca las filas existentes como publicadas sin reenviarlas")`.
- [x] 3.2 Actualizar `SchemaIT` (versión Flyway `"15"`, edición humana) y `OrderEventMigrationIT` para las columnas nuevas. Verificación: `SchemaIT` y `OrderEventMigrationIT` en verde.

## 4. Relay Kafka y configuración del productor

- [x] 4.1 Crear `OutboxKafkaRelay` en `ordering.infrastructure.adapters.out.messaging`: reclama pendientes (mensaje no nulo y sin `published_at`) con `FOR UPDATE SKIP LOCKED`, excluye versiones posteriores con una anterior pendiente del mismo pedido, y mantiene la transacción (y el bloqueo) mientras envía con clave `orderId` y valor `JsonNode`, espera confirmación y marca `published_at` en la misma transacción; el reembolso sin mensaje no bloquea. Verificación: test unitario del ciclo transaccional (claim/envío/marcado) y de la exclusión de versiones posteriores, con `@DisplayName("Una versión posterior no adelanta a una anterior pendiente")`. Incluye un test con `@DisplayName("El reembolso no bloquea la publicación de otras versiones")`: un `OrderRefunded` sin mensaje no impide publicar una versión posterior del mismo pedido.
- [x] 4.2 En `config`, declarar el `ProducerFactory<String, JsonNode>` (serializadores y propiedades) e inyectarlo en `OutboxKafkaRelay`, que crea su `KafkaTemplate`; añadir el scheduler `@Scheduled` con `shop.order-events-relay.*`, delegando en el relay. Verificación: test unitario de configuración que inspecciona el `ProducerFactory` y la desactivación del scheduler en tests; `KafkaTemplate` queda solo en `adapters.out.messaging`.
- [x] 4.3 Confirmar que las propiedades del productor (lista exacta en `proposal.md`) están en `application.properties` (edición humana): `acks=all`, `JacksonJsonSerializer`, sin cabeceras de tipo, idempotencia. Verificación: el IT de productor valida la clave y el JSON contra el esquema con el productor real configurado.

## 5. Tests de integración

- [x] 5.1 IT «confirmar publica un registro»: consumir con un `KafkaConsumer` de prueba y comprobar clave `orderId` y JSON válido contra el esquema, con `@DisplayName("Confirmación publica un registro válido contra el esquema")`.
- [x] 5.2 IT «guardado falla no publica»: forzar excepción tras el save y comprobar que no hay registro en el topic, con `@DisplayName("Fallo al registrar el evento revierte el pedido")`.
- [x] 5.3 IT «tres eventos mismo pedido»: misma partición y en orden de versión, con `@DisplayName("Eventos del mismo pedido en la misma partición y en orden")`.
- [x] 5.4 IT «Kafka no disponible»: sin parar el `KafkaContainer` compartido, ejecutar el ciclo del relay con un productor apuntando a un bootstrap inalcanzable y comprobar que el evento queda pendiente; después, el ciclo con el productor del contexto lo publica con la misma identidad, con `@DisplayName("Broker no disponible deja el evento pendiente")`.
- [x] 5.5 IT de repetición tras fallo del marcado: reenvía conservando el mismo `event_id`, con `@DisplayName("Fallo al marcar publicado permite reenviar")`.
- [x] 5.6 Contrato del productor con eventos reales serializados contra los esquemas de `api/events/` y con los ejemplos existentes, con `@DisplayName("Eventos reales serializados validan contra los esquemas")`.
- [x] 5.7 IT de que las proyecciones siguen reconstruyendo desde `payload` sin verse afectadas por las columnas nuevas, con `@DisplayName("Las proyecciones siguen leyendo el historial sin cambios")`.

## 6. Documentación y arquitectura

- [x] 6.1 Actualizar `docs/events.md` (publicación por el relay, entrega al menos una vez, `event_id` estable, reembolsos pendientes) y las reglas de eventos/relay en `AGENTS.md`. Verificación: revisión del texto y coherencia con `docs/events.md`.
- [x] 6.2 Actualizar `workspace.dsl` con la relación de publicación de Pedidos a Kafka y regenerar diagramas. Verificación: `structurizr validate` y export.
- [x] 6.3 Verificar las reglas ArchUnit (añadidas por una persona): `KafkaTemplate` solo en `adapters.out.messaging`, domain/application sin Kafka. Verificación: `OrderingKafkaArchitectureTest` y `ArchitectureTest` en verde.

## Workflow follow-up

- La verificación `verify-quality.sh` la ejecuta el plugin al terminar cada turno; no es una tarea del apply. La persona ejecuta `--full` con los archivos protegidos ya editados.
- La persona revisa los diffs protegidos y cierra la ventana tras el apply.
- El archivo se archiva (`openspec archive`) solo después de la revisión humana del PR.
