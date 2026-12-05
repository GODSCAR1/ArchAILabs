# Proposal

## Why

ordering-service publica los eventos de Pedidos en `ordering.order-events` (changes previos `define-order-events-contract` y `publish-order-events-to-kafka`), pero catalog-service aún no los consume: la disponibilidad llega por el relay HTTP provisional y no existe una vista de ventas. catalog-service necesita consumir esos eventos para mantener un modelo de lectura de ventas y reservas por producto y responder "más vendidos" sin tocar las tablas de pedidos ni llamar a ordering.

## What Changes

- Puerto de entrada `ProjectOrderEvent` con un comando propio del núcleo, y puerto de salida `ProductSalesView` con operaciones de negocio (`recordSale`, `revertSale`, y las de reserva), todo dentro de catalog-service.
- `OrderEventsListener` (consumidor Kafka, grupo `catalog-service`) en `catalog.infrastructure.adapters.in.messaging`: deserializa a su propia clase `OrderEventMessage`, que no mapea `customerId` ni `customerName` (ADR 0019), traduce y llama al puerto. Ignora los tipos que no conoce, incluidos los de pago.
- Una vista `product_sales_view` en MongoDB, un documento por producto con clave `productId` (no `sku`), con `unitsSold`, `reserved`, `lastOrderAt` y `appliedEvents`. `OrderPlaced` reserva; `OrderConfirmed` vende; `OrderCancelled` libera o revierte según su `fromStatus`.
- `GET /api/products/best-sellers`, que lee solo de la vista.
- Manejo de errores con `ErrorHandlingDeserializer`, `DefaultErrorHandler` con dos reintentos y `DeadLetterPublishingRecoverer`; el topic `ordering.order-events-dlt` se declara como `NewTopic` aquí. Los fallos permanentes (JSON inválido, `version` distinta de 1, `fromStatus` no soportado) no se reintentan.
- Idempotencia: la creación del documento y la comprobación de `appliedEvents` con su efecto, atómicas por producto; un evento duplicado o concurrente no duplica su efecto.
- Tests con Testcontainers (Kafka + MongoDB): contrato del consumidor (campos de más y tipo desconocido), las tablas de los pasos 5 y 6, y PIT sobre el adaptador de la vista (el mutante que quita la condición de `appliedEvents` debe morir).
- Reglas ArchUnit: `@KafkaListener` solo en `adapters.in.messaging` y núcleo sin Kafka.

## Capabilities

### New Capabilities

- `product-sales-view`: proyección idempotente de ventas y reservas por producto a partir de los eventos de Pedidos, y consulta de más vendidos leída únicamente desde esa vista.

### Modified Capabilities

Ninguna. `catalog-service-integration`, `catalog-read-store`, `product-search`, `product-detail` y `product-editing` conservan su comportamiento. El contrato de eventos (`order-events-contract`) y la publicación (`order-event-publication`) pertenecen a changes previos y no se modifican.

## Non-goals

- No tocar `PUT /internal/catalog/stock` ni el relay HTTP de ordering: se retiran en otro change.
- No publicar, serializar ni producir eventos en ordering-service (ya cubierto por `publish-order-events-to-kafka`).
- No migrar las proyecciones de ordering a Kafka, ni reembolsos (`OrderRefunded`), ni replay histórico completo.
- No tocar la caché, la ficha, el buscador ni la edición de productos.
- No añadir índices nuevos ni un validador `$jsonSchema` para la vista (una fila por producto; se documenta la excepción del array `appliedEvents`).
- No modificar `docs/events.md` ni `docs/architecture/workspace.dsl` en este change (archivos de la raíz fuera de catalog-service).

## Impact

Solo catalog-service (raíz del módulo): dominio y aplicación, adaptador de entrada de mensajería, adaptador de salida Mongo, ensamblado en `config`, tests y documentación (`catalog-service/AGENTS.md`). La API HTTP existente no cambia; el endpoint nuevo es aditivo.

Dependencia previa: `define-order-events-contract` (contrato y ejemplos en `api/events/`) y `publish-order-events-to-kafka` (productor). Kafka y los contenedores ya existen en la base común.

### Intervenciones humanas en archivos protegidos

Son prerrequisitos externos a las tareas del agente, no autorizaciones para editarlos. Rutas relativas a la raíz del repositorio:

