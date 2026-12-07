# Tasks

Solo planificación. Todas las casillas corresponden a trabajo futuro tras revisión y `/opsx-apply`; ninguna autoriza al agente a editar zonas protegidas. Si una firma guardiana impide avanzar, detenerse hasta que PERSONA aplique su adaptación. Las rutas Java abreviadas son relativas a `src/{main,test}/java/com/codeja/master_acdc/`, según el contexto.

## 1. PERSONA — Contratos y guardianes coordinados

- [x] 1.1 PERSONA aplica las correcciones de guardianes aprobadas: P1/P2 pueden borrar o renombrar métodos obsoletos y P4 borra el guardián retirado y su línea; ejecutar antes la caracterización original en homelab y guardar su log verde. Verificación: diff humano acotado, caracterización/matrices actualizadas y cobertura sucesora P4, sin producción de compatibilidad.
- [x] 1.2 PERSONA aplica P1 a `ordering/OrderApiCharacterizationIT.java`, conservando comparación estricta, los dos DisplayName ligados a specs y aserciones ajenas; verificación: toda la clase resultante y escenarios del manifiesto, no una selección de métodos.
- [x] 1.3 PERSONA aplica P2 a `identity/SecurityMatrixIT.java` y `SecurityMatrixSupport.java`, incluida la matriz de cancelación; verificación: las tres matrices con JWT real, snapshots completos y cero efectos de los rechazos.
- [x] 1.4 PERSONA aplica P3 a `IntegrationTest.java`; no cambiar `IntegrationTestBeans` ni añadir contextos; `TestcontainersConfiguration` solo recibe la eliminación obligatoria P8. Verificación: `IntegrationTestInfrastructureIT`, `SchemaIT` y suites completas ordering/identity.
- [x] 1.5 PERSONA borra `ordering/PaymentsAdapterIT.java` y su línea exacta de `scripts/protected-tests.txt` según P4; no se reutilizan sus nombres. Verificación: ausencia de archivo/línea y matriz de garantías P4 cubierta por IT existentes y el nuevo `CheckoutHttpPaymentContractIT` no protegido.
- [x] 1.6 PERSONA confirma P5: **ninguna edición** en los dos guardianes de reserva directa; verificación remota: `StockReservationConcurrencyIT` y `StockReservationTransactionIT` originales íntegros.
- [x] 1.7 PERSONA aplica P6 para `gateway/.../GatewayProxyIT.java` y el IT nuevo no protegido de negociación de compresión; verificación: los escenarios nuevos del delta gateway-edge, el resto de `GatewayProxyIT` y `GatewayCompressionNegotiationIT`, incluyendo cookies/CSRF intactos.

### P1. Contenido propuesto para OrderApiCharacterizationIT

La protección impide que el agente cambie el guardián, no que una persona retire o renombre métodos deliberadamente. Conservar los helpers `isStrictlyEqualTo`/comparación no extensible de arrays sin orden y las aserciones ajenas al cambio. Los únicos DisplayName de esta clase ligados a specs que permanecen literales son `Caracterización de lista y detalle en cuatro estados no cambia` y `Reembolso de pedido inexistente`.

| Método actual | Edición exacta propuesta |
|---|---|
| `prepare_order` | mantener fixture PENDING sin SAGA y stock 7; añadir stub GET `/internal/catalog/prices` con `[{"id":"<product>","sku":"SKU","amount":100}]` para creación; no insertar SAGA para el fixture legado |
| `should_return_created_order_when_stock_is_available` | renombrar a `should_return_pending_and_location_when_order_is_accepted`, DisplayName `Creación aceptada devuelve PENDING y Location`; `assertJson(result, 202, orderJson(created, "PENDING", 2))`; `Location == "/api/orders/" + created`; `ETag == "\"1\""`; stock sigue 7; una SAGA `id=order_id=created,total=200.00,currency=COP,state=RESERVING_STOCK,version=1`; un ReserveStock con mismas líneas |
| `should_return_paid_order_and_write_outbox_when_gateway_authorizes` | renombrar a `should_write_confirmation_event_when_checkout_reply_is_accepted`, DisplayName `La respuesta de cobro escribe la confirmación completa en el outbox`; crear HTTP 202 con las dos líneas y precios 100 para ambas, procesar reserva real y respuesta contractual `PaymentCaptured`, comprobar PAID v2 y una fila completa de `OrderConfirmed` con origen PENDING/importe 500.00; helper recibe nuevo orderId; cero POST `/authorizations` |
| `should_return_security_problem_when_token_is_missing_or_role_lacks_permission` | quitar exclusivamente la fila CSV de `/confirmation`; conservar 401/403 y cuerpos completos de los endpoints que permanecen; la ruta retirada pasa a la matriz P2 |
| `should_hide_foreign_order_when_customer_accesses_it` | CSV exacto `{"GET, ''", "POST, /cancellation"}`; `/confirmation` se prueba en P2 con 404 genérico, sin consulta del pedido |
| `should_return_specific_problem_when_creation_fails` | renombrar a `should_return_validation_problems_when_quantity_or_products_are_invalid`, DisplayName `La creación rechaza cantidades y duplicados inválidos`; conservar asserts completos de cantidad/duplicados. Retirar de este método los rechazos síncronos de stock/producto desconocido: los escenarios asíncronos están en `OrderPlacementIT`; precio omitido lo cubre el método específico siguiente |
| `should_return_conflict_problem_when_order_state_rejects_action` | conservar asserts completos de SHIPPED/cancel y PENDING/refund; sustituir exclusivamente bloque de confirmación por PAID/cancel HTTP 409, slug `order-not-cancellable`, detail `order not cancellable: <order> in status PAID`; no tocar los demás detalles |
| `should_return_payment_problem_when_gateway_fails` | borrar método, CSV y DisplayName `Errores de pasarela mantienen el cuerpo completo`; sus garantías vigentes están en los Checkout*IT según P4, no conservar un nombre de error HTTP inexistente |
| `should_return_price_problem_when_catalog_product_is_missing` | renombrar a `should_reject_creation_when_product_price_is_missing`, DisplayName `Precio ausente impide crear el pedido`; POST `/api/orders` con `lines(2)` y precios `[]`; assertProblem 422/`payment-price-unavailable`/`payment price unavailable`/`/api/orders`; fixture legado y stock intactos, cero SAGA nueva |

