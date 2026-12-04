# Design

## Context

Motivación y alcance: `proposal.md`. Comportamiento: los cinco deltas de `specs/`.

Evidencias observadas:

- `StockJpaEntity` tiene `productId` y `available`, sin versión. El adaptador `StockRepositoryAdapter` implementa `StockRepository` y `StockReservationRepository`, con tres métodos de escritura del saldo: `discountIfAvailable` (reserva de pedidos, actualización masiva de JPA), `save` (reserva directa y alta/ajuste del saldo) y `release` (liberación). No existe un caso de uso de reposición.
- La reserva ocurre al crear el pedido. `OrderPaymentPhasesService` confirma el pago sin descontar nuevamente el saldo. No se debe inventar una escritura de stock al confirmar.
- `StockProjectionAdapter` (HTTP) consulta saldos por `StockAvailability` y llama a `CatalogStockClient`. Lo usan `OrderConfirmationRelay` y `StockReconciliationJob` por `inventory.api.StockProjection`.
- `OrderConfirmationRelay` hoy lee `order_confirmation_outbox`, publica por HTTP fuera de transacción y marca después. `OrderEventsAdapter.publish` inserta en `outbox_event` para cada evento y, además, `append(OrderConfirmed)` inserta en `order_confirmation_outbox`. `ConfirmationRelayConfiguration` ensambla relay y scheduler.
- `OutboxKafkaRelay` pertenece a `ordering`, lee `outbox_event`, excluye versiones anteriores pendientes, reclama con `SKIP LOCKED`, espera ACK y marca en la misma transacción.
- `CatalogStockMongoAdapter` hoy lee productos y hace actualizaciones sin versión. `ProjectCatalogStockService` publica `Product.stockProjected(sku)` para invalidar los SKU cuyo saldo cambió.
- `OrderEventsConsumerConfiguration` ya declara `ordering.order-events-dlt`, `DefaultErrorHandler`, dos reintentos y serializers para bytes y `OrderEventMessage`; el destino predeterminado del recoverer no es el nombre explícito `*-dlt` requerido. Se fijará un resolver para ambos topics.
- El mapa de contextos asigna `outbox_event` a Pedidos y `order_confirmation_outbox` a Pedidos. Los ADR 0013/0014 prohíben que Inventario escriba la persistencia ajena. Los hotspots abiertos no se resuelven aquí: en particular, H11 sigue correspondiendo a Marta.

## Goals / Non-Goals

**Goals:** capturar el saldo donde se escribe; mantener una única versión persistente por producto; garantizar que la compactación conserve el saldo más reciente; reusar la política de errores de Catálogo; mantener atomicidad, límites de concurrencia y contratos ajenos al PUT retirado.

**Non-Goals:** introducir un bus genérico, compartir tablas entre contextos, convertir `StockBalance` en otro agregado, crear reglas de reposición o prometer disponibilidad de precios cuando Catálogo está detenido. El topic de stock no sustituye al catálogo maestro.

## Decisions

### 1. Captura del cambio en el adaptador de persistencia, sin triggers

Decisión aprobada por la persona: `inventory_stock_outbox` propio y `stockVersion` persistente, sin triggers de PostgreSQL. La captura vive en `StockRepositoryAdapter`, como el outbox de pedidos: en la misma transacción en que cambia `available`, el adaptador incrementa `stock_version` e inserta la fila en `inventory_stock_outbox`.

Caminos de escritura del saldo y su cobertura:

| Camino | Método actual | Cambio necesario |
|---|---|---|
| Reserva de pedidos (creación) | `StockRepositoryAdapter.discountIfAvailable` → `StockJpaRepository.discountIfAvailable` (`@Modifying`) | Sustituir la actualización masiva por carga con bloqueo, `available -= units`, `stock_version += 1` e inserción del outbox en la misma transacción; conservar la semántica «>0 filas afectadas» y el todo-o-nada por línea. |
| Reserva directa | `ReserveProductStockService` → `StockRepositoryAdapter.save` | `save` persiste `available`, incrementa `stock_version` e inserta el evento; conservar el bloqueo `findForUpdateById` previo. |
| Liberación (cancelación) | `StockRepositoryAdapter.release` → `StockJpaRepository.release` (`@Modifying`) | Igual que la reserva: carga con bloqueo, `available += units`, `stock_version += 1` e inserción del outbox en la misma transacción. |
| Ajuste autorizado (reposición/rotura) | `StockRepositoryAdapter.save` (no existe caso de uso hoy) | El mismo `save` cubre un alta o ajuste de saldo: versión incrementada y evento. No se crea endpoint; su prueba es una escritura autorizada en la base aislada de Inventario. |

