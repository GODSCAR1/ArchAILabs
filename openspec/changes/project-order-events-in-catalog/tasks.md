# Tasks

Prerrequisitos externos (los edita una persona; ver `proposal.md` — no son tareas del agente):
`catalog-service/pom.xml` (dependencias Kafka + ejecución PIT `pit-sales-view`), `application.properties`
(consumidor), `TestcontainersConfiguration` (`KafkaContainer`), `CatalogKafkaArchitectureTest` (reglas),
`CatalogSecurityMatrixIT` (fila `best-sellers`) y `compose.yaml` (Kafka). Las tareas siguientes asumen
que están aplicados; si falta alguno, apply se detiene y lo pide.

## 1. Núcleo: comando, puertos y servicios

- [ ] 1.1 Añadir el comando `ProjectOrderEventCommand` (record con `SalesAction {RESERVE, SELL, RELEASE, REVERT}`, `eventId`, `occurredAt` y `lines` con `productId`/`quantity`) y el modelo `ProductSales` (`productId`, `unitsSold`, `reserved`, `lastOrderAt`). Verifica con un unitario de validación de `Line` (producto no nulo, cantidad positiva).
- [ ] 1.2 Añadir el puerto de salida `ProductSalesView` (`recordReservation`, `recordSale`, `releaseReservation`, `revertSale`) y el puerto de salida de lectura `BestSellersRepository` (`findTop(limit)`).
- [ ] 1.3 Añadir el puerto de entrada `ProjectOrderEvent` (`project(command)`) y el puerto de entrada `FindBestSellersUseCase` (`bestSellers(limit)`).
- [ ] 1.4 Añadir `ProjectOrderEventService`: `switch` como expresión sobre `SalesAction` y, por línea, llamada a la operación del puerto. Verifica con `ProjectOrderEventServiceTest` usando un fake de `ProductSalesView`.
- [ ] 1.5 Añadir `FindBestSellersService`: valida `limit` (1..100) y delega en `BestSellersRepository`. Verifica con `FindBestSellersServiceTest` (límite válido, inválido).

## 2. Adaptador de entrada de mensajería

- [ ] 2.1 Añadir `OrderEventMessage` (sobre + `payload` con `fromStatus`/`toStatus`/`lines`), sin campos `customerId` ni `customerName`.
- [ ] 2.2 Añadir `OrderEventMessageMapper` (estático): despacha por `type`, clasifica `OrderCancelled` por `fromStatus`, comprueba `version == 1` y lanza `OrderEventRejectedException` en los casos permanentes; devuelve vacío para pago y desconocidos. Verifica con `OrderEventMessageMapperTest` con `@DisplayName` de los escenarios "La creación incrementa las unidades reservadas", "La confirmación convierte la reserva en venta", "Cancelación antes de pagar libera la reserva", "Cancelación tras pagar revierte la venta", "Cancelación con estado previo no soportado es un fallo permanente", "Los eventos de pago no cambian la vista", "Un tipo desconocido no cambia la vista" y "Versión de contrato distinta de 1 va al topic de fallos sin reintentos".
- [ ] 2.3 Añadir `OrderEventsListener` con `@KafkaListener(topics = "ordering.order-events")` que mapea y llama a `ProjectOrderEvent`, y la excepción `OrderEventRejectedException`.

## 3. Adaptador de salida Mongo

- [ ] 3.1 Añadir `ProductSalesDocument` (`product_sales_view`, clave `productId`) y `ProductSalesViewMongoAdapter` con la proyección en dos pasos: creación con `upsert: true` y `$setOnInsert` (contadores a 0, `appliedEvents` vacío) tratando el `E11000` concurrente como "ya existe", y efecto con `filter { _id, appliedEvents: { $ne: eventId } }` sin `upsert`, `$inc` por operación, `$max` en `lastOrderAt` y `$addToSet` en `appliedEvents`. Verifica con `ProductSalesViewMongoAdapterTest` (en `adapters.out.mongo`, para que `pit-sales-view` lo recoja): cada operación y el filtro de idempotencia.
- [ ] 3.2 Añadir `BestSellersMongoAdapter` (`findTop`) leyendo la misma colección con orden `unitsSold` descendente y límite.