`Cancelación devuelve el pedido cancelado` pasa a `Cancelación legada devuelve el pedido cancelado` y su método a `should_return_cancelled_order_when_legacy_owner_cancels`, manteniendo el fixture sin SAGA y sus asserts. Los demás nombres de lectura, reembolso, validación y conflicto que siguen describiendo lo probado se conservan. Las nuevas filas se comprueban por id/propietario; no reemplazar JSON completos por solo status.

### P2. Contenido propuesto para SecurityMatrixIT / SecurityMatrixSupport

En `SecurityMatrixIT.Endpoint` cambiar solo:

```java
CREATE_ORDER("POST /api/orders", 401, 202, 403, 403, 403),
```

En el test multirrol, solo la primera petición de creación usa `status().isAccepted()`; la reserva directa posterior sigue `isCreated()`. El stock esperado tras la reserva directa pasa de 6 a **8**, porque crear no descontó 2. Mantener la comprobación completa de datos y la subida de `stock_version` únicamente por reserva directa.

En `assertCreatedOrder`: conservar la fila de pedido PENDING/v1, `payment_amount=null`, `payment_attempt=0` y la línea cantidad 2; eliminar únicamente `changeStock(expected.stock(), 8)`. Añadir asserts de SAGA y ReserveStock con id/clave iguales al orderId, total **200.00**, COP, RESERVING_STOCK, líneas exactas y un solo comando. En `assertSuccess` añadir para CREATE_ORDER `Location=/api/orders/<id>` y `ETag="1"`; no aceptar cabeceras vacías.

En la base `seed_independent_resources`, registrar precios para `product` (SKU A01, amount 100). Los fixtures `own` y `foreign` siguen PENDING **sin** SAGA para probar cancelación legada 200 y objeto ajeno 404. No usar creación HTTP para esos fixtures.

PERSONA elimina `confirmationMatrix` y sus dos tests de confirmación antigua, sustituyéndolos por dos tests separados del requisito ADDED `Protección de la ruta de confirmación retirada`:

- `should_require_bearer_when_retired_confirmation_is_requested`, DisplayName `La ruta de confirmación retirada exige bearer`: sin bearer o inválido, HTTP 401/type unauthorized/challenge Bearer.
- `should_return_not_found_without_effects_when_retired_confirmation_is_authenticated`, DisplayName `La ruta de confirmación retirada responde 404 sin efectos`: todos los roles autenticados, incluyendo CUSTOMER+SUPPORT, sobre ids propios/ajenos/inexistentes/no UUID y estados PENDING/PAYING/PAID/REJECTED/CANCELLED.

La fuente nueva se llama `retiredConfirmationMatrix`; sus códigos por identidad son:

```text
("Anónimo",false,401), ("CUSTOMER",false,404), ("CUSTOMER",true,404),
("CATALOG_MANAGER",false,404), ("SUPPORT",false,404), ("ADMIN",false,404),
("CUSTOMER+SUPPORT",true,404)
```

Los nuevos tests no llevan `Matriz de confirmación` ni `Lectura global no permite confirmar un pedido ajeno`: esos escenarios se retiran con su requisito, sin reutilizar nombres. Quitar stubs y rama 200; comparar snapshot anterior/posterior y cero `/authorizations`/consultas de pedido o SAGA. Para 404, comprobar type `about:blank` si hay ProblemDetail estándar, sin fabricar cuerpo nuevo. `assertProblem(...,404)` sigue siendo `order-not-found` para endpoints vigentes.

Añadir en `SecurityMatrixSupport` el test parametrizado `@DisplayName("Matriz de cancelación de SAGA respeta permisos y propiedad")` con producto cartesiano:

```text
estados: (PENDING,RESERVING_STOCK), (PENDING,CAPTURING_PAYMENT),
         (PAID,COMPLETED), (REJECTED,FAILED)
identidades: Anónimo→401, CUSTOMER propietario→409, CUSTOMER ajeno→404,
             CUSTOMER+SUPPORT ajeno→404, CATALOG_MANAGER→403, SUPPORT→403, ADMIN→403
types: unauthorized / order-not-cancellable / order-not-found / forbidden, respectivamente
```

Construir estados con los casos de uso/restauración de fixtures existentes y respuestas coherentes; no snapshots SAGA imposibles. Conservar checks de sesión, permisos antes de consultas y de no modificación de cuentas/familias/productos.

Ampliar el snapshot con un quinto componente `CheckoutSnapshot checkout` (listas de SAGAs y comandos), que consulta `checkout_saga ORDER BY id` y `checkout_command_outbox ORDER BY id`. `copy()` copia ambas listas; `assertSame` compara todos sus campos. Actualizar todos los constructores del record; en el test multirrol la construcción pasa a `new Snapshot(afterOrder.orders(), afterOrder.lines(), expected, afterOrder.identity(), afterOrder.checkout())`. Los rechazos no admiten filas nuevas. Para CREATE_ORDER validar la fila/comando completos antes de incorporarlos al esperado; nunca copiar “lo que salió” para saltarse la aserción. No añadir un sexto parámetro al record.

### P3. Contenido propuesto para IntegrationTest

Eliminar exclusivamente:

```java
import com.codeja.master_acdc.ordering.domain.port.PaymentGateway;
@MockitoSpyBean protected PaymentGateway spiedPaymentGateway;
```

Conservar `spiedInventory`, `spiedCheckoutSagas`, `spiedCheckoutCommands`, la lista TRUNCATE, relays, grupos, bloqueos y limpieza a punto fijo ya existentes. No hacen falta nuevas tablas ni spies. La suite de ordering usa respuestas contractuales por Kafka; no levantar otro payments-service en la base ni introducir mocks de sus puertos.

### P4. PERSONA — Borrar archivo y línea

Una persona borra exactamente:
- Archivo `src/test/java/com/codeja/master_acdc/ordering/PaymentsAdapterIT.java`.
- Línea `src/test/java/com/codeja/master_acdc/ordering/PaymentsAdapterIT.java` en `scripts/protected-tests.txt`.

No trasladar ni reutilizar la clase, métodos o DisplayName: el adaptador probado desaparece y sus nombres no están ligados a specs. Ningún agente modifica esos dos destinos. Los tests de la API HTTP propia de payments-service no se modifican.

Cobertura comprobada por lectura (no confundir con ejecutar los tests nuevos):

| Garantía vigente | Cobertura existente / brecha |
|---|---|
| Importe, destino y clave sagaId de captura | `CheckoutCompletedIT` comprueba total 25.30; `CheckoutCommandOutboxIT` valida esquemas, routing/clave y EUR. No prueban explícitamente COP desde HTTP ni ausencia de JWT/email |
| Entrega, identidad estable y duplicados | `CheckoutCommandRelayIT`, `CheckoutRepliesIT` y `CheckoutAtomicityIT`: conservar sin duplicar |
| Rechazo y compensación | `CheckoutPaymentDeclinedIT`: conserva PENDING hasta liberar y después FAILED/REJECTED; no comprueba privacidad del log |
| Mensaje ilegible / DLT | `CheckoutRepliesDeadLetterIT`: conservar; no mantener un test titulado “respuesta sin estado” del cliente HTTP retirado |
| Timeout HTTP de autorización | garantía retirada, no migrarla con otro nombre a un timeout inexistente; `CheckoutTimeoutIT` es HTTP legado y se retira, no es un IT de 4a |

Las dos brechas se cubren en un **nuevo** IT no protegido `src/test/java/com/codeja/master_acdc/ordering/CheckoutHttpPaymentContractIT.java`:
- `@DisplayName("La captura usa sagaId e importe fijado en COP sin datos privados")`: crear dos unidades a 100 con bearer real y email generado; procesar reserva y relays reales; observar `ConsumerRecord` de `payments.checkout-commands`, clave y campo sagaId iguales al orderId, `payload.total=200.00`, `payload.currency=COP`, sobre/payload del contrato exactos. El nombre de campo real es **total**, no amount. Afirmar que JSON y cabeceras no incluyen JWT/email ni valores privados de la petición; cero HTTP `/authorizations`.
- `@DisplayName("El rechazo de cobro no filtra datos privados al log")`: iniciar desde creación HTTP, publicar PaymentDeclined válido con campos adicionales compatibles que contienen marcadores privados, procesar listener/compensación y esperar su finalización. Afirmar FAILED/REJECTED, motivo PAYMENT_DECLINED, stock inicial y una sola captura; capturar logs de los adaptadores de checkout, incluidos argumentos/cadena causal, y afirmar ausencia de marcadores, JWT, email y cuerpo. No exigir un log nuevo; las aserciones de estado prueban que se ejercitó el rechazo.

### P5. Guardianes de reserva directa: contenido propuesto = diff vacío

- `inventory/infrastructure/adapters/in/web/StockReservationConcurrencyIT.java`: llama a `/api/products/{id}/reservations`, no a creación de pedidos. Se conservan 50 peticiones, exactamente 30×201/20×409, cero 503 en venta flash, stock final 0 y prueba de bloqueo/503/Retry-After.
- `inventory/infrastructure/config/StockReservationTransactionIT.java`: inyecta `ReserveProductStockUseCase`, que sigue existiendo. Se conservan commit, rollback por insuficiencia, registro inexistente y timeout de bloqueo de dos segundos.
- No redirigirlos a la SAGA ni cambiar sus expectativas a 202. La concurrencia de nuevos pedidos se prueba aparte en `OrderPlacementIT`. Sus líneas en `scripts/protected-tests.txt` quedan intactas; solo PERSONA elimina la de P4.

### P6. GatewayProxyIT protegido

Añadir exactamente los dos `@DisplayName` del delta `gateway-edge`, sin cambiar expectativas de sus tests previos con upstreams simulados:
- Upstream ordering stub POST `/api/orders`: 202, JSON `{"id":"<id>","status":"PENDING","lines":[...]}`, `Location: /api/orders/<id>`, `ETag: "1"`. Afirmar los cuatro elementos y un solo reenvío con Authorization.
- Upstream stub POST `/api/orders/<id>/confirmation`: 404 ProblemDetail `type=about:blank`; afirmar igualdad del cuerpo y un solo reenvío con bearer válido; sin bearer, 401/type unauthorized/challenge Bearer y cero reenvíos.
- Cero cambios en `GatewayRoutes`, seguridad, filtros o `application.yaml`; el único cambio de producción es `GatewayHttpClientConfiguration`, que desactiva la compresión transparente del cliente JDK, y el IT no protegido `GatewayCompressionNegotiationIT`.
- Motivo: Spring Framework 7 activa la compresión del cliente JDK por defecto; el proxy añadía `Accept-Encoding` y descomprimía, dejando el ETag `"1--gzip"` de la representación gzip en un cuerpo identity. Desactivarla deja que cliente y servicio negocien compresión y ETag.

## 2. Creación e importe fijado