Reglas comunes:

- Una escritura que no cambia `available` no incrementa `stock_version` ni inserta evento. El escritor no puede elegir ni resetear la versión.
- Saldo, versión y outbox comparten transacción. Un fallo de inserción, una restricción o un rollback de otra línea revierte todo. No hay envío de Kafka desde el adaptador.
- La versión no es `@Version`, timestamp ni versión del pedido. No se modifica la firma de `StockBalance` ni sus puertos.
- La confirmación actual no modifica saldo; si otro change añade una escritura, la misma captura la cubre.

Motivo: no hay triggers, pero sí varias rutas de escritura (dos de ellas `@Modifying`). Centralizar la captura en `StockRepositoryAdapter` cubre reserva, liberación, alta y ajuste autorizado en un solo punto, sin que un `@Modifying` o un callback JPA quede sin cubrir. El ADR humano debe aceptar explícitamente esta captura en persistencia antes de implementar.

### 2. Outbox de Inventario y carga inicial

`inventory_stock_outbox` guarda una fila canónica por `(product_id, stock_version)`, con restricción única, `event_id UUID` único, `occurred_at`, `message JSONB NOT NULL` y `published_at` anulable. La identidad, fecha y mensaje se generan una vez y son inmutables. El sobre incluye el saldo absoluto. El índice de pendientes por producto/versión se limita a `published_at IS NULL`. No se borran filas en este change.

La migración `V16__inventory_stock_publication.sql`, transaccional, añade `stock.stock_version BIGINT NOT NULL`, crea la tabla y el índice, fija versión 1 para las filas existentes y encola un snapshot por producto en la misma transacción. No se publican mensajes antes del commit. La tabla vacía, saldos cero y positivos y un escritor concurrente son casos del test de migración desde V15. Si V16 se ocupa antes de implementar, una persona ajustará el número y `SchemaIT` conjuntamente.

Se elige backfill en migración frente a una primera pasada del job: todos los productos quedan durables antes de activar el relay y una caída del broker no impide completar la carga. El coste es una ventana de bloqueo proporcional al volumen; medirla en el laboratorio. No editar V2, V10 o V15.

Añadir checks SQL en `src/main/resources/db/checks/` para versiones positivas, correspondencia del snapshot actual con el saldo y consistencia entre clave/versión de fila y sobre.

### 3. Retirada del flujo `order_confirmation_outbox` (sin puente)

Se retira el flujo completo de confirmaciones hacia el catálogo:

- En `OrderEventsAdapter.publish`, el `case OrderConfirmed confirmed -> append(confirmed)` pasa a `ignored` y se elimina el método `append` que insertaba en `order_confirmation_outbox`. La escritura en `outbox_event` de Pedidos se conserva intacta.
- Se eliminan `OrderConfirmationRelay`, `ScheduledConfirmationRelay` y `ConfirmationRelayConfiguration`.
- `StockProjection.publish(List<UUID>)` deja de ser llamado por la confirmación. No queda ningún puente: confirmar no cambia `available` y cada cambio real ya emite su evento desde el adaptador de persistencia.
- La tabla `order_confirmation_outbox` NO se borra en este change: se conserva con sus datos históricos.

Tests de producción afectados (no guardianes) a eliminar o adaptar: `OrderConfirmationOutboxIT`, `OrderConfirmationAtomicIT`, `OutboxRelayIdempotencyIT` y `StockPublicationLoggingIT` (prueban el relay retirado); `OrderEventsAdapterTest` (eliminar las verificaciones de inserción en `order_confirmation_outbox`); y las aserciones/limpieza de `order_confirmation_outbox` en `OrderEventOutboxIT`, `OrderEventOutboxAtomicityIT`, `PaymentFailureCheckoutIT`, `CatalogCheckoutScenariosIT`, `CatalogOutageOrdersIT`, `ConfirmationTransactionBoundaryIT` y `SecurityMatrixSupport`.

