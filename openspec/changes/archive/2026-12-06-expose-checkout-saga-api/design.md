# Design

## Context

Ver `proposal.md` para la motivación. Evidencias leídas: `docs/lab-s22-enunciado.md` paso 4/adaptación 4; ADR 0013, 0014, 0016, 0018 y 0021; `workspace.dsl`; specs principales y change 4a. Decisiones de diseño aprobadas por Oscar; esta revisión corrige la planificación de guardianes, nombres, deltas y limpieza, sin cambiar el diseño funcional.

Estado observado:
- `PrepareOrderService` captura nombres fuera de transacción; `CreateOrderService` reserva mediante `StockReserver` y guarda pedido/evento dentro de ella.
- `CatalogOrderAmountCalculator` consulta `/internal/catalog/prices` con JWT de usuario, convierte los precios con `BigDecimal.valueOf` y usa `OrderPricing.subtotal`. `VolumeDiscount` aplica 10 % desde diez unidades por línea. El adaptador de Pagos usa COP.
- `StartCheckoutService` acepta pedido existente, sagaId/importe/moneda y líneas del pedido. `TransactionalStartCheckout` usa REQUIRED; persiste `checkout_saga` y `checkout_command_outbox`. `loadByOrderId` ya existe.
- `HandleCheckoutReplyService` y `CheckoutCommandProcessor` confirman/rechazan directamente PENDING → PAID/REJECTED. No hace falta otro orquestador.
- `CancelOrderService` y su UPDATE permiten PENDING/PAID sin comprobar SAGA. `OrderCancelledListener` libera con `InventoryFacade.release` dentro de la transacción.
- El gateway usa `path("/api/orders/**")`: también reenvía `/confirmation`, pero no implementa esa operación. `HttpSecurityConfiguration` exige autenticación para `/api/**`; los permisos de negocio están en decoradores.

## Goals / Non-Goals

**Goals:** reutilizar 4a sin duplicar estado ni política, fijar importe antes de escribir, cerrar la cancelación sobre compras y conservar cancelación legada. Retirar código exclusivo de la confirmación sin cambiar lectores históricos.

**Non-Goals:** no migrar PENDING anteriores a SAGAs, no nuevos estados HTTP/read models, no timeout scheduler, reinicio, historial de pasos ni acceso administrativo. `/refund` conserva su comportamiento actual (no integra devolución remota); no presentarlo como solución de H7 ni ampliarlo aquí.

## Decisions

### 1. Preparar antes; crear e iniciar en una sola transacción

Flujo propuesto:

```text
OrderCommandController
  → AuthorizedCreateOrderUseCase (permiso y cliente del sub)
  → PrepareOrderService (validación, precios y nombres; SIN transacción)
  → TransactionalPlacePreparedOrder (TransactionTemplate REQUIRED)
      → CreateOrderService
          Order.place → orders.save
          PublishOrderEvents(pullEvents)
          StartCheckout.start(orderId, orderId, fixedTotal, COP)
              → TransactionalStartCheckout REQUIRED (se une, no REQUIRES_NEW)
              → guarda SAGA + ReserveStock en checkout_command_outbox
      COMMIT
  ← OrderDetail PENDING v1
  ← 202 + Location relativa + ETag "1" + JSON actual
```

`PreparedOrder` transportará total y moneda además de sus tres campos actuales (cinco componentes, copia inmutable de líneas). `PrepareOrderService` recibe `OrderAmountCalculator` como quinto colaborador y calcula una sola vez. La moneda COP se fija en la preparación; no procede del cuerpo ni se infiere del símbolo de un precio. No introducir una dependencia de `pricing` en application ni una nueva opción de configuración.

Sustituir el lambda transaccional de colocación por `TransactionalPlacePreparedOrder`, con nombre, sin lógica de negocio en `@Bean`. Agrupar argumentos del ensamblado que excedan cinco en un record por responsabilidad, no en varargs ni sobrecargas de compatibilidad.

El 202 devuelve el resultado local de creación, no recarga el pedido tras el commit: incluso si un consumidor avanza inmediatamente, ese comando sigue devolviendo PENDING/v1. No publicar directamente a Kafka ni exigir ACK del broker en el request. Fallos de pedido/evento/SAGA/comando revierten los cuatro; si MockMvc propaga la excepción de infraestructura, el IT verifica la excepción concreta y el rollback, y la prueba con servidor comprueba HTTP 500 (sin inventar un problema de negocio).