- [x] 2.1 Ampliar `PreparedOrder` con total/moneda inmutables y preparar precios antes de nombres/escrituras; conservar reglas de `CatalogOrderAmountCalculator` y COP. Verificación: `PrepareOrderServiceTest`, `CatalogOrderAmountCalculatorIT`, `CheckoutHttpPricingIT`, `OrderCreationBoundaryIT`; probar 9 frente a 10 unidades, cambio de precio después de crear y nombres ausentes con precios disponibles.
- [x] 2.2 Sustituir reserva de `CreateOrderService` por `StartCheckoutUseCase` con sagaId=orderId, añadir decorador transaccional nombrado y ensamblado REQUIRED; verificación: `CreateOrderServiceTest` y `CheckoutHttpAtomicityIT` prueban pedido/evento/SAGA/comando juntos y rollback en cada punto (incluido fallo al guardar pedido/evento).
- [x] 2.3 Cambiar controller/anotaciones a HTTP 202, Location relativa y ETag `"1"`, mismo mapper/cuerpo; verificación: `OrderControllerTest`, `OrderPlacementIT`, caracterización P1 y `OpenApiExportIT`. No añadir campos de respuesta ni entrada de importe/cliente/SAGA.
- [x] 2.4 Adaptar `CheckoutPaymentIT`, `CatalogCheckoutScenariosIT`, `CatalogOutageOrdersIT` y renombrar `ConfirmationTransactionBoundaryIT` a `OrderPreparationTransactionBoundaryIT`, con métodos/DisplayName de creación. Verificación: clases completas y escenarios vigentes de precio del manifiesto, fallos por estado/type y límites de tiempo; cero HTTP de pagos y ninguna escritura si fallan precios.
- [x] 2.5 Adaptar `OrderPlacementIT` a 202 y resultados posteriores de Inventario, con precios también para productos desconocidos en Inventario; probar las dos creaciones concurrentes aceptadas y una sola reserva/captura. Verificación: todos los escenarios ordering de creación del manifiesto y `CheckoutHttpPricingIT`.
- [x] 2.6 Actualizar documentación de precio/creación en `docs/events.md`, `docs/caching.md`, `docs/domain/glossary.md` y añadir nota histórica a `docs/domain/event-storming.md` sin cerrar H7/H8; verificación: revisión de correspondencia con `CheckoutHttpPricingIT` y búsquedas sin instrucciones actuales de confirmar/reservar al crear. No editar tablero, ADR ni evidencias.
- [x] 2.7 Crear `CheckoutHttpPaymentContractIT` no protegido con los dos escenarios nuevos de identidad/privacidad especificados en P4 y el manifiesto; documentar en `docs/lab-s22.md` qué garantías ya cubría 4a y qué brechas se añaden. Verificación: IT remoto con Kafka real, total/COP y cabeceras sin datos privados, rechazo procesado con compensación y captura de logs saneados.

## 3. Cancelación segura y legado

- [x] 3.1 Cambiar la decisión de `Order.cancel` a PENDING sin compra, pasando el hecho desde `CancelOrderService` después de cargar por propietario; adaptar todos sus callers sin overload de compatibilidad. Verificación: `OrderTest`, `CancelOrderServiceTest`, matriz P2; en ausencia de pedido no consultar SAGA y ante fallo de almacenamiento no tratarlo como “sin SAGA”.
- [x] 3.2 Restringir UPDATE de cancelación a PENDING/propietario/versión y ausencia de `checkout_saga`, conservando CAS y flush. Verificación con PostgreSQL real: `CheckoutCancellationIT` prueba que el UPDATE rechaza incluso una comprobación previa simulada obsoleta; `OrderCancellationIT` conserva una sola liberación de legado.
- [x] 3.3 Añadir aceptación y rechazo posteriores a cancelar mientras espera respuesta; verificar pedido, SAGA, versiones, eventos, comandos y stock antes/después del 409. Verificación: `CheckoutCancellationIT` con todos sus escenarios del manifiesto y `Cancelación mientras el pago está en curso`, sin sleeps.
- [x] 3.4 Adaptar `OrderCancellationIT`, `OrderRefundConcurrencyIT`, `OrderEventOutboxConcurrencyIT` y fixtures: PAID rechaza cancelación, refund sigue funcionando; legado PENDING cancela una sola vez y falla atómicamente si release/evento fallan. Verificación: clases completas y `OrderEventOutboxAtomicityIT`.
- [x] 3.5 Actualizar `docs/architecture/workspace.dsl` con relaciones y vistas de la sección de diseño, conservando claves `CheckoutConfirmado`/`CheckoutRechazado`; documentar cancelación legada y bloqueo de compras en `docs/lab-s22.md`. Verificación: revisión con `CheckoutCancellationIT`, validación Structurizr en --full de PERSONA; diagramas solo por export.

## 4. Retirada de confirmación síncrona y de reserve