Guardian afectado (cambio de persona, ver apartado 10): `OrderApiCharacterizationIT` exige hoy una fila en `order_confirmation_outbox` tras confirmar; pasa a verificar la fila de `outbox_event`.

### 4. Reconciliación como red de seguridad, sin incrementar versión

`StockProjection.publish(List<UUID>)` se conserva como puerto ya catalogado, con semántica de **registro durable** implementado por un adaptador de persistencia de Inventario (no HTTP). Su único llamador es `StockReconciliationJob`.

El adaptador bloquea las filas de stock solicitadas en orden de `productId`, lee versión y saldo **después de adquirir el bloqueo** y asegura una fila pendiente para esa versión, sin incrementar la versión: si ya está pendiente, no duplica; si se publicó, vuelve a poner `published_at` a null conservando `event_id`, `message` y `occurred_at`. Se usa la fila actual, nunca una captura leída fuera de la transacción ni una versión elegida por el llamador.

`StockReconciliationJob` se conserva con keyset y lotes de 100, cada lote en una transacción corta sin red. La carga inicial garantiza que la fila existe; la reconciliación puede repararla insertando el snapshot actual si falta. Un id sin saldo en una solicitud es inconsistencia recuperable: abortar la solicitud completa y emitir error saneado, sin inventar cero con una versión ficticia. Se conservan `catalog.stock-sync.enabled`, `.interval` e `.initial-delay` por compatibilidad.

**Por qué no retirar el job:** permite que un producto creado en Catálogo después de recibir su primer evento termine obteniendo su disponibilidad, y repuebla un topic recuperado sin inventar versiones. No corrige una proyección corrupta que ya tenga la misma versión: eso requiere el procedimiento explícito de reconstrucción.

### 5. Relay propio, sin generalizar el de Pedidos

`InventoryStockKafkaRelay`, en `inventory.infrastructure.adapters.out.messaging`, sigue el patrón de `OutboxKafkaRelay`, con `ProducerFactory` proporcionado por `inventory.infrastructure.config`.

1. Reclamar pendientes en transacción con `FOR UPDATE SKIP LOCKED` y orden `product_id, stock_version`.
2. Excluir cualquier fila si existe otra versión inferior pendiente del mismo producto, incluso si otro worker la tiene bloqueada. No basta con `ORDER BY` y `SKIP LOCKED`.
3. Enviar el `message` persistido con clave UUID canónica de producto. Esperar confirmación antes de marcar `published_at`.
4. Marcar dentro de la transacción que conserva el bloqueo. Un fallo revierte el marcado; un fallo tras ACK puede reenviar el mismo evento.

Una pasada reclama como máximo una versión por producto y un lote acotado. Reusar propiedades existentes del productor: `acks=all`, idempotencia, `max.in.flight.requests.per.connection=1`, serializer JSON sin cabeceras de tipo. No se crea un `KafkaTemplate` en config ni se importa código de `ordering`.

La prueba con dos workers debe mantener una versión inferior bloqueada y demostrar que la superior no se envía. Ante fallo ambiguo se debe resolver/cerrar el productor antes de liberar esa publicación.

`inventory.stock-levels`: seis particiones, `cleanup.policy=compact` sin `delete`, `retention.ms=-1`, `retention.bytes=-1`, réplica 1 en el laboratorio. El número de particiones no se aumenta durante esta migración: cambiaría la asignación de claves. Cero es un mensaje normal, no un tombstone.

### 6. Contrato y consumidores independientes

Contrato propuesto, con JSON Schema draft 2020-12 autónomo y `additionalProperties` permitido:

```json
{
  "eventId": "39e60378-56be-49cc-8957-0349e1ed21e9",
  "type": "StockLevelChanged",
  "version": 1,
  "occurredAt": "2026-12-03T10:15:30Z",
  "productId": "653cb92f-2a85-4c70-bef0-d0662d38c99a",
  "stockVersion": 1,
  "payload": { "available": 12 }
}
```

`stockVersion`: entero 1..9223372036854775807, distinto de `version` de contrato y de la versión de edición del producto. `available`: 0..2147483647. Todos los campos mostrados son obligatorios y no nulos. La igualdad clave/producto se valida fuera del schema. No PII, `orderId` ni delta de cantidades.