## 4. Config del consumidor

- [ ] 4.1 Añadir `OrderEventsConsumerConfiguration`: `NewTopic` `ordering.order-events-dlt` (6 particiones), `DefaultErrorHandler` con `DeadLetterPublishingRecoverer` (KafkaTemplate con `DelegatingByTypeSerializer`: byte[] → `ByteArraySerializer`, resto → `JacksonJsonSerializer`) y `addNotRetryableExceptions(OrderEventRejectedException.class)` con dos reintentos, y el bean `OrderEventsListener` ensamblando `ProjectOrderEvent`.
- [ ] 4.2 Ensamblar en `ProductConfiguration` (u otra config) `ProjectOrderEventService` + `ProductSalesViewMongoAdapter`, y `FindBestSellersService` + `BestSellersMongoAdapter`. Sin `TransactionTemplate` (cada actualización por producto es atómica).

## 5. Endpoint de más vendidos

- [ ] 5.1 Añadir `BestSellersController` con `GET /api/products/best-sellers` (ruta literal, más específica que `{product}`), DTO de respuesta y web mapper (`productId`, `unitsSold`, `reserved`, `lastOrderAt`). Verifica con `BestSellersControllerTest` (`@WebMvcTest`) con `@DisplayName` de "Más vendidos devuelve el ranking".
- [ ] 5.2 Añadir el tipo `https://api.master-acdc.dev/problems/invalid-limit` al `ApiExceptionHandler` para el límite inválido. Verifica con el escenario "Límite inválido se rechaza" (400 ProblemDetail).

## 6. Tests de integración y PIT

- [ ] 6.1 Copiar los cinco ejemplos de `api/events/` a `src/test/resources/events/` y añadir el test de contrato del consumidor: deserializa cada ejemplo a `OrderEventMessage`, tolera un ejemplo con campos de más, ignora un tipo desconocido y comprueba que `OrderEventMessage` no declara `customerId`/`customerName`. Verifica con el test de contrato y el escenario "El mensaje ignora los datos personales". Incluye `@DisplayName("La creación no proyecta datos personales")`: un `OrderPlaced` con `customerId` y `customerName` produce un comando solo con `productId` y `quantity` por línea.
- [ ] 6.2 Añadir el IT de errores (Testcontainers Kafka + MongoDB) con `@DisplayName` de "JSON inválido va al topic de fallos sin reintentos", "Versión de contrato distinta de 1 va al topic de fallos sin reintentos", "Fallo transitorio se reintenta y aplica una sola vez" (spy que fuerza el fallo de Mongo en el primer intento) y "Un tipo desconocido no cambia la vista". Los tests del DLT cubren los dos caminos del recoverer: bytes sin deserializar (JSON inválido) y `OrderEventMessage` (version 99, `fromStatus` no soportado).
- [ ] 6.3 Añadir el IT de idempotencia `ProductSalesViewIdempotencyIT` (en `adapters.out.mongo`, para que `pit-sales-view` lo recoja) con `@DisplayName` de "El mismo evento dos veces aplica una sola vez" (espera a consumir los dos registros antes de comprobar) y "El mismo evento desde dos hilos aplica una sola vez" (sobre un producto que todavía no existe, cubriendo la creación concurrente).
- [ ] 6.4 Ejecutar PIT sobre el adaptador (`mvnw ... mutationCoverage@pit-sales-view`, `fullMutationMatrix`, sin umbral hasta la primera medida) y verificar que el mutante que elimina `appliedEvents: { $ne: eventId }` muere con el unitario, el IT de duplicado o el IT de concurrencia.

## 7. Documentación

- [ ] 7.1 Añadir a `catalog-service/AGENTS.md` las reglas de eventos, listeners e idempotencia (consumidor idempotente por `eventId`, DLT, `@KafkaListener` solo en `adapters.in.messaging`, núcleo sin Kafka). Verifica con el pase de `verify-quality.sh` y la lectura del diff.

## Workflow follow-up

- Tras la revisión del PR, una persona actualiza `docs/events.md` y `docs/architecture/workspace.dsl` (relación del consumidor Kafka) en su propio cambio, fuera de catalog-service.