- [x] 4.1 Tras P1–P4, eliminar endpoint, decorador, casos de uso/fases, cliente HTTP de pagos, adaptador JDBC de intentos y beans enumerados en diseño; conservar permiso `order:confirm-own`, PAYING y lectores/eventos históricos. Verificación: compilación, matrices P2 con los escenarios ADDED de ruta retirada, `CheckoutHttpPaymentContractIT`, IT de 4a y todos los tests de contratos/eventos; archivo/línea P4 ausentes, sin beans de compatibilidad.
- [x] 4.2 Retirar solo métodos del agregado y excepciones/handlers exclusivos del camino eliminado; adaptar los tests unitarios de producción afectada y eliminar solo los exclusivos de clases no protegidas retiradas. Verificación: `OrderTest`, `CreateOrderServiceTest`, `HandleCheckoutReplyServiceTest`, `CheckoutCommandProcessorTest`, búsqueda sin referencias compiladas a tipos eliminados.
- [x] 4.3 Retirar `StockReserver`/adaptador/resultado, `InventoryFacade.reserve` y cadena `ReserveStockUseCase/Service/ReservationResult`; mantener release legado y reserva directa. Verificación: `InventoryFacadeIT`, `InventoryConcurrencyIT`, `InventoryReservationComparisonIT`, `InventorySynchronousCharacterizationIT`, P5 y ausencia de `.reserve` sobre InventoryFacade.
- [x] 4.4 Reorientar los IT no protegidos de stock/outbox a `ReserveCheckoutStockUseCase`; conservar atomicidad y los nombres del manifiesto. Verificación: `InventoryStockOutboxIT`, `StockEventAtomicityIT` y todos los `InventoryCheckout*IT`; liberación legada sigue usando la fachada real.
- [x] 4.5 Retirar `CheckoutLegacyHttpCompatibilityIT` y `CheckoutTimeoutIT` no protegidos, exclusivos de garantías eliminadas; quitar los tests de intentos/reintentos HTTP obsoletos de `CheckoutPaymentIT`/`PaymentFailureCheckoutIT`/ETag/historial y cubrir sus garantías vigentes con los nombres del manifiesto, sin conservar etiquetas falsas. Adaptar `OrderEventSupport`/ETag/minVersion/publicación a confirmación por respuesta, v1→v2 y fixtures legados separados. Verificación: `OrderPlacementIT`, matrices P2, `OrderEventOutboxIT`, `OrderEventOutboxAtomicityIT`, `OrderEventOutboxConcurrencyIT`, `OrderCommandETagIT`, `OrderMinVersionIT`, `OrderEventsKafkaPublicationIT` y todos los IT internos 4a; no ampliar timeouts fuera del alcance.
- [x] 4.6 Adaptar únicamente `Pedido autenticado deriva cliente de la cuenta` de `identity/ApiSecurityIT` a precios disponibles/202/Location; preservar registro y reservas directas 201. Verificación: `ApiSecurityIT` completo y suite identity.

## 5. PERSONA — Documentación protegida, OpenAPI y aceptación

- [x] 5.1 PERSONA aplica P7 al mapa y guía, antes de cerrar el cambio; verificación: `ContextMapTest`, `TableOwnershipTest` intactos, revisión contra ADR 0013/0014/0016/0021 y referencias reales de código.
- [x] 5.2 PERSONA elimina obligatoriamente el bloque `shop.payments.*` de `application.properties`, su override de `application-test.properties` y el bean `paymentUrl` completo de `TestcontainersConfiguration`, según P8. Verificación: ausencia de propiedades/registro, arranque del único contexto en `IntegrationTestInfrastructureIT` y suites ordering/identity; no cambiar Catálogo/Kafka/plazos ni WireMock.
- [x] 5.3 Reforzar `OpenApiExportIT` sin modificar contratos manualmente y generar `target/openapi.yaml` en homelab; PERSONA copia el generado a `api/openapi.yaml` con la forma exacta P9. Verificación: ambos tests de exportación, igualdad byte a byte y Spectral sin reglas nuevas.
- [x] 5.4 PERSONA acepta únicamente las incompatibilidades de P9 en `api/oasdiff-accepted.txt`, con las líneas literales del informe de oasdiff v1.12.2 para esa base; verificación: gate de contratos --full sin aceptar otros cambios ni eliminar REQUIRED.

### P7. Texto exacto propuesto para documentación protegida

En `AGENTS.md`, añadir una sección normativa que prevalezca sobre las descripciones históricas del flujo anterior:

```markdown
## Entrada HTTP del checkout (lab S22, ADR 0021)

- POST /api/orders prepara precios y nombres fuera de transacción, crea PENDING e inicia
  StartCheckout en la misma transacción que pedido, evento y comando durable. Responde 202
  con Location /api/orders/{id}, cuerpo actual y ETag "1"; sagaId = orderId.
- El importe se fija al crear con CatalogOrderAmountCalculator, descuentos por volumen actuales
  y COP. Sin cupones ni reglas nuevas; H8 sigue abierto (Lucía y Jorge).
- No existe POST /api/orders/{id}/confirmation ni autorización HTTP de Pagos desde ordering.
  order:confirm-own se conserva para la API propia de payments-service.
- InventoryFacade solo libera stock legado. La reserva del checkout viaja por Kafka; la reserva
  HTTP directa de productos no cambia.
- Cancelar PENDING con SAGA, PAID o REJECTED responde 409 order-not-cancellable sin efectos.
  Solo PENDING legado sin SAGA conserva cancelación y release síncrono (ADR 0016).
- Cancelar con devolución requiere otro flujo orquestado; H7 sigue abierto (Andrés, Marta y Jorge).
- Esta sección sustituye las instrucciones anteriores de reservar al crear y confirmar por HTTP.
```

En la tabla “Clientes HTTP entre servicios”, reemplazar la fila de precios por:

```markdown
| ordering-service → catalog-service | Precios al crear, antes de la transacción | 500 ms / 2 s (`catalog`) | 404 `product-not-found` o precio ausente → 422 `payment-price-unavailable`; otro 4xx → 500 `catalog-call-failed`; 5xx o transporte → 503 `catalog-unavailable`, `Retry-After: 1`; sin pedido ni SAGA nuevos. |
```

Eliminar solo la fila `ordering-service → payments-service | Autorizar cobro`; las rutas gateway→payments y JWKS no cambian.