| Archivo | Cambio exacto solicitado a la persona |
|---|---|
| `catalog-service/pom.xml` | Añadir las dependencias `org.springframework.boot:spring-boot-starter-kafka` y, en ámbito test, `org.testcontainers:testcontainers-kafka`. Añadir al plugin `pitest-maven` (reutilizando `pitest.version`/`pitest-junit5.version`) una ejecución `pit-sales-view` con `targetClasses` `com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo.ProductSalesViewMongoAdapter`, `targetTests` `com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo.ProductSalesView*`, `fullMutationMatrix`, mutadores `STRONGER`, `reportsDirectory` propio y sin umbral hasta la primera medida. Los tests que matan mutantes del adaptador (unitario, IT de duplicado e IT de concurrencia) viven en ese paquete y su nombre empieza por `ProductSalesView`. Sin `spring-kafka-test` ni `json-schema-validator`. |
| `catalog-service/src/main/resources/application.properties` | Añadir las propiedades de consumidor: `spring.kafka.bootstrap-servers=${SPRING_KAFKA_BOOTSTRAP_SERVERS:localhost:9092}`, `spring.kafka.consumer.group-id=catalog-service`, `spring.kafka.consumer.auto-offset-reset=earliest`, `spring.kafka.consumer.key-deserializer=org.apache.kafka.common.serialization.StringDeserializer`, `spring.kafka.consumer.value-deserializer=org.springframework.kafka.support.serializer.ErrorHandlingDeserializer`, `spring.kafka.consumer.properties.spring.deserializer.value.delegate.class=org.springframework.kafka.support.serializer.JacksonJsonDeserializer` (Jackson 3, no `JsonDeserializer`), `spring.kafka.consumer.properties.spring.json.value.default.type=com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging.OrderEventMessage`, `spring.kafka.consumer.properties.spring.json.use.type.headers=false` y `spring.kafka.consumer.properties.spring.json.trusted.packages=com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging`. Sin `spring.json.type.mapping`. |
| `catalog-service/src/test/resources/application-test.properties` | Ninguno: los IT fijan el `group-id` único dinámicamente (para no reutilizar offsets entre pruebas) y el `@ServiceConnection` aporta `bootstrap-servers`. |
| `catalog-service/src/test/java/com/codeja/master_acdc/TestcontainersConfiguration.java` | Añadir un `KafkaContainer` `apache/kafka:4.2.1` con `@ServiceConnection` y `withReuse(true)`, dentro del bloqueo de suites existente. |
| `catalog-service/src/test/java/com/codeja/master_acdc/arch/CatalogKafkaArchitectureTest.java` (nuevo) | Añadir reglas: `@KafkaListener` solo en clases de `com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging..`; y `catalog.domain..` / `catalog.application..` sin dependencias de `org.apache.kafka..` ni `org.springframework.kafka..`. Mantener las reglas existentes sin excepciones ni cambios de línea base. |
| `catalog-service/src/test/java/com/codeja/master_acdc/CatalogSecurityMatrixIT.java` | Añadir la fila `BEST_SELLERS("GET /api/products/best-sellers", 200, 200, 200, 200, 200, 200)` (pública como `SEARCH`/`PRODUCT`) y su `case` de petición `get("/api/products/best-sellers")`. |
| `compose.yaml` | En el servicio `catalog-service`: añadir `SPRING_KAFKA_BOOTSTRAP_SERVERS: kafka:19092` al entorno y `kafka: { condition: service_healthy }` a `depends_on`. Nada más. |

Estado (lo que la persona ya aplicó): `pom.xml`, `application.properties`, `TestcontainersConfiguration` (`KafkaContainer`), `CatalogKafkaArchitectureTest` y `compose.yaml` ya están aplicados. Queda pendiente solo `CatalogSecurityMatrixIT`: la persona añade la fila `BEST_SELLERS` al empezar el apply (sigue siendo prerrequisito, no tarea del agente).

No se necesitan modificaciones de `IntegrationTest`, `IntegrationTestBeans`, ADR, mapa de contextos, `CatalogSchemaValidator`, `CatalogIndexInitializer` ni `CatalogMongoStructureIT`. Si aparece otra necesidad, apply debe detenerse y pedir decisión.