Alternativas descartadas: iniciar desde el controller en otra transacción (pedido huérfano); evento AFTER_COMMIT para iniciar (ventana sin SAGA); incorporar HTTP a `StartCheckout` (rompe su contrato de 4a); reservar antes del pedido (ADR 0021 lo sustituye).

### 2. Precio fijado y moneda

Reutilizar **sin cambiar sus reglas** `CatalogOrderAmountCalculator` y su grupo HTTP de Catálogo: precios del momento de preparación, descuentos por volumen actuales, redondeo de `Money` y COP. No usar `OrderPricing.total`, introducir impuestos/cupones ni interpretar “promociones actuales” como una campaña que aún no existe.

La lectura de precios es obligatoria y ocurre antes de nombres y de la transacción; los nombres siguen siendo best effort mediante el adaptador existente. Producto con precio pero sin stock se acepta y puede terminar REJECTED. Producto sin precio se rechaza con el error actual `payment-price-unavailable` (422) **antes de crear**. Mantener 500 `catalog-call-failed` para otros 4xx y 503 `catalog-unavailable`/Retry-After 1 para 5xx/transporte; no copiar detail remoto. Los GET de pedidos siguen sin Catálogo.

Importe/moneda durables viven en `checkout_saga`; no duplicarlos en `orders.payment_amount`. Las respuestas de captura usan el snapshot fijado y la confirmación ya publica ese total. Conservar columnas históricas `payment_amount`/`payment_attempt`, migraciones publicadas y sus datos; no hacer DROP ni inventar backfill.

**H8 sigue abierto** (Lucía, ventas; Jorge, finanzas): no se decide política de carrito, cupones ni tarifas futuras. Oscar ratifica aquí el precio al crear del ADR 0021 §9 y las reglas actuales, no resuelve H8.

### 3. sagaId = orderId

Usar el UUID que `Order.place` ya genera como `sagaId`, solo en el flujo HTTP nuevo. Es estable, no requiere otra columna/cabecera, facilita correlación y encaja con reserva/pago identificados por sagaId. No cambiar `StartCheckout` para exigir igualdad: los callers internos y tests de 4a admiten ids distintos y conservan su contrato. No exponer sagaId en el JSON.

La unicidad existente por `order_id` evita más de una compra por pedido. Dos POST de creación son dos pedidos, aunque el cuerpo coincida: no se promete idempotencia HTTP nueva.

### 4. Cancelar: hechos del modelo de escritura y guard atómico

| Pedido | Compra asociada | Resultado |
|---|---|---|
| PENDING | ninguna (legado) | 200, CANCELLED, evento y release síncrono una vez |
| PENDING | cualquier estado, también compensaciones/atasco | 409 sin efectos |
| PAID | COMPLETED o incluso legado sin SAGA | 409 sin efectos |
| REJECTED | FAILED | 409 sin efectos |
| PAYING, SHIPPED, CANCELLED, REFUNDED | cualquiera | 409 existente |
| Ajeno/inexistente | cualquiera | 404 antes de consultar la compra |
| Sin permiso | cualquiera | 403 antes de consultar propiedad |

`CancelOrderService` recibe el `CheckoutSagaStore` existente; primero carga el pedido filtrado por cliente y después obtiene la existencia de compra. El agregado decide con el hecho recibido: `cancel(Instant occurredAt, boolean checkoutStarted)`, sin sobrecarga anterior. Solo permite PENDING sin compra. Cambiar todos los callers y tests unitarios; si se descubre una firma protegida, detener apply y pedir intervención, nunca añadir un constructor/overload de escape.

Defensa adicional en persistencia: mantener `cancelIfCancelable(orderId, customerId, nextVersion)` pero cambiar su UPDATE a SQL fijo parametrizado, `status = 'PENDING' AND version = :version - 1 AND NOT EXISTS (SELECT 1 FROM checkout_saga s WHERE s.order_id = orders.id)`. `orders` y `checkout_saga` son de ordering. Puede implementarse como query nativa en el repositorio actual; no concatenación. Mantener filtro de propietario y flush. Un UPDATE de cero filas devuelve el conflicto de cancelación existente.