El productor valida mensajes **reales** de migración, reserva, liberación y reconciliación contra `api/events/stock-level-changed.v1.schema.json`, además del ejemplo.

Catálogo tiene su propio `StockLevelEventMessage` y mapper, sin importar clases de Inventario. `StockLevelEventsListener` en `adapters.in.messaging` recibe clave y mensaje, valida contrato y delega en `ProjectCatalogStockUseCase`. El comando `StockLevel` añade versión; sus llamadores y tests se actualizan, sin transportarla a DTOs HTTP públicos. Campos ausentes no pueden confundirse con cero por deserializar directamente a primitivos. Un tipo futuro de versión 1 se ignora; versión no soportada, clave incongruente, nulos y rangos inválidos son fallos permanentes.

Usar un container factory específico de stock, grupo explícito `catalog-service-stock`, `auto-offset-reset=earliest`, deserializador propio y sin cabeceras de tipo. Mantener intactos grupo y tipo por defecto del consumidor de Pedidos. Ambos factories reciben el mismo manejador.

### 7. Una operación atómica en Mongo y caché selectiva

El documento `catalog_products` conserva `availableStock` y añade metadato interno opcional `stockVersion`, ausente equivalente a cero para documentos antiguos. No se añade al contrato público ni al valor cacheado `ProductDetail`. No hace falta cambiar el constructor de `CatalogProduct`: `findAndModify` puede devolver su preimagen de saldo y SKU, y una proyección de lectura tipada dedicada permite inspeccionar la versión en tests.

Por evento, `CatalogStockMongoAdapter` realiza **un `findAndModify`**, usando `CatalogProduct.class`, sin lectura previa ni upsert:

- filtro por `_id` y `(stockVersion < incomingVersion OR stockVersion ausente)`;
- `$set` de `availableStock` y `stockVersion` juntos;
- retorno de la preimagen, para comparar saldo anterior y nuevo y obtener el SKU.

No coincidencia significa duplicado, antiguo o producto desconocido: no se crea un documento parcial ni se invalida caché. Si la versión es mayor y el saldo es igual, se avanza versión sin invalidación. Si cambia el saldo, el caso de uso publica `Product.stockProjected(sku)` tras el éxito durable. No se requieren arrays de ids ni transacción Mongo entre productos.

El validador protegido admite `stockVersion` como entero no negativo opcional. No se crean índices: `_id` basta. La edición actual usa `$set` de nombre/precio y `$inc` de su propia `version`, por lo que conserva el metadato.

La política de invalidación conserva los riesgos documentados del ADR 0010: una caída entre actualización e invalidación puede dejar L2 antigua hasta TTL; un duplicado no repara esa ventana. Actualizar `docs/caching.md` antes del código para sustituir el escritor HTTP y documentar descarte de versiones antiguas; no cambiar TTL, prefijo ni formato del valor cacheado.

### 8. Un manejador, dos DLT

La persona actualiza `OrderEventsConsumerConfiguration`:

- `NewTopic inventory.stock-levels-dlt`, seis particiones y réplica 1, sin compactar los fallos.
- Resolver explícito `ordering.order-events → ordering.order-events-dlt`, `inventory.stock-levels → inventory.stock-levels-dlt`, conservando partición y clave. Un origen no registrado no se manda silenciosamente a otro DLT.
- `ErrorHandlingDeserializer`, `DefaultErrorHandler` con `FixedBackOff(0, 2)` y `DeadLetterPublishingRecoverer`.
- Registrar `StockLevelEventRejectedException` como no reintentable junto con el rechazo de Pedidos; errores de deserialización ya son permanentes.
- `DelegatingByTypeSerializer`: bytes originales, `OrderEventMessage` y `StockLevelEventMessage`, sin cabeceras de tipos Java. Mantener metadatos de topic, partición y offset de origen.
- Esperar resultado del envío al DLT y propagar fallo de recuperación (`failIfSendResultIsError`), sin confirmar el offset si falla el DLT.

Pruebas positivas de recuperación: bytes idénticos en DLT, destino correcto, cuenta exacta de intentos y mensaje siguiente en la misma partición. Las pruebas existentes de Pedidos siguen cubriendo su contrato.

### 9. Retirada HTTP y frontera de seguridad

