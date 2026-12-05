# Design

## Context

Ver `proposal.md` para la motivación y `specs/product-sales-view/spec.md` para el contrato de comportamiento.

Evidencias revisadas en catalog-service:

- El patrón de proyección actual es `ProjectCatalogStockUseCase` (puerto de entrada en `application/port`) → `ProjectCatalogStockService` → `ProjectStock` (puerto de salida en `domain/port`) → `CatalogStockMongoAdapter`. Se reutiliza como molde, con las diferencias del consumidor Kafka.
- `CatalogSecurityConfiguration` abre `GET /api/products/**` como público (`permitAll`), así que `GET /api/products/best-sellers` queda público sin tocar seguridad; la matriz la actualiza una persona.
- `ProductController` (`GET /api/products`), `ProductDetailController` (`GET /api/products/{product}`) y `CatalogInternalController` muestran el patrón de controllers: `ProductDetailController` mapea `{product}` como `String` sku, por lo que la ruta literal `/api/products/best-sellers` debe declararse en un controller con mayor especificidad que `{product}`.
- Los ids de producto son `UUID` (`CatalogProduct.id`), con `spring.mongodb.representation.uuid=standard`; la clave de la vista debe ser `productId`, no `sku`.
- `TestcontainersConfiguration` ya gestiona Mongo, Redis y WireMock con `withReuse(true)` y el bloqueo de suites; el `KafkaContainer` `apache/kafka:4.2.1` ya lo añadió una persona.
- El `pom.xml` de catalog-service ya incluye `spring-boot-starter-kafka`, `testcontainers-kafka` y la ejecución PIT `pit-sales-view` (añadidos por una persona).
- `CatalogSchemaValidator` valida solo `catalog_products`; `CatalogIndexInitializer` declara solo `sku_unique` y `category_price`, y `CatalogMongoStructureIT` los comprueba en una base aislada. La vista nueva no entra ahí.

## Goals / Non-Goals

**Goals:** consumir los eventos de Pedidos como adaptador de entrada, traducirlos a un comando del núcleo, proyectar ventas y reservas por producto de forma idempotente y atómica, servir más vendidos desde la vista, y manejar errores con DLT sin bloquear la partición.

**Non-Goals:** publicar o serializar eventos (ordering), migrar proyecciones de ordering, reembolsos, replay histórico completo, tocar `PUT /internal/catalog/stock`, índices/validador nuevos para la vista, y cualquier archivo de la raíz fuera de catalog-service (salvo `compose.yaml`, que edita una persona).

## Decisions

### 1. Capas: comando del núcleo, puerto de entrada y puerto de salida

- Puerto de entrada `ProjectOrderEvent` en `application/port` con un único método `void project(ProjectOrderEventCommand command)`.
- Comando del núcleo `ProjectOrderEventCommand` (record, en `domain/model`) con `SalesAction action`, `UUID eventId`, `Instant occurredAt` y `List<Line> lines`, donde `Line(UUID productId, int quantity)` valida producto no nulo y cantidad positiva. `SalesAction` es un enum `{RESERVE, SELL, RELEASE, REVERT}`: los cuatro efectos posibles sobre la vista. Se usa un record con enum (y `switch` como expresión en el servicio) en lugar de una interfaz sellada con cuatro records idénticos: menos código y exhaustividad garantizada por el enum.
- Puerto de salida `ProductSalesView` en `domain/port` con operaciones de negocio: `recordReservation(productId, quantity, eventId, occurredAt)`, `recordSale(...)`, `releaseReservation(...)` y `revertSale(...)`. `recordSale` y `revertSale` son los dos nombres pedidos; `recordReservation`/`releaseReservation` cubren el modelo de reserva confirmado por la persona.
- La traducción del contrato (tipo y `fromStatus` → `SalesAction`) vive en el adaptador de entrada (mapper), no en el núcleo: el núcleo recibe un comando ya clasificado y no conoce el contrato. Alternativa descartada: pasar `fromStatus` al núcleo y decidir allí; acopla el dominio al vocabulario del contrato.

### 2. El mensaje de consumidor no mapea datos personales