Una creación nueva nunca se hace visible sin SAGA: se insertan en el mismo commit; la asociación no se elimina. Por ello no hay ventana HTTP de “pedido nuevo sin compra”; el predicate de escritura impide cancelar una asociación ya confirmada aunque el lector esté retrasado. No abrir un endpoint que inicie SAGAs sobre pedidos legados ni migrarlos en segundo plano. Un error al consultar progreso no equivale a ausencia: se propaga y revierte, no permite cancelar.

Cancelar no cambia la SAGA, no consume respuestas, no genera `ReleaseStock` ni `RefundPayment`. Las pruebas detienen el avance por control explícito de relays y respuestas contractuales, no con sleep: cancelar en CAPTURING_PAYMENT y después aceptar debe llegar PAID; rechazar debe compensar y llegar REJECTED. También RESERVING_STOCK, ambos pasos de compensación y COMPENSATION_STUCK.

**H7 sigue abierto**: hasta cuándo cancelar y coste del envío; responsables Andrés (atención), Marta (almacén), Jorge (finanzas). Cancelar con devolución sería otro flujo orquestado; no reutilizar el `release` legado para una reserva SAGA ni añadir devolución parcial aquí.

### 5. Retirada mínima completa

Rutas relativas a `src/main/java/com/codeja/master_acdc/`, salvo indicación.

| Retirar | Motivo / destino |
|---|---|
| `ordering/infrastructure/adapters/in/web/OrderConfirmationController.java`, `AuthorizedConfirmOrderUseCase.java` | desaparece la operación, no dejar alias ni 410 propio |
| `ordering/application/ConfirmOrderService.java`, `OrderPaymentPhasesService.java`, sus puertos `ConfirmOrderUseCase`, `ConfirmOrderCommand`, `OrderPaymentPhasesUseCase` | solo confirmación síncrona |
| `ordering/infrastructure/config/ConfirmationConfiguration.java`, `PaymentConfiguration.java`, `TransactionalOrderPaymentPhases.java` y beans `orderPayments`/`orderPaymentPhases` | sin callers productivos |
| `ordering/domain/port/OrderPayments.java`, `PaymentGateway.java`; `ordering/domain/model/PaymentAttempt.java`, `PaymentResult.java` | exclusivos del intento/autorización anterior |
| `ordering/infrastructure/adapters/out/payment/PaymentsAdapter.java`, `PaymentsClient.java`, `PaymentsHttpInterceptor.java`, `PaymentDeclinedResponse.java` | no conservar cliente HTTP solo para un test guardián |
| `ordering/infrastructure/adapters/out/persistence/OrderPaymentJdbcAdapter.java` | sin nuevas escrituras de intentos |
| Métodos `Order.confirm`, `validateConfirmation`, `registerPayment`, `abandonPayment` y sus pruebas exclusivas | conservar `confirmCheckout`, `rejectCheckout` y transiciones restantes |
| `ordering/domain/port/StockReserver.java`, `ordering/domain/model/ReservationOutcome.java`, `ordering/infrastructure/adapters/out/inventory/StockReserverAdapter.java` y bean | crear ya no reserva |
| `InventoryFacade.reserve`, dependencia/constructor de reserva, bean `reserveStockUseCase`, `inventory/application/ReserveStockService.java`, su puerto `ReserveStockUseCase` y `ReservationResult` | cadena síncrona exclusiva, tras adaptar tests no protegidos |
| handlers/imports de errores exclusivos de autorización y reserva síncrona en `OrderExceptionHandler` | conservar errores de precios, cancelación y `OrderNotConfirmableException` usado por 4a |

Conservar `OrderStatus.PAYING`, eventos `OrderPaymentStarted`/`OrderPaymentAbandoned` y mappers/lectores que aceptan historial anterior; no son exclusivos del endpoint. No cambiar contratos `api/events/`, ejemplos ni enums históricos para “limpiar”. Conservar `OrderConfirmation` y origen PENDING ya soportado por 4a.

Conservar `Role.CUSTOMER` y `order:confirm-own`: `openspec/specs/payment-authorizations/spec.md` y la seguridad de payments-service usan ese permiso para su API HTTP propia. No es código exclusivo de `/confirmation`; eliminarlo rompería otra operación y sus guardianes. Se retira solo el decorador de confirmación de ordering.

La ruta retirada usa el 404 estándar de MVC, no `order-not-found`: ya no hay controller ni consulta de propiedad. No añadir un controller de “retirada” ni ampliar un advice de negocio a recursos inexistentes para fabricar un cuerpo; si MVC entrega ProblemDetail, su type es `about:blank`. Los tests aceptan cuerpo estándar ausente y comprueban ese type cuando está presente. El gateway conserva literalmente lo recibido.