Eliminar `CatalogStockClient.java` y `StockProjectionAdapter.java`, y el import HTTP, interceptor de bearer y ensamblado del cliente de `StockProjectionConfiguration`. Eliminar `StockAvailabilityAdapter`/puerto solo si la búsqueda de llamadores confirma que ya no tienen consumidores tras reemplazar la lectura de stock. El nuevo adaptador de persistencia implementa `StockProjection`.

En Catálogo retirar únicamente el método PUT y su dependencia del controller, y `StockRequest`/mapeo de stock de `CatalogInternalWebMapper`; conservar precios y productos internos. En `CatalogSecurityConfiguration`, una persona sustituye la autorización SERVICE del matcher exacto del PUT por `denyAll()`: anónimo 401 y JWT válido de usuario/SERVICE 403. Se conserva la separación de audiencias y el emisor de servicio existente; su retirada global queda fuera del change.

Se mantiene la fila `STOCK` como regresión negativa en `CatalogSecurityMatrixIT`: vector anterior `[401,403,403,403,403,204]` → `[401,403,403,403,403,403]`. El OpenAPI generado deja de contener `/internal/catalog/stock` y `components.schemas.StockRequest`; no se edita a mano ni se modifica el contrato de precios.

### 10. Archivos protegidos y guardianes

Las siguientes actuaciones son **de una persona**, previas o coordinadas con la implementación. Esta propuesta no las realiza. Rutas relativas a la raíz; no se autorizan directorios completos.

| Ruta exacta | Cambio humano necesario |
|---|---|
| `docs/adr/0020-publicacion-de-stock-por-eventos.md` (nombre propuesto; comprobar número libre) | Nuevo ADR que sustituye las filas de stock del 0017 y sus apartados aplicables: captura en persistencia, outbox de Inventario, retirada del flujo de confirmaciones, DLT y corte. No reescribir el ADR publicado. |
| `docs/domain/context-map.md` | Catalogar `inventory_stock_outbox → inventory`; retirar la relación de publicación HTTP de stock; conservar `ServiceTokens`; retirar PUT del API de Catálogo. |
| `src/test/java/com/codeja/master_acdc/architecture/TableOwnershipTest.java` | Añadir `inventory_stock_outbox` al mapa OWNER con dueño `inventory`; ninguna excepción a tablas ajenas. |
| `src/test/java/com/codeja/master_acdc/SchemaIT.java` | Versión final esperada 15 → 16, manteniendo todas las aserciones de migración y validación JPA. |
| `src/test/java/com/codeja/master_acdc/IntegrationTest.java` | Añadir `inventory_stock_outbox` al TRUNCATE común; conservar `order_confirmation_outbox`; limpiar solo con relays detenidos/no programados durante los IT. |
| `src/test/java/com/codeja/master_acdc/ordering/OrderApiCharacterizationIT.java` | Sustituir la aserción de una fila en `order_confirmation_outbox` tras confirmar por la fila de `outbox_event`; confirmar ya no escribe el outbox de confirmaciones. |
| `src/main/resources/application.properties` | Retirar las tres propiedades `spring.http.serviceclient.catalog-stock.*` y su comentario; configurar intervalos del relay de Inventario; reusar configuración Kafka existente. Conservar cliente `catalog` de precios y propiedades de reconciliación. |
| `src/test/resources/application-test.properties` | Declarar demora larga del scheduler de stock, siguiendo el relay de Pedidos; los IT disparan pasadas explícitas. Tratar como configuración de tests sometida a revisión humana. |
| `catalog-service/src/main/java/com/codeja/master_acdc/catalog/infrastructure/config/OrderEventsConsumerConfiguration.java` | DLT nuevo, resolver por origen, serializer del mensaje de stock, rechazo permanente y fallo observable de publicación al DLT. Zona reservada por el paso 11 del lab. |
| `catalog-service/src/main/resources/application.properties` | Desactivar auto-commit del consumidor y documentar configuración independiente de stock; conservar grupo/tipo de Pedidos. |
| `catalog-service/src/main/java/com/codeja/master_acdc/catalog/infrastructure/config/CatalogSecurityConfiguration.java` | Sustituir únicamente el acceso SERVICE del PUT por denegación explícita; mantener JWT, audiencias y resto de rutas. Cambio de seguridad reservado a la persona. |
| `catalog-service/src/main/java/com/codeja/master_acdc/catalog/infrastructure/adapters/out/mongo/CatalogSchemaValidator.java` | Añadir propiedad opcional `stockVersion` entero no negativo; conservar todas las restricciones y arrays acotados. |
| `catalog-service/src/test/java/com/codeja/master_acdc/catalog/infrastructure/adapters/out/mongo/CatalogMongoStructureIT.java` | Aceptar documento legado sin versión; rechazar versión negativa o no entera y aceptar versión válida; lista exacta de índices permanece igual. |
| `catalog-service/src/test/java/com/codeja/master_acdc/CatalogSecurityMatrixIT.java` | Fila STOCK, solo SERVICE 204 → 403; todas las celdas de rechazo conservan aserciones de ProblemDetail y snapshot sin cambios. |
| `catalog-service/src/test/java/com/codeja/master_acdc/CatalogInternalIT.java` | Mantener nombres de escenarios; sustituir estímulos HTTP positivos por eventos para caché, saldo e ids desconocidos; el escenario antiguo autenticado ahora prueba 403. Ajustar contadores al nuevo `findAndModify`, conservando la comprobación de no recarga de fichas estables. Mantener precios, edición y autenticación. |
| `src/test/java/com/codeja/master_acdc/inventory/StockReconciliationIT.java` | Sustituir observaciones PUT por outbox/Kafka en los cuatro tests; conservar paginación >100, planificación, reintento y repetición. Cambiar construcciones del job/adaptador antes de eliminar clases; no añadir constructores puente. |
| `catalog-service/src/test/java/com/codeja/master_acdc/IntegrationTest.java` | Control común de parada, offsets y reanudación del listener de stock durante limpieza; spy común de `ProjectStock` para fallos transitorios, sin configuración adicional en subclases. |
| `api/events/stock-level-changed.v1.schema.json` | Aprobar y crear el contrato nuevo; no tocar los esquemas de Pedidos. Zona de contratos reservada en el paso 11. |
| `api/events/stock-level-changed.v1.example.json` | Aprobar y crear el ejemplo que valida contra ese schema. |
| `catalog-service/api/openapi.yaml` | Copiar desde `catalog-service/target/openapi.yaml` generado; revisión humana de la retirada exacta de operación y schema. No edición manual. |