`OrderEventMessage` (record package-private en `adapters.in.messaging`) es el sobre de integración deserializado: `eventId`, `type` (String), `version` (int), `occurredAt`, `orderId`, `aggregateVersion` y `payload`. El `payload` anidado tiene `fromStatus` y `toStatus` (String, anulables) y `lines` (`List<Line>` con `productId` y `quantity`). No declara `customerId` ni `customerName`; Jackson ignora por defecto los campos desconocidos (`customerId`, `customerName`, `productName`, `fixedAmount`, `placedAt`), cumpliendo ADR 0019.

`type` es `String` (no enum) para que un tipo futuro desconocido no rompa la deserialización y se ignore. Alternativa descartada: enum de `type`; un tipo nuevo (`OrderRefunded`, paso 10) haría fallar la deserialización.

Visibilidad: `OrderEventMessage` es package-private (DTO); el método del listener es package-private e invocado por reflexión. Si Jackson no puede instanciar el record package-private, se hace público con la justificación de que `config` lo referencia en `spring.json.value.default.type`.

### 3. Listener y traducción

`OrderEventsListener` (`adapters.in.messaging`, `@KafkaListener(topics = "ordering.order-events")`, grupo por `spring.kafka.consumer.group-id`) recibe `OrderEventMessage`, delega en `OrderEventMessageMapper.toCommand` (clase final, métodos estáticos, sin estado) y llama a `ProjectOrderEvent.project`. La lógica del mapper:

| `type` | `fromStatus` | Resultado |
|---|---|---|
| `OrderPlaced` | — | `RESERVE` con las líneas (solo `productId`/`quantity`) |
| `OrderConfirmed` | — | `SELL` con las líneas |
| `OrderCancelled` | `PENDING` / `PAYING` | `RELEASE` |
| `OrderCancelled` | `PAID` | `REVERT` |
| `OrderCancelled` | otro | `OrderEventRejectedException` (no reintentable) |
| `OrderPaymentStarted` / `OrderPaymentAbandoned` | — | `Optional.empty()` (ignorar) |
| desconocido | — | `Optional.empty()` (ignorar) |

El mapper comprueba `version == 1` antes de traducir; si no, lanza `OrderEventRejectedException`. Alternativa descartada: validar en el listener; el mapper deja la traducción testeable sin Kafka.

### 4. Proyección idempotente en dos pasos, con fecha determinista

`ProductSalesViewMongoAdapter` (`adapters.out.mongo`, implementa `ProductSalesView`) aplica cada línea en dos operaciones, para no combinar `upsert` con la condición de idempotencia (un duplicado con `upsert: true` intentaría insertar otro documento con el mismo `_id` y lanzaría `E11000`, que acabaría reintentado y en el DLT):

1. **Creación**: `filter { _id: productId }` con `upsert: true` y `$setOnInsert: { unitsSold: 0, reserved: 0, appliedEvents: [], lastOrderAt: occurredAt }`. Solo inserta si el documento no existe. Si dos hilos crean a la vez, uno recibe `E11000` (clave duplicada) y lo trata como "ya existe".
2. **Efecto**: `filter { _id: productId, appliedEvents: { $ne: eventId } }` con `$inc: { ... }`, `$max: { lastOrderAt: occurredAt }`, `$addToSet: { appliedEvents: eventId }`, SIN `upsert`. Si `eventId` ya está en `appliedEvents`, el filtro no coincide y no aplica nada.

Los deltas `$inc` por operación:

| Operación | `unitsSold` | `reserved` |
|---|---|---|
| `recordReservation` | — | `+quantity` |
| `recordSale` | `+quantity` | `−quantity` |
| `releaseReservation` | — | `−quantity` |
| `revertSale` | `−quantity` | — |

`lastOrderAt` usa `$max` (no `$set`) para que la vista reconstruida sea idéntica: los pedidos distintos van en particiones distintas y, al reprocesar el topic desde el principio (paso 7), el orden de llegada cambia; con `$max` la fecha resultante es la más reciente entre los eventos aplicados, independiente del orden de procesamiento. `unitsSold`/`reserved` son `long` (los agregados pueden superar `int`), `quantity` es `int`. El contrato garantiza que un evento no repite producto en sus líneas, así que la deduplicación por `(productId, eventId)` es correcta.

### 5. El array `appliedEvents` crece sin cota y no se recorta