Conservar `InventoryFacade.release`, `ReleaseStockUseCase`/servicio, `StockLine`, `OrderCancelledListener`, `ReserveProductStockUseCase`, reserva HTTP directa y todos los participantes Kafka. La fachada recibe solo liberación y TransactionTemplate. La excepción síncrona legada sigue siendo ADR 0016, no una nueva frontera.

### 6. Inventario de tests y fixtures

Las rutas de las filas siguientes son relativas a `src/test/java/com/codeja/master_acdc/`; cada nombre de escenario de los deltas se convierte en `@DisplayName` literal. El manifiesto completo escenario → clase está en `tasks.md`; no usar comparaciones laxas.

No conservar nombres que afirmen efectos retirados. REMOVED contiene únicamente Reason/Migration, nunca escenarios reescritos; si un requisito heredado incluye un escenario ya falso, se retira el requisito y se añaden sus garantías vigentes en ADDED con nombres honestos. La persona puede borrar/renombrar métodos guardianes deliberadamente; la protección se aplica al agente.

| Ficheros | Actuación |
|---|---|
| `ordering/OrderApiCharacterizationIT.java` | PERSONA: retirar el método de errores de pasarela y renombrar creación/precio/confirmación por respuesta/validación/cancelación legada según P1; conservar comparación estricta y los dos DisplayName ligados a specs |
| `identity/SecurityMatrixIT.java`, `SecurityMatrixSupport.java` | PERSONA: 202/Location, ninguna reserva durante creación, matriz retirada y nueva cancelación; fixtures de cancelación sin SAGA |
| `IntegrationTest.java` | PERSONA: quitar spy `PaymentGateway`, conservar `spiedInventory` para release; ya dispone de spies de SAGA/comandos y limpieza de sus tablas |
| `ordering/PaymentsAdapterIT.java` y su línea de `scripts/protected-tests.txt` | PERSONA borra archivo y línea, sin reutilizar sus métodos/DisplayName; garantías vigentes en 4a y brechas concretas en el nuevo IT no protegido de P4 |
| `inventory/.../StockReservationConcurrencyIT.java`, `inventory/.../StockReservationTransactionIT.java` | SIN cambio: inspeccionados, llaman reserva directa HTTP/`ReserveProductStockUseCase`, no `InventoryFacade.reserve`; conservar 30×201, 20×409 y timeout/bloqueos |
| `ordering/OrderPlacementIT.java`, `OrderCancellationIT.java`, `OrderRefundConcurrencyIT.java`, `application/CancelOrderServiceTest.java`, `domain/model/OrderTest.java` | adaptar stock asíncrono y cancelación; PAID ya no gana frente a refund; conservar validaciones y atomicidad legada |
| `ordering/application/CreateOrderServiceTest.java`, nuevo `PrepareOrderServiceTest.java`, `infrastructure/adapters/in/web/OrderControllerTest.java` | total preparado, StartCheckout invocado, 202/Location, pruebas unitarias de cada método público |
| `ordering/OrderCreationBoundaryIT.java`, `infrastructure/adapters/in/web/ConfirmationTransactionBoundaryIT.java` | adaptar el primero y renombrar el segundo a `OrderPreparationTransactionBoundaryIT`: precios/nombres sin transacción, escrituras atómicas y cero autorización; ningún nombre de test afirma llamar a Pagos |
| `ordering/CheckoutPaymentIT.java`, `CatalogCheckoutScenariosIT.java`, `CatalogOutageOrdersIT.java`, `PaymentFailureCheckoutIT.java` | trasladar precios a POST crear y retirar los tests exclusivos de autorización/intentos HTTP; garantías de rechazo/compensación en 4a y pruebas nuevas, sin reciclar nombres falsos |
| `ordering/CheckoutLegacyHttpCompatibilityIT.java`, `CheckoutTimeoutIT.java` | retirar tests no protegidos de compatibilidad temporal y timeout HTTP; nueva aceptación en OrderPlacementIT, ruta retirada en SecurityMatrixSupport. CheckoutTimeoutIT no es un test interno del orquestador |
| `ordering/OrderEventSupport.java`, `OrderEventOutboxIT.java`, `OrderEventOutboxAtomicityIT.java`, `OrderEventOutboxConcurrencyIT.java` | separar `createAccepted`/respuesta de captura/fixture legado; cancelar requiere legado sin SAGA; v1→v2 sin pago-iniciado; rollback real con spies existentes |
| `ordering/OrderCommandETagIT.java`, `OrderMinVersionIT.java`, `OrderEventsKafkaPublicationIT.java` | 202/ETag 1, confirmación por respuesta v2, lectura minVersion 2; conservar idempotencia y entrega |
| `ordering/application/ConfirmOrderServiceTest.java`, `OrderPaymentPhasesServiceTest.java`, `infrastructure/adapters/out/persistence/OrderPaymentJdbcAdapterIT.java` | retirar tests exclusivos de clases eliminadas; garantías de rollback/dedupe en HTTP y 4a, sin desactivar tests |
| `inventory/api/InventoryFacadeIT.java`, `InventoryConcurrencyIT.java`, `InventoryReservationComparisonIT.java` | usar `ReserveCheckoutStockUseCase`/comandos correlacionados para reserva; conservar release legado donde corresponda; comparación pasa a participante, no restaurar fachada |
| `inventory/InventorySynchronousCharacterizationIT.java`, `InventoryStockOutboxIT.java`, `StockEventAtomicityIT.java`, `application/ReserveStockServiceTest.java` | caracterizar release legado y reserva participante; retirar solo unitarios exclusivos del servicio eliminado, conservar todos los escenarios de stock |
| `ordering/CatalogOrderAmountCalculatorIT.java`, `CatalogProductNamesAdapterIT.java`, `OrderApiBaselineIT.java`, `OrderDetailIT.java`, `OrderListingSortIT.java`, `OrderProjection*IT.java`, `OrderRejected*IT.java`, `OrderSummaryProfilingIT.java` | conservar APIs de lectura, WireMock y fixtures directos; cambiar solo helpers si dependen de creación antigua |
| `ordering/CheckoutStartIT.java`, `CheckoutAtomicityIT.java`, `CheckoutCompletedIT.java`, `CheckoutInsufficientStockIT.java`, `CheckoutPaymentDeclinedIT.java`, `CheckoutOrderPersistenceIT.java`, `CheckoutSagaStoreIT.java`, `CheckoutCommand*IT.java`, `CheckoutReplies*IT.java`, `CheckoutCompensationLogIT.java` | conservar pruebas internas de 4a; ids distintos y EUR de fixtures internos no pasan a COP obligatoria |
| `ordering/DailySalesProjectionRunnerIT.java`, `LegacyOrderProjectionPassIT.java`, fixtures de readmodel y tests de contratos/mappers de eventos | las referencias a confirmation de dominio y eventos históricos NO se sustituyen por HTTP ni se eliminan |
| `identity/ApiSecurityIT.java` | actualizar solo creación de pedido en `Pedido autenticado deriva cliente de la cuenta`: precios disponibles y HTTP 202; reserva directa y demás escenarios intactos |
| `identity/AuthFlowIT.java`, `AuthHttpSupport.java`, `AuthSessionVersionScenarios.java`, `PasswordResetFlowIT.java`, `SessionVersionRevocationIT.java`, `CustomerNameRegistrationIT.java` | referencias a 201/confirmation de registro, refresh o password-reset son ajenas: conservar; ejecutar suite completa identity |
| `OpenApiExportIT.java` | reforzar forma 202/Location/ETag y ausencia de path; exportar antes de copiar contrato como PERSONA |
| `gateway/src/test/java/com/codeja/master_acdc/GatewayProxyIT.java` | PERSONA: añadir pruebas de cabeceras/respuesta retirada; producción del gateway solo cambia en `GatewayHttpClientConfiguration` (fila de Gateway) |

