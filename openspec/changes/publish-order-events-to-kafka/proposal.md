# Proposal

## Why

El contrato y el topic de Pedidos ya existen, pero ningún evento real sale del historial hacia Kafka. El paso 3 del lab S24 necesita publicación recuperable y comprobable, conservando mientras tanto las proyecciones del ADR 0018 y la entrega HTTP de stock.

## What Changes

- Añadir V15 para ampliar `outbox_event` con `event_id uuid not null`, `message jsonb` y `published_at`. Marcar todas las filas anteriores, incluidas las importadas por V13, como publicadas sin enviarlas; conservar filas y `payload`.
- Sustituir `OrderConfirmed.productIds` por `List<OrderLine> lines`, copiadas por el agregado. Es un cambio de firma Java interno: los dos consumidores actuales derivan los identificadores de esas líneas y mantienen exactamente sus salidas anteriores.
- Traducir en `OrderEventsAdapter`, mediante un mapper de infraestructura, los cinco eventos al contrato existente. Generar una identidad de integración una sola vez al persistir y guardar el mensaje completo en la transacción del pedido.
- Aplicar la decisión humana: el importe procede del evento, garantizado por `settle()`; si llega null a la traducción, lanzar una excepción y revertir la transacción. No consultar tablas ni servicios para completar eventos.
- Conservar `OrderRefunded` en el historial, con identidad y sin mensaje ni marca de publicación para las filas nuevas; su publicación queda para el paso 10.
- Añadir `OutboxKafkaRelay` en `ordering.infrastructure.adapters.out.messaging`: pendientes publicables, `SKIP LOCKED`, exclusión de versiones posteriores del mismo pedido mientras exista una anterior pendiente, clave `orderId`, espera de confirmación y marcado posterior.
- Configurar entrega al menos una vez, `acks=all`, `JacksonJsonSerializer` y ausencia de cabeceras de tipo. Conservar la identidad en todos los reintentos.
- Cubrir los cuatro IT del paso 3, el contrato del productor con eventos reales serializados, migración, concurrencia y repetición tras fallo del marcado.
- Actualizar las reglas del productor/relay en `AGENTS.md`, `docs/events.md` y el mapa C4; solicitar a una persona las reglas ArchUnit y la configuración protegida.

## Capabilities

### New Capabilities

- `order-event-publication`: publicación durable de eventos de Pedidos, orden por pedido, recuperación y compatibilidad con los lectores y efectos existentes.

### Modified Capabilities

Ninguna. `order-event-history`, `order-payment` y `order-read-models` conservan su comportamiento. `order-events-contract` está definido en el change previo todavía sin archivar: se reutiliza, sin duplicarlo ni modificar sus esquemas.

## Non-goals

Consumidores, DLT, migración de las proyecciones a Kafka, replay histórico completo, publicación de reembolsos, retirada del relay HTTP, cambios en `catalog-service`, nuevos endpoints y redefinición de precios, reservas o transiciones de negocio. No se modifican contratos de `api/events/`.

## Impact

Solo ordering-service (raíz): evento/agregado, adaptadores de eventos y mensajería, ensamblado y planificación, migración y checks SQL, tests y documentación. La API HTTP y los formatos históricos permanecen iguales; las caracterizaciones y los tests de las proyecciones deben pasar sin cambios.

Dependencia previa: `define-order-events-contract`, ya implementado. Kafka, el validador de esquemas y el contenedor compartido ya están disponibles.

### Intervenciones humanas en archivos protegidos

Son prerrequisitos externos a las tareas del agente, no autorizaciones para editarlos. Rutas relativas a la raíz:

| Archivo | Cambio exacto solicitado a la persona |
|---|---|
| `pom.xml` | Ninguno: ya incluye `spring-boot-starter-kafka`, `testcontainers-kafka`, `json-schema-validator` y Awaitility. No añadir dependencias. |
| `src/main/resources/application.properties` | Añadir `spring.kafka.producer.acks=all`, `spring.kafka.producer.key-serializer=org.apache.kafka.common.serialization.StringSerializer`, `spring.kafka.producer.value-serializer=org.springframework.kafka.support.serializer.JacksonJsonSerializer`, `spring.kafka.producer.properties[spring.json.add.type.headers]=false`, `spring.kafka.producer.properties[enable.idempotence]=true`, `spring.kafka.producer.properties[max.in.flight.requests.per.connection]=1`, `spring.kafka.producer.properties[delivery.timeout.ms]=5000`, `spring.kafka.producer.properties[request.timeout.ms]=2000` y `spring.kafka.producer.properties[max.block.ms]=5000`. Son propiedades del productor, no del consumidor ni del relay HTTP. |
| `src/test/resources/application-test.properties` | Añadir `shop.order-events-relay.initial-delay=PT1H` y `shop.order-events-relay.poll-delay=PT1H`; los IT invocarán el mismo ciclo transaccional explícitamente, sin scheduler concurrente ni contextos propios. Se trata como configuración reservada a la persona. |
| `src/test/java/com/codeja/master_acdc/TestcontainersConfiguration.java` | Ninguno: reutilizar el `KafkaContainer` `apache/kafka:4.2.1`, su `@ServiceConnection` y el bloqueo entre suites existentes. |
| `src/test/java/com/codeja/master_acdc/architecture/OrderingKafkaArchitectureTest.java` (nuevo) | Añadir reglas: dependencias de `KafkaTemplate` solo en `..infrastructure.adapters.out.messaging..`; domain/application sin `org.apache.kafka..` ni `org.springframework.kafka..`. Mantener las reglas existentes sin excepciones ni modificación de líneas base. El ensamblado recibe `ProducerFactory`, no `KafkaTemplate`. |
| `src/test/java/com/codeja/master_acdc/SchemaIT.java` | Cambiar únicamente la versión esperada de Flyway de `"14"` a `"15"`, conservando todas las aserciones de migración y validación JPA. Es un guardián adicional detectado en la exploración. |

No se necesitan modificaciones de `IntegrationTest`, `IntegrationTestBeans`, ADR, mapa de contextos, verificadores ni archivos protegidos de otros servicios. Si aparece otra necesidad, apply debe detenerse y pedir decisión.