`appliedEvents` acumula un `eventId` por evento aplicado a ese producto: crece con el histórico de pedidos. No se recorta (ni con `$slice` ni con TTL), porque al reprocesar el topic entero (reconstrucción del paso 7) un `eventId` antiguo que ya no estuviera en el array se volvería a aplicar y rompería la idempotencia. Es una limitación aceptada del laboratorio y la excepción deliberada a la regla de arrays acotados: es un registro de deduplicación exigido por la idempotencia, no un snapshot de datos. Se marca con `shortcut: appliedEvents sin cota ni recorte, revisar si la vista acumula demasiados eventos por producto (candidato en producción: dedup en colección separada con índice único (productId, eventId) y compactación acordada)`. No se añade validador `$jsonSchema` ni índice nuevo: la vista es interna, escrita solo por el adaptador, con una fila por producto.

### 6. Manejo de errores con DLT

- `ErrorHandlingDeserializer` como deserializador de valor, con delegate `JacksonJsonDeserializer` (Jackson 3, por propiedades de `application.properties`). JSON inválido → `DeserializationException` → no reintentable por defecto.
- Bean `DefaultErrorHandler` con `DeadLetterPublishingRecoverer` y `FixedBackOff(0, 2)` (1 intento + 2 reintentos: el segundo argumento de `FixedBackOff` cuenta reintentos, no entregas). `addNotRetryableExceptions(OrderEventRejectedException.class)`; `DeserializationException` ya es no reintentable. El `KafkaTemplate` del recoverer usa un `DelegatingByTypeSerializer` (byte[] → `ByteArraySerializer`, el resto → `JacksonJsonSerializer`): así el DLT recibe tanto los bytes originales (JSON inválido, que nunca llegó a deserializarse) como `OrderEventMessage` (version 99 o `fromStatus` no soportado, ya deserializado y rechazado). Los tests del DLT cubren ambos caminos.
- `ordering.order-events-dlt` se declara como `NewTopic` en `OrderEventsConsumerConfiguration` (6 particiones, `replicas=1`), coherente con la tabla de `docs/events.md` (el DLT es responsabilidad del consumidor).
- Alternativa descartada: reintentar también los fallos permanentes; la tabla del paso 5 exige "al DLT sin reintentos".

### 7. Lectura de más vendidos separada de la escritura

`FindBestSellersUseCase` (entrada, `application/port`) → `FindBestSellersService` → `BestSellersRepository` (salida, `domain/port`) → `BestSellersMongoAdapter` (`adapters.out.mongo`), que consulta la misma colección con orden `unitsSold` descendente y límite. El límite (`limit`, opcional, por defecto 10, rango 1..100) se valida en el servicio (400 `invalid-limit`). `ProductSales` (record en `domain/model`: `productId`, `unitsSold`, `reserved`, `lastOrderAt`) es la fila que devuelve la consulta. La lectura y la escritura son puertos distintos (no se mezclan), como `ProductRepository` frente a `ProductSearchRepository`. Sin índice nuevo: la colección tiene una fila por producto y el orden es en memoria.

### 8. Ensamblado en `config`

`OrderEventsConsumerConfiguration` declara: `NewTopic orderEventsDlt()`, el `DefaultErrorHandler`, el `KafkaTemplate` del recoverer, y el bean `OrderEventsListener` (inyectando `ProjectOrderEvent`). El `ProjectOrderEvent` se ensambla como en `ProjectCatalogStockUseCase`: `ProjectOrderEventService` con el adaptador `ProductSalesViewMongoAdapter` y sin `TransactionTemplate` (cada actualización por producto ya es atómica; no hay transacción entre productos). Sin lógica de negocio en los métodos `@Bean`.

### 9. Tests