Pruebas nuevas: `ordering/CheckoutHttpAtomicityIT`, `CheckoutCancellationIT`, `CheckoutHttpPricingIT` y `CheckoutHttpPaymentContractIT`. La ruta retirada se verifica en la base protegida `SecurityMatrixSupport` con los dos nombres ADDED de authorization, sin duplicar un CheckoutHttpRetirementIT. Reutilizar `CheckoutSupport`/`CheckoutKafka`, Kafka real y respuestas contractuales: no atribuir cobertura del cobro real del servicio ni inventar simulador HTTP de Pagos.

Brechas de P4 comprobadas: `CheckoutCompletedIT` afirma total; `CheckoutCommandOutboxIT` valida contrato/routing y EUR, no COP del nuevo flujo HTTP ni privacidad de cabeceras. `CheckoutPaymentDeclinedIT` comprueba compensación, no ausencia de datos privados en logs; `CheckoutCompensationLogIT` comprueba alertas de atasco, no logs de rechazo. El nuevo IT cubre exactamente las dos brechas con `payload.total` (no amount), COP/clave sagaId y captura de logs sin exigir mensajes nuevos.

PERSONA elimina obligatoriamente el bloque `shop.payments.*` de producción, su override de test y el bean `paymentUrl` de `TestcontainersConfiguration`, con contenido exacto en P8; WireMock/Catálogo siguen intactos.