En `docs/domain/context-map.md`:
- Fila 1: sustituir “precios al confirmar” por “precios fijados al crear antes de transacción”; nombres/snapshots igual.
- Fila 2, texto exacto de “Se integra por”: `` `inventory.api.InventoryFacade.release` desde `OrderCancelledListener`, solo PENDING legado sin SAGA (ADR 0016); reserva nueva por mensajes (ADR 0021). ``
- Filas 2b/5b, estado exacto: `✅ participantes y orquestador conectados a POST /api/orders 202 (ADR 0021, change 4b)`.
- Fila 5: marcar `retirada de ordering en 4b; API de autorización propia de payments-service conservada`; quitar desde-código `ordering.infrastructure.adapters.out.payment`, que deja de existir.
- Sustituir notas “se mantiene hasta 4b” por `La creación HTTP inicia la SAGA; la única integración síncrona de stock restante es release para cancelación legada.`
- En “Paquete publicado” de inventory: sustituir `InventoryFacade (reservar y liberar stock)` por `InventoryFacade (solo liberar stock legado)`.
- En deuda de intentos/puertos indicar `OrderPayments/PaymentGateway retirados de ordering; columnas históricas conservadas; autorización HTTP propia de payments-service no cambia.`; en deuda de inventory indicar que ya no publica `ReservationResult`, pero sigue recibiendo `StockLine` para release.
- No cambiar contextos, shared kernel, dueños de tablas ni añadir puertos.

`TableOwnershipTest`: **diff vacío**, las tablas `orders`, `checkout_saga` y outboxes ya tienen dueño. `ContextMapTest`/otras reglas ArchUnit: **diff vacío**; InventoryFacade sigue siendo puerto catalogado, y strings de tipos históricos no obligan a recuperar clases retiradas.

### P8. Configuración protegida

PERSONA elimina obligatoriamente este bloque exacto de `src/main/resources/application.properties`, sin reemplazarlo por otra URL o grupo:

```properties
# Lab S23 (ADR 0017): payments-service. El cliente llama a <base-url>/authorizations; la base incluye
# /api/payments para que el gateway enrute /api/payments/** y los stubs de los tests sigan en /authorizations.
shop.payments.base-url=${SHOP_SERVICES_PAYMENTS:http://localhost:8082}/api/payments
shop.payments.timeout=PT2S
```

PERSONA elimina también el bean completo de `src/test/java/com/codeja/master_acdc/TestcontainersConfiguration.java`:

```java
@Bean
DynamicPropertyRegistrar paymentUrl(@Qualifier("wiremock") GenericContainer<?> wiremock) {
  return registry ->
      registry.add(
          "shop.payments.base-url",
          () -> "http://" + wiremock.getHost() + ":" + wiremock.getMappedPort(8080));
}
```

No dejar propiedades inertes ni aplazar esta eliminación. No retirar WireMock (lo usa Catálogo), `catalogUrl`, imágenes, contenedores, límites ni bloqueo.

Eliminar también la línea exclusiva del cliente retirado `shop.payments.timeout=PT0.5S` de `src/test/resources/application-test.properties`. No cambiar sus delays de relays ni la configuración común restante.

`verify-quality.sh`, `IntegrationTestBeans`, lista de tablas de limpieza, dependencias y todos los `pom.xml`: **diff vacío**. No exigir un servicio de pagos adicional para ejecutar los IT de ordering. `Role.java` y `HttpSecurityConfiguration.java`: **diff vacío**.

### P9. Contrato generado y aceptación

No escribir YAML a mano. Desde anotaciones del controller, la exportación debe producir exactamente estas diferencias semánticas:

```yaml
# paths./api/orders.post.responses: sustituir 201 por
"202":
  description: Compra aceptada
  content:
    application/json:
      schema:
        $ref: "#/components/schemas/OrderResponse"
  headers:
    ETag:
      description: Versión final del pedido entre comillas
      schema:
        type: string
        example: '"1"'
    Location:
      description: Ruta de consulta del pedido
      schema:
        type: string
        example: /api/orders/00000000-0000-0000-0000-000000000001
```

El generador determina el orden y `style: simple`; copiar su salida sin normalizarla a mano. Eliminar por completo `paths./api/orders/{id}/confirmation`; conservar CreateOrderRequest, OrderResponse, campos REQUIRED, cancellation/refund/list/detail y todos los contratos de otros servicios. El gateway no tiene contrato OpenAPI propio ni aceptación oasdiff propia.

Contenido de cabecera propuesto para el nuevo `api/oasdiff-accepted.txt`:

```text
# Lab S22, ADR 0021 §9 y adaptación 4: cambio incompatible aprobado por Oscar.
# Solo retirada POST /api/orders/{id}/confirmation y respuesta 201 de POST /api/orders.
# Eliminar estas aceptaciones cuando main incorpore el cambio.
```

Después de la cabecera, PERSONA pega **solo** las líneas literales que oasdiff reporte para:
1. `POST /api/orders/{id}/confirmation`: path/operación eliminado sin deprecación.
2. `POST /api/orders`: respuesta de éxito 201 eliminada (sustituida por 202).

No inventar el texto del diagnóstico ni un identificador: depende del contrato generado y de si la base efectiva es origin/main o HEAD, como hace Verify. Esta propuesta fija exactamente qué se acepta, no afirma haber generado un informe futuro. Si aparecen otros cambios, detenerse y revisarlos; sin patrones amplios, exclusiones de severidad ni edición de Verify.

## 6. Trazabilidad obligatoria escenario → test

El texto de la primera columna se usa **literalmente** en `@DisplayName("<texto>")`. Solo se enumeran escenarios vigentes de MODIFIED/ADDED; REMOVED contiene únicamente Reason y Migration y no obliga a conservar tests ni nombres obsoletos. Las comprobaciones de ruta retirada están en el requisito ADDED de authorization y se ejecutan desde SecurityMatrixSupport. Las clases nuevas heredan `IntegrationTest` directa o indirectamente, sin configuración adicional. Las matrices usan parametrización y un DisplayName exacto por escenario.