- **Contrato del consumidor (unitario)**: copiar los cinco ejemplos de `api/events/` a `src/test/resources/events/` y deserializarlos con `ObjectMapper` a `OrderEventMessage`; verificar la traducción, que un ejemplo con campos de más se tolera, que un tipo desconocido se ignora, y que `OrderEventMessage` no declara `customerId`/`customerName` (ADR 0019).
- **Unitarios del mapper/servicio**: cada regla del modelo (RESERVE, SELL, RELEASE, REVERT, `fromStatus` no soportado, tipos de pago y desconocidos ignorados, `version != 1` rechazado), y el servicio con un fake del puerto de salida.
- **IT (Testcontainers Kafka + MongoDB)**: las tablas de los pasos 5 y 6 (JSON inválido → DLT + válido proyectado; `version: 99` → DLT sin reintentos; Mongo falla 1.º intento → proyectado una vez tras reintento; tipo desconocido → ignorado; duplicado → una aplicación; dos hilos → un efecto sobre un producto que todavía no existe, cubriendo la creación concurrente). Los tests del DLT cubren los dos caminos del recoverer: bytes sin deserializar (JSON inválido) y `OrderEventMessage` (version 99, `fromStatus` no soportado). El fallo transitorio de Mongo se fuerza con un spy en la frontera del adaptador.
- **PIT** (`pit-sales-view`, añadido por una persona): `targetTests` `com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo.ProductSalesView*` (el unitario, el IT de duplicado y el IT de concurrencia viven en ese paquete y su nombre empieza por `ProductSalesView`), `fullMutationMatrix` y sin umbral hasta la primera medida. El mutante que elimina `appliedEvents: { $ne: eventId }` debe morir.

### Reglas de arquitectura

Dependencias entre módulos que comprobará ArchUnit (nuevo `CatalogKafkaArchitectureTest`, añadido por una persona):

- `@KafkaListener` solo en clases de `com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging..`.
- `catalog.domain..` y `catalog.application..` sin dependencias de `org.apache.kafka..` ni `org.springframework.kafka..` (refuerza `catalog_domain_has_no_framework_or_cache_dependencies` y `catalog_application_depends_only_on_domain` ya existentes).
- El listener (`adapters.in`) depende solo del puerto de entrada; el servicio de aplicación depende del puerto de salida (`inbound_adapters_do_not_use_outbound_ports` y `adapters_do_not_know_each_other` ya existentes).
- Sin dependencias nuevas entre contextos (ADR 0013/0014): catalog consume por Kafka; no se añaden puertos ni tablas de otro módulo. `ContextMapTest`, `TableOwnershipTest` y `CatalogMongoArchitectureTest` no se modifican.

## Risks / Trade-offs

- [Entrega al menos una vez] → la idempotencia por `(productId, eventId)` absorbe duplicados y replays; el productor conserva `eventId` en los reintentos.
- [Replay/reconstrucción] → `auto-offset-reset=earliest`, la deduplicación y el `$max` de `lastOrderAt` permiten reconstruir una vista idéntica desde el topic; el orden por pedido (partición por `orderId`) garantiza que los contadores no queden negativos en la secuencia normal.
- [`appliedEvents` sin cota] → documentado en la decisión 5; no afecta al laboratorio.
- [Contador negativo por secuencia anómala] → el contrato garantiza una línea por producto y el orden por pedido; una secuencia malformada no es un caso de negocio contemplado.
- [Jackson y record package-private] → si la deserialización falla, se hace público `OrderEventMessage` con justificación (decisión 2).
- [Ruta `/api/products/best-sellers` frente a `{product}`] → se declara en un endpoint literal con mayor especificidad que `{product}`; se añade a la matriz (una persona).
- [Archivos protegidos] → `pom.xml`, `application*.properties`, `TestcontainersConfiguration`, la regla ArchUnit nueva, la matriz y `compose.yaml` los edita una persona (proposal); el agente se detiene si aparece otra necesidad.

## Migration Plan

1. Revisión humana de artefactos y apertura de las rutas protegidas (proposal: `pom.xml`, `application.properties`, `TestcontainersConfiguration`, `CatalogKafkaArchitectureTest`, `CatalogSecurityMatrixIT`, `compose.yaml`).
2. Núcleo (comando, puertos, servicio) y adaptadores (mensajería, Mongo) con sus unitarios.
3. Config de consumidor (DLT, error handler, listener) y copia de ejemplos a recursos de test.
4. IT con Testcontainers y PIT del adaptador de la vista; la persona ejecuta `verify-quality.sh --full`.
5. Documentar reglas de eventos/listeners/idempotencia en `catalog-service/AGENTS.md`.
6. Rollback: revertir código y desactivar el consumidor por configuración; la vista se reconstruye sola al reactivar el grupo desde `earliest`. No borrar datos.

## Open Questions

Ninguna: el modelo de `reserved` (OrderPlaced, cancelación según `fromStatus`) quedó resuelto por la persona durante la propuesta.