### 7. Inventario de specs, documentos, API y gateway

| Ubicación | Qué ocurre |
|---|---|
| `openspec/specs/ordering`, `order-payment`, `authorization`, `inventory`, `order-event-history` | MODIFIED conserva escenarios que siguen siendo honestos; requisitos con garantías/nombres obsoletos se retiran sin escenarios en REMOVED y sus sustitutos se especifican en ADDED |
| `openspec/specs/gateway-edge` | escenarios antiguos con destinos simulados 201 siguen siendo válidos para un proxy transparente; ADDED prueba 202, retirada y compresión negociada entre cliente y servicio |
| `openspec/specs/payment-authorizations`, `catalog-service-integration`, `api-contracts`, `order-events-contract`, `order-read-models`, `daily-sales`, `product-sales-view`, `stock-level-events` | sin delta: API propia de pagos, lectura de precios, exportación, eventos y proyecciones no cambian; no reescribir ejemplos históricos por parecerse a la API retirada |
| `openspec/changes/add-checkout-orchestrator/specs/checkout-orchestration/spec.md` | base predecesora: MODIFIED de inicio y REMOVED de compatibilidad temporal solo con Reason/Migration. Sus tests se retiran; 202 y ruta retirada quedan cubiertos en ordering/authorization. No editar ni sincronizar 4a; persona consolida 4a→4b |
| `openspec/changes/handle-stock-shortage-after-payment/**`, otros changes y archivo | intactos; no rediseñar su cancelación ni mezclarlos con este delta |
| `api/openapi.yaml` | PERSONA: copia del contrato generado, sin path de confirmation y con 202/Location; conservar schemas y REQUIRED |
| `api/oasdiff-accepted.txt` | no existe todavía: PERSONA crea aceptación acotada de retirada del path y retirada de respuesta 201; no comodines |
| `api/events/**`, `catalog-service/api/openapi.yaml`, `payments-service/api/openapi.yaml` | sin cambios; autorización propia de Pagos sigue vigente |
| `docs/architecture/workspace.dsl` | sustituir dos vistas dinámicas manteniendo claves; retirar relaciones de reserva en memoria y autorización HTTP; precios al crear, Kafka ya modelado |
| `docs/architecture/diagrams/**` | regenerar por export, nunca edición manual |
| `docs/domain/context-map.md`, `AGENTS.md` | PERSONA: actualizar reservas/precios/puertos retirados y guía de checkout con texto exacto de tasks |
| `docs/domain/glossary.md`, `docs/events.md`, `docs/caching.md` | actualizar terminología actual, flujo POST y prohibición de decidir con cache; conservar datos históricos |
| `docs/domain/event-storming.md`, `docs/domain/board/*` | transcripción histórica: no rehacer tablero ni cerrar hotspots; añadir solo nota posterior que enlace ADR 0021 y 4b |
| `docs/adr/0012*`, `0013*`, `0014*`, `0015*`, `0016*`, `0017*`, `0018*`, `0020*`, `0021*`, `docs/adr/README.md` | preservar decisiones/evidencias históricas; ADR 0021 ya autoriza el cambio, no hace falta editarlos |
| `docs/lab-s06.md`, `lab-s12.md`, `lab-s16.md`, `lab-s17.md`, `lab-s18.md`, `lab-s20.md`, `lab-s21.md`, `lab-s24.md` | relatos históricos, no cambiar sus resultados ni diagramas originales; nota de supersesión en documentación actual |
| `docs/lab-s22-enunciado.md` | fuente de la decisión, intacta; registrar resultado futuro en `docs/lab-s22.md`, sin declarar tests todavía ejecutados |
| `docs/evidencias/**` (incluido `s16-matriz-confirmacion.patch`), sesiones y logs | evidencias, no editar ni limpiar coincidencias históricas |
| Gateway: `GatewayRoutes.java`, `GatewaySecurity.java`, filtros y `application.yaml` | solo desactivar la compresión transparente del cliente del proxy (`GatewayHttpClientConfiguration`): Spring Framework 7 añade `Accept-Encoding` y descomprime por defecto, lo que cambia el ETag del servicio a `--gzip`; rutas, seguridad, filtros y configuración sin cambios; ruta agrupada ya reenvía 202 y retirada; autorización sigue en ordering |