`pom.xml`, declaraciones de contenedores y reglas Kafka existentes no requieren ampliación: ya hay dependencias y contenedores, y `OrderingKafkaArchitectureTest` permite cualquier `..adapters.out.messaging..`, no solo ordering. `ContextMapTest` conserva el puerto `StockProjection` ya catalogado. Los guardianes de reserva/bloqueos se ejecutan sin cambios: no se alteran sus firmas ni el outbox de confirmación de Pedidos.

El único cambio incompatible de OpenAPI es la retirada explícitamente solicitada. `oasdiff` puede marcarlo: la persona decide y documenta la aceptación del corte en el proceso de contratos, sin desactivar Spectral, oasdiff ni modificar sus reglas para ocultarlo. Si requiere cambiar el gate protegido, detener apply y pedir esa intervención.

### 11. Reglas de arquitectura

- ADR 0013: Inventario sigue sin depender de Pedidos, Catálogo o Identidad; `inventory_stock_outbox` pertenece a Inventario. ADR 0014: ningún módulo lee/escribe la persistencia ajena.
- `ordering.infrastructure` ya no usa `inventory.api.StockProjection` tras retirar el relay de confirmaciones.
- `inventory.infrastructure.adapters.out.messaging` es el único código de Inventario que usa `KafkaTemplate`; config proporciona `ProducerFactory` y `TransactionTemplate`. Dominio/aplicación sin Kafka, Spring ni HTTP nuevos.
- `catalog.infrastructure.adapters.in.messaging` solo llama a `ProjectCatalogStockUseCase`; el servicio depende de `ProjectStock` y `ProductChangedPublisher`. No importa DTOs de Inventario ni adaptadores de salida.
- Mapper de mensaje final, estático, sin estado y con test propio; ensamblado en config. Leer `package-info.java` antes de añadir clases en apply.
- Datos SQL de snapshots son responsabilidad de la persistencia de Inventario, no objetos compartidos ni eventos Java fabricados fuera del dominio.
- Mongo conserva filtro de edición por `version` y usa actualización atómica independiente por `stockVersion`, sin reemplazo de documento, upsert parcial ni arrays de deduplicación.
- Verificadores: `ContextMapTest`, `TableOwnershipTest`, `HexagonalArchitectureTest`, `OrderingKafkaArchitectureTest`, `CatalogKafkaArchitectureTest`, guardianes Mongo y de reservas. No relajar sus reglas.