### ordering

| Escenario / DisplayName exacto | Test |
|---|---|
| Pedido creado con stock disponible | OrderPlacementIT |
| Frontera: cantidad igual al stock disponible | OrderPlacementIT |
| Frontera: cantidad una unidad por encima del stock | OrderPlacementIT |
| Pedido con producto desconocido | OrderPlacementIT |
| Una línea sin stock suficiente | OrderPlacementIT |
| Precedencia: error de cabecera antes que cuerpo y stock | OrderPlacementIT |
| Precedencia: error de cuerpo antes que stock | OrderPlacementIT |
| Precedencia: producto desconocido antes que stock insuficiente | OrderPlacementIT |
| Dos pedidos concurrentes por la última unidad | OrderPlacementIT |
| Pedido PENDING cancelado libera stock de todas sus líneas | OrderCancellationIT |
| Pedido PAID no admite cancelación con ni sin SAGA | OrderCancellationIT |
| Cancelación mientras el pago está en curso | CheckoutCancellationIT |
| Frontera: pedido SHIPPED no cancelable | OrderCancellationIT |
| Pedido ya cancelado | OrderCancellationIT |
| Pedido reembolsado no cancelable | OrderCancellationIT |
| Dos cancelaciones concurrentes del mismo pedido | OrderCancellationIT |
| Cuenta sin cliente no crea pedido | OrderPlacementIT |
| Cabecera antigua no suplanta identidad | OrderPlacementIT |
| Cambio de asociación se observa con el mismo token | OrderDetailIT |
| Cliente ausente no abre el alcance | OrderDetailIT |
| Reembolso desde PAID o SHIPPED | OrderRefundIT |
| Reembolso rechazado por estado | OrderRefundIT |
| Reembolso de pedido inexistente | OrderRefundIT |
| Reembolsos concurrentes no repiten transición | OrderRefundConcurrencyIT |
| Cancelación y reembolso concurrentes | OrderRefundConcurrencyIT |
| Crear pedido con catálogo caído | CatalogOutageOrdersIT |
| Consultar pedidos con catálogo caído | CatalogOutageOrdersIT |
| Versión mínima alcanzada devuelve la vista | OrderMinVersionIT |
| Vista ausente o retrasada solicita reintento | OrderMinVersionIT |
| Pagar y consultar inmediatamente no devuelve el estado anterior | OrderMinVersionIT |
| Versión mínima inválida se rechaza | OrderMinVersionIT |
| Versión mínima no amplía la propiedad | OrderMinVersionIT |
| Sin cliente asociado no se espera una proyección | OrderMinVersionIT |
| Fallo al iniciar SAGA revierte la creación HTTP | CheckoutHttpAtomicityIT |
| Fallo al encolar reserva revierte la creación HTTP | CheckoutHttpAtomicityIT |
| Pagos indisponible no impide aceptar la compra | CheckoutHttpAtomicityIT |
| Cancelar esperando reserva no cancela el pedido | CheckoutCancellationIT |
| Cancelar esperando pago permite el rechazo posterior | CheckoutCancellationIT |
| Cancelar durante compensación no altera la compra | CheckoutCancellationIT |
| Cancelar una compra terminada no cambia sus efectos | CheckoutCancellationIT |
| Pedido PENDING anterior sin SAGA conserva cancelación | CheckoutCancellationIT |

### order-payment

| Escenario / DisplayName exacto | Test |
|---|---|
| El precio queda fijado al crear aunque cambie antes del cobro | CheckoutHttpPricingIT |
| Precio ausente impide crear el pedido | OrderApiCharacterizationIT (PERSONA) y CheckoutPaymentIT |
| Catálogo falla al consultar precios | CheckoutPaymentIT |
| Catálogo tarda demasiado en responder | CheckoutPaymentIT |
| Falta precio en la respuesta del catálogo | CheckoutPaymentIT |
| Precios disponibles permiten crear la compra | CatalogCheckoutScenariosIT |
| Producto omitido conserva el rechazo de precio existente | CatalogCheckoutScenariosIT |
| Producto desconocido comunicado por catálogo | CatalogCheckoutScenariosIT |
| Error de cliente inesperado no es indisponibilidad | CatalogCheckoutScenariosIT |
| El detalle remoto no decide la traducción | CheckoutPaymentIT |
| Error de servidor de Catálogo no crea pedido ni SAGA | CatalogCheckoutScenariosIT |
| Retraso de catálogo se corta antes de dos segundos y medio | CatalogCheckoutScenariosIT |
| Conexión reiniciada de Catálogo no crea pedido ni SAGA | CatalogCheckoutScenariosIT |
| Precios y nombres se consultan antes de la transacción de creación | OrderPreparationTransactionBoundaryIT |
| Catálogo caído se recupera sin reiniciar pedidos | CatalogOutageOrdersIT |
| La captura usa sagaId e importe fijado en COP sin datos privados | CheckoutHttpPaymentContractIT (nuevo, no protegido) |
| El rechazo de cobro no filtra datos privados al log | CheckoutHttpPaymentContractIT (nuevo, no protegido) |

### authorization / gateway-edge

| Escenario / DisplayName exacto | Test |
|---|---|
| ADMIN no puede crear pedidos por su rol | SecurityMatrixIT (PERSONA) |
| Roles combinados suman permisos sin perder restricciones | SecurityMatrixIT (PERSONA) |
| Matriz de acceso con recursos válidos | SecurityMatrixIT (PERSONA) |
| La ruta de confirmación retirada exige bearer | SecurityMatrixSupport (PERSONA; heredado por SecurityMatrixIT) |
| La ruta de confirmación retirada responde 404 sin efectos | SecurityMatrixSupport (PERSONA; heredado por SecurityMatrixIT) |
| Matriz de cancelación de SAGA respeta permisos y propiedad | SecurityMatrixSupport (PERSONA; heredado por SecurityMatrixIT) |
| Aceptación de compra conserva Location y ETag | gateway/GatewayProxyIT (PERSONA) |
| Confirmación retirada conserva el rechazo de Pedidos | gateway/GatewayProxyIT (PERSONA) |
| La compresión la negocian cliente y servicio, no el proxy | gateway/GatewayCompressionNegotiationIT (nuevo, no protegido) |