### Reglas de arquitectura

- ADR 0013: no nuevos contextos ni shared kernel; `application` solo Java/application/domain y `pricing.domain.model` solo desde infraestructura.
- ADR 0014 y 0021: ningún efecto de checkout en memoria hacia Inventario ni HTTP hacia Pagos; solo outbox/comandos/respuestas. `inventory` nunca depende de `ordering`.
- ADR 0016: única llamada `ordering → inventory.api.InventoryFacade` restante para liberación legada, desde infraestructura; mantener la concesión existente de `StockLine`, sin extenderla.
- ADR 0018: cancelación usa puertos de escritura propios, nunca `OrderDetailsQuery`/Mongo; consultas mantienen su aislamiento.
- ArchUnit existente: `domain_is_free_of_frameworks`, `application_only_depends_on_java_domain_and_application`, `modules_are_free_of_cycles`, `modules_only_use_the_published_api_of_other_modules`, `adapters_do_not_know_each_other`, `inbound_adapters_do_not_use_outbound_ports`, `core_does_not_depend_on_http_clients`, reglas Kafka/checkout, `ContextMapTest` y `TableOwnershipTest`. Ninguna tabla o puerto entre contextos nuevo.
- No editar reglas ni baselines para pasar. Los nombres retirados como strings en `OrderingReadModelArchitectureTest` no rompen compilación; se pueden conservar. No añadir supresiones (la supresión preexistente de la matriz no se amplía).

## Risks / Trade-offs

- [Precios disponibles obligatorios] → creación ya no funciona con Catálogo caído; delta explícito y 503 acotado, lecturas intactas.
- [202 no implica compra completada] → Location y minVersion existentes; no prometer nueva vista de cliente ni read-your-writes inmediato.
- [Sin job de timeouts aún] → un participante sin respuesta puede dejar PENDING indefinidamente; limitación conocida hasta change 5, no permitir cancelar para “desatascar”.
- [Cancelación PAID bloqueada] → decisión humana explícita; tampoco liberar stock legado pagado sin devolución. `/refund` sigue siendo deuda separada.
- [Heterogeneidad de pedidos anteriores] → solo PENDING sin SAGA conserva cancelación; no convertir ni confirmar por una ruta alternativa.
- [Tests guardianes impiden retirar tipos] → PERSONA adapta base/matriz y borra PaymentsAdapterIT/su línea antes o junto al retiro; el agente se detiene hasta disponer de esos cambios. Nunca mantener overloads/beans exclusivos para compilarlos.
- [Importe extremadamente grande] → respetar validación de StartCheckout y límites actuales del cálculo; test de rollback, no truncar/redondear para ajustarlo.
- [Rollback de despliegue] → no reactivar autorización HTTP sobre pedidos con SAGA; podría duplicar cobros.

## Migration Plan

1. Revisar y aprobar esta propuesta; PERSONA aplica cambios protegidos coordinados de tasks. No requiere nuevas tablas, imágenes, grupos, brokers ni dependencias.
2. Mantener participantes y consumidores compatibles de 4a; actualizar clientes para crear/consultar. Desplegar corte de API de ordering como cambio incompatible aceptado, no convivir creadores antiguos que aún reservan en memoria con el nuevo flujo.
3. Preservar pedidos/eventos/columnas anteriores; ningún backfill de SAGA. Dejar PENDING legados cancelables y no darles un pago nuevo.
4. Ejecutar tests remotos, todos los IT ordering/identity/inventory y exportación; PERSONA copia OpenAPI y acepta solo las incompatibilidades acordadas. Harness ejecuta Verify --fast; persona --full.
5. Si hay que retroceder, pausar nuevas compras y drenar/reconciliar las SAGAs antes de plantear rollback de aplicación; mantener datos/outboxes y consumidores compatibles. No borrar progreso ni volver a cobrar por HTTP para completar una compra existente.