## Risks / Trade-offs

- [Versión correcta pero registro viejo al final] → bloqueo del saldo al reenlistar, exclusión de anteriores pendientes en relay y pruebas de carrera; la compactación no calcula máximos.
- [Volumen del backfill] → medir bloqueo y duración; carga transaccional antes de habilitar relay. Una instalación mayor necesitaría otro plan de despliegue revisado.
- [Retención del outbox] → no se purga en este change. La compactación reduce Kafka, no PostgreSQL; revisar política de retención si el volumen lo exige.
- [Mutación fuera de captura, borrado o reinicio de versiones] → mantener la captura en el adaptador, no borrar saldos ni reutilizar ids; restauraciones de backup requieren reconciliar versiones con el topic antes de reabrir escritura.
- [Servicio Catálogo completo detenido] → precios siguen siendo síncronos; la prueba de resiliencia detiene solo el consumidor. No afirmar «tres pedidos = lag 3»: hay eventos de reserva, varios productos y duplicados.
- [Producto desconocido ignorado] → no crear esqueletos; reconciliación posterior lo recupera cuando exista.
- [Caché antigua tras caída entre update e invalidación] → conservar política y limitación del ADR 0010; pruebas de invalidación normal y replay, sin prometer reparación por duplicados.
- [Coexistencia HTTP/Kafka] → cortar escritores HTTP antes de activar el consumidor de stock; un escritor sin versión podría deshacer la protección.

## Migration Plan

V16, productor, consumidor y retirada del PUT se entregan en el mismo change:

- **V16** añade `stock.stock_version`, crea `inventory_stock_outbox` y encola la carga inicial de todos los saldos existentes (incluido cero) con versión 1, de forma transaccional. Los escritores del adaptador de persistencia se actualizan en el mismo despliegue.
- **Productor** (adaptador de persistencia + relay de Inventario) se activa en el mismo despliegue; `StockReconciliationJob` reencola sin incrementar versión. El relay HTTP de confirmaciones se retira.
- **Consumidor** (Catálogo) proyecta con `findAndModify` condicional por versión; se declara `inventory.stock-levels-dlt`.
- **Retirada del PUT**: se retira el endpoint y se deniega la ruta; se corta el escritor HTTP antes de activar el consumidor de stock.

## Verification plan

- Tests nuevos nombrados en `tasks.md`: son entregables previstos, no pruebas ya ejecutadas.
- Contrato: schema/ejemplo y mensajes reales generados por seed, reserva, liberación y reenvío.
- Persistencia: PostgreSQL real, atomicidad por camino de escritura, rollback del pedido/cancelación al fallar outbox, alta/cero/sin cambio, concurrencia de escritura y migración; no mocks de queries.
- Relay: Kafka/PostgreSQL reales, caída antes/después de ACK, reinicio, dos workers, clave/partición/orden y carrera con reconciliación.
- Consumidor: Mongo/Kafka/Redis reales, una operación de actualización, versión vieja, duplicado, concurrencia, versión ausente, edición simultánea, caché, desconocidos, DLT propio y regresión del de Pedidos.
- Replay y reconstrucción: con un topic de prueba compactado y solo el último registro por producto.
- E2E manual (pasos 7 y 8): con Compose y gateway, crear producto/saldo, crear y confirmar pedido, drenar productores/consumidores y GET de ficha HTTP 200 con saldo esperado; evidencia de cero PUT de stock. Una persona registra el resultado en `docs/lab-s24.md`. No se automatiza.
- Todos los IT nuevos/cambiados se ejecutan explícitamente; por afectar flujos/fixtures de Pedidos, ejecutar también todos los IT de `ordering` e `identity`, además de Inventario y el pipeline de Catálogo, secuencialmente.
- Actualizar grafo tras implementar código y ejecutar formato/checks del proyecto. En esta sesión de planificación no se ejecuta `verify-quality.sh` manualmente: lo ejecuta el plugin al terminar, como pidió la persona. La validación de estos artefactos se hace con OpenSpec.