### checkout-orchestration (base predecesora 4a)

| Escenario / DisplayName exacto | Test |
|---|---|
| Inicio durable solicita una reserva | CheckoutStartIT (interno) y CheckoutHttpAtomicityIT (HTTP) |

### inventory / order-event-history

| Escenario / DisplayName exacto | Test |
|---|---|
| Reserva de pedido registra saldo y versión | InventoryStockOutboxIT |
| Reserva directa registra saldo y versión | InventoryStockOutboxIT |
| Liberación registra saldo y versión | InventoryStockOutboxIT |
| Ajuste autorizado registra saldo y versión | InventoryStockOutboxIT |
| Escritura sin cambio no inventa versión | InventoryStockOutboxIT |
| Fallo al registrar el evento revierte la reserva | StockEventAtomicityIT |
| Fallo al registrar el evento revierte la liberación | StockEventAtomicityIT |
| Reserva de varias líneas fallida no deja eventos | StockEventAtomicityIT |
| Crear confirmar y reembolsar produce versiones consecutivas | OrderEventOutboxIT |
| Cancelar un pedido pendiente registra su transición | OrderEventOutboxIT |
| Cancelación rechazada de PAID conserva el historial | OrderEventOutboxIT |
| Revertir una creación no deja pedido reserva ni evento | OrderEventOutboxAtomicityIT |
| Revertir una transición conserva estado versión e historial anterior | OrderEventOutboxAtomicityIT |
| Fallo al confirmar por respuesta conserva PENDING y el progreso anterior | OrderEventOutboxAtomicityIT |
| Rechazo por estado no añade eventos | OrderEventOutboxIT |
| Concurrencia confirma una sola transición | OrderEventOutboxConcurrencyIT |
| Creación captura nombres y momento del pedido | OrderEventOutboxIT |
| Nombres ausentes no impiden crear | OrderEventOutboxIT |
| ETag coincide con la versión del último evento de cada comando | OrderCommandETagIT |
| Caracterización de lista y detalle en cuatro estados no cambia | OrderApiCharacterizationIT (PERSONA) |
| Confirmación por SAGA y cancelación legada mantienen sus efectos separados | OrderEventOutboxIT |
| Pago rechazado registra rechazo sin transiciones PAYING | OrderEventOutboxIT |

## 7. Verificación conjunta y entrega

- [x] 7.1 Ejecutar en homelab los unitarios de application/domain/mappers modificados y ArchUnit, después los IT de cada grupo; verificación: informes Surefire/Failsafe sin fallos y todos los DisplayName del manifiesto presentes, no solo número de tests.
- [x] 7.2 Ejecutar **todos** los IT de ordering e identity y los de inventory, además de `OpenApiExportIT`, `IntegrationTestInfrastructureIT` y `SchemaIT`, en una sola ejecución remota secuencial. Verificación: suite completa sin fallos y ningún contexto adicional; no limitarse al --fast ni a los nuevos IT.
- [x] 7.3 Tras P6, ejecutar suite gateway remota; verificar cabeceras y respuestas, reservas directas y seguridad de proxy intactas. El API propio de pagos y sus guardianes deben seguir pasando sin cambiar permisos.
- [x] 7.4 Actualizar `docs/lab-s22.md` con resultados reales, comandos e informes, sin afirmar recuperación de reinicio ni timeouts automáticos; ejecutar `graphify update .` después de modificar código. Verificación: inventarios del diseño sin callers productivos de clases retiradas y sin cambios no autorizados en zonas protegidas.
- [x] 7.5 Harness ejecuta `bash ./verify-quality.sh --fast` (timeout mínimo 600 s); PERSONA ejecuta --full antes del PR y revisa contratos/Structurizr/guardianes. Verificación: resultados verdes registrados sin supresiones ni modificación de reglas, umbrales o baselines.

Comandos de ejecución futura (no ejecutados al proponer; sin tests locales):

```bash
bash scripts/remote-run.sh './mvnw -B test -Dtest="com.codeja.master_acdc.ordering.**.*Test,com.codeja.master_acdc.inventory.**.*Test,com.codeja.master_acdc.architecture.**.*Test,com.codeja.master_acdc.arch.**.*Test" -Dsurefire.failIfNoSpecifiedTests=false'
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test="com.codeja.master_acdc.ordering.**.*IT,com.codeja.master_acdc.identity.**.*IT,com.codeja.master_acdc.inventory.**.*IT,OpenApiExportIT,IntegrationTestInfrastructureIT,SchemaIT" -Dspotbugs.skip -Dpmd.skip'
bash scripts/remote-run.sh './mvnw -f gateway/pom.xml -B verify'
```

Si el filtro de Maven no selecciona alguna clase del manifiesto, enumerarla explícitamente y ejecutarla: comprobar reportes, no inferir cobertura del nombre del comando. Las suites no corren en paralelo en el mismo worktree; esperar el bloqueo. Si el homelab falla, detenerse y avisar, sin sustituirlo por ejecución local.

## Workflow follow-up

- La persona revisa implementación y resultados; los artefactos actuales no autorizan empezar apply.
- La persona, no el agente, consolida/archiva en orden los changes 4a y 4b: el delta `checkout-orchestration` de 4b retira explícitamente la cláusula temporal de 4a. No tocar `handle-stock-shortage-after-payment`.
