# Design

## Context

Motivación: [proposal.md](proposal.md). Contratos de aceptación: [checkout-orchestration](specs/checkout-orchestration/spec.md) y [order-event-publication](specs/order-event-publication/spec.md).

Referencias leídas: enunciado S22 completo, adaptaciones y lección 2; ADR 0021; `docs/events.md` completo; ADR 0012–0014 y mapa de contextos; glosario, hotspots y `docs/architecture/workspace.dsl`. Las decisiones de esta propuesta fueron confirmadas por Oscar antes de escribir diseño y tareas.

### Estado observado y superficie de cambio

Rutas de producción relativas a `src/main/java/com/codeja/master_acdc/`:

| Pieza | Observación y consecuencia |
|---|---|
| `ordering/domain/checkout/CheckoutSaga`, `CheckoutSnapshot`, `CheckoutCommand`, `CheckoutReply` | Ya implementan las transiciones, compensaciones y cobro tardío. El snapshot incluye datos, cuatro duraciones y progreso; no incluye versión técnica. No modificar este dominio. |
| `ordering/application/CreateOrderService` | Reserva síncronamente antes de guardar. No usarlo para preparar compras orquestadas ni conectarle StartCheckout en 4a. |
| `ConfirmOrderService`, `OrderPaymentPhasesService` | Autorización HTTP fuera de transacción y fases PENDING → PAYING → PAID. Conservarlas. |
| `CancelOrderService`, `adapters/out/inventory/OrderCancelledListener` | Cancelación y liberación síncrona. No reutilizarlas para rechazar: liberarían dos veces. |
| `ordering/domain/model/Order`, `OrderStatus` | REJECTED ya existe en el enum, pero no hay rechazo del agregado ni confirmación directa desde PENDING. |
| `ordering/domain/event/OrderConfirmed` | Tiene cinco componentes y no guarda origen; los dos mappers fijan PAYING. Debe expresar ambos orígenes reales sin fabricar eventos de intento. |
| `adapters/out/events/OrderEventsAdapter` | Inserta historial y sobre en `outbox_event`; switch sellado sin default. Añadir OrderRejected y conservar su único puerto `PublishOrderEvents`. |
| `adapters/out/messaging/OutboxKafkaRelay` | Publica un topic, clave orderId y orden aggregateVersion; no sirve sin cambios para comandos a dos destinos. Mantenerlo intacto. |
| `adapters/in/messaging/KafkaConsumerFailureHandling`, `KafkaConsumerFailurePolicy` | Política común reutilizable dentro del mismo adaptador. Reconoce `TransientDataAccessException`, pero solo conoce el veneno de proyecciones; completar clasificación y ciclo de vida para checkout. |
| `adapters/out/messaging/OrderEventsDeadLetters` | Recoverer protegido que ya resuelve `<topic>-dlt`, confirma envío y serializa bytes/objetos. Reutilizar desde config sin editarlo. |
| `inventory` | Participante real por Kafka, reserva durable y `inventory_checkout_outbox`; no importar sus adaptadores desde ordering. |
| `src/test/.../IntegrationTest`, `IntegrationTestBeans`, `SchemaIT` | Limpieza espera grupos actuales, no checkout-orchestrator; respuestas se declaran solo en tests; SchemaIT exige V18. Trabajo PERSONA previo. |

Los contratos de rechazo y consumidores preparados están en el change aplicado `define-checkout-messaging-contracts`, aunque aún no se hayan sincronizado a specs principales. Aquí solo cambia la publicación en `order-event-publication`; no reabrir sus deltas ni repetir cambios en esquemas. `checkout-saga` sigue siendo dueño de la máquina; la nueva capability es dueña de su integración transaccional.

`CheckoutMessagingContractDocumentationTest` todavía exige frases de «no declarar topics» y cabeceras de productores/grupos futuros. Actualizar esas comprobaciones al activar el orquestador: sustituirlas por aserciones de declaraciones, grupo y política efectivos, no mantener documentación falsa para que pase el test. Conservar contratos, retención, inventario y traducción; no editar el change previo.

## Goals / Non-Goals

**Goals:**
- Hacer durable la decisión y su entrega, sin estado de coordinación oculto en Spring, Kafka o memoria.
- Conservar atómicamente efectos locales y mensajes usando los adaptadores existentes donde encajan.
- Exponer resultados de aplicación, no agregados, a los adaptadores de entrada.

**Non-Goals:**
- No motor genérico de workflows, nueva librería, módulo compartido ni cambio de frontera de dominio.
- No garantías exactly-once, deduplicación económica en ordering ni tabla inbox adicional.
- No activar compras orquestadas desde HTTP hasta introducir el bloqueo semántico en 4b.
- La búsqueda de atascadas se difiere a change 6: su contrato de consulta, paginación y autorización pertenece a la vista de soporte. No ampliar ahora CheckoutSagaStore con una consulta sin caller; anotación expresa solicitada por Oscar.

## Decisions

### 1. Persistencia: snapshot completo, no esquema ilustrativo incompleto

V19: `src/main/resources/db/migration/V19__checkout_orchestrator.sql`. Dos tablas nuevas, ambas de ordering. No alterar V18, tablas existentes ni datos históricos.

`checkout_saga`:

| Columna | Tipo / contrato |
|---|---|
| `id` | UUID PK, sagaId recibido |
| `order_id` | UUID NOT NULL, FK a orders(id), UNIQUE `uq_checkout_saga_order_id` |
| `lines` | JSONB NOT NULL, array no vacío de productId/quantity |
| `total`, `currency` | NUMERIC(19,2) NOT NULL CHECK total >= 0; CHAR(3) NOT NULL con patrón mayúsculas |
| `policy` | JSONB NOT NULL, objeto con reservationTimeout/paymentTimeout/refundTimeout/releaseTimeout como duraciones ISO-8601 |
| `state` | TEXT NOT NULL, siete estados de CheckoutState |
| `deadline` | TIMESTAMPTZ nullable, preparado para change 5 |
| `retries` | INTEGER NOT NULL, CHECK entre 0 y 3 |
| `reason` | TEXT nullable, cinco CheckoutFailureReason |
| `compensation_step` | TEXT nullable, REFUND_PAYMENT o RELEASE_STOCK |
| `payment_requested` | BOOLEAN NOT NULL |
| `version` | INTEGER NOT NULL CHECK version >= 1, separada del snapshot |
| `created_at`, `updated_at` | TIMESTAMPTZ NOT NULL, inicialización now(); updated_at cambia al guardar |

Índice parcial `checkout_saga_deadline` sobre deadline donde no es null. No implementar `findOverdue`, scheduler ni locks de selección de vencidos en 4a.

Adaptador JDBC `CheckoutSagaStoreAdapter` y mapper `CheckoutSagaPersistenceMapper`, en `ordering.infrastructure.adapters.out.persistence`. Mapper final, estático, package-private, con test sin Spring; solo el adaptador reconstruye mediante `CheckoutSaga.restore`. Serializar formas propias de persistencia, no usar Jackson en el dominio. No reconstruir líneas o política leyendo otras tablas.

Puerto `ordering.domain.port.CheckoutSagaStore`:
- `load(sagaId)` devuelve Optional del agregado y versión esperada mediante un record anidado.
- `loadByOrderId(orderId)` permite detectar el conflicto de identidad del inicio; es necesario ahora para la idempotencia, no una consulta de soporte.
- `save(saga, expectedVersion)` inserta cuando expectedVersion = 0 y asigna 1; en actualizaciones hace CAS `WHERE id = ? AND version = ?`, incrementando exactamente uno. Devuelve la nueva versión.

Un insert usa `ON CONFLICT DO NOTHING`: si otra transacción ganó la identidad/único por pedido, no continuar en una transacción abortada. Cero filas en insert o CAS lanza `ObjectOptimisticLockingFailureException(CheckoutSaga.class, sagaId)`. No se toca una SAGA distinta ni se hace upsert que la sustituya. Una repetición posterior carga y decide compatibilidad; no hay bucle de reintentos interno.

Guardar columnas de progreso sin sobrescribir datos inmutables. Una respuesta sin cambios ni comandos puede terminar sin guardar. Si hay comandos aunque el snapshot no cambie —cobro tardío— hacer CAS antes de encolarlos: el progreso igual no equivale a operación sin efectos.

Alternativa descartada: persistir solo state/total/deadline, o recalcular datos al recargar. Perdería política, motivo, paso atascado y paymentRequested, cambiando decisiones tras restaurar.

### 2. Outbox propio y relay por SAGA

Decisión de Oscar: `checkout_command_outbox` separado de `outbox_event`.

Columnas: `id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY`, `saga_id UUID NOT NULL REFERENCES checkout_saga(id)`, `event_id UUID NOT NULL UNIQUE`, `occurred_at TIMESTAMPTZ NOT NULL`, `topic TEXT NOT NULL`, `message JSONB NOT NULL`, `published_at TIMESTAMPTZ NULL`. CHECK topic limitado a `inventory.checkout-commands` y `payments.checkout-commands`; índice parcial `idx_checkout_command_outbox_pending` sobre `(saga_id, id)` donde published_at es null.

`EnqueueCheckoutCommands` en domain.port y `CheckoutCommandOutboxAdapter` en out.persistence. Recibe solo comandos remotos; mapper dedicado `CheckoutCommandMessageMapper` construye sobre v1 y destino mediante switch exhaustivo. eventId y occurredAt se generan al insertar, una vez, nunca en el relay.

Validar importe antes de insertar la SAGA para evitar el redondeo implícito de NUMERIC, y repetir la validación contractual al construir CapturePayment. Usar comprobación exacta de rango y fracción significativa, no `setScale` con redondeo; 25.3000 es compatible. La comparación idempotente de totales usa valor numérico, no la escala de BigDecimal. La moneda sale de Currency y debe respetar el patrón contractual. No cambiar CheckoutData para imponer límites de transporte.

`CheckoutCommandKafkaRelay` en out.messaging copia el patrón de OutboxKafkaRelay: lote máximo 100, transacción y lock durante envío, selección `published_at IS NULL`, `NOT EXISTS` de una fila anterior pendiente con la misma saga, orden saga_id/id y `FOR UPDATE SKIP LOCKED`. Envía al topic persistido con sagaId textual, espera ACK y marca dentro de la misma transacción. Como máximo un comando por saga en cada pasada. El CAS de la SAGA serializa la inserción de sus comandos; no hay secuencia separada ni mezcla con aggregateVersion.

`ScheduledCheckoutCommandRelay` dispara pasadas; config suministra ProducerFactory y TransactionTemplate. Reutilizar las propiedades seguras del productor existente y calificar el bean, sin nuevos @Primary.

Alternativa descartada: reutilizar outbox_event. Es un historial append-only con payload interno, versión de pedido, lectores legados y relay a un topic con orderId. Introducir comandos exigiría discriminar todos esos lectores y cambiar semántica/clave/destinos; no ahorra un cambio completo y seguro.

### 3. Casos de uso y límites transaccionales

Puertos de entrada `StartCheckoutUseCase`, `HandleCheckoutReplyUseCase`, solicitud `StartCheckoutCommand(sagaId, orderId, total, currency)` y resultado inmutable `CheckoutDetail` en application.port. El resultado agrupa identidad y progreso sin superar cinco componentes; no expone CheckoutSaga. Implementaciones `StartCheckoutService` y `HandleCheckoutReplyService` sin frameworks.

`CheckoutConfiguration` ensambla los casos de uso con decoradores de transacción nombrados en config y TransactionTemplate, propagación REQUIRED. Puede unirse a la futura transacción de creación de 4b; nunca abre Kafka ni HTTP dentro de ella. Config no decide estados ni implementa puertos de salida mediante lambdas.

Inicio:
1. Validar identificadores e importe; cargar por sagaId y, si procede, por orderId.
2. Si existe, verificar pedido/líneas/importe/moneda y devolver progreso sin exigir que siga PENDING. Comparar líneas por producto/cantidad, no por orden de colección. No comparar la política actual con la persistida para invalidar un inicio repetido.
3. Si no existe, cargar el pedido con el puerto propio de ordering y alcance interno Global; validar PENDING, tomar líneas y usar CheckoutPolicy/Clock inyectados.
4. `CheckoutSaga.place`; insertar SAGA, extraer y encolar ReserveStock; devolver resultado. No modificar el pedido, consultar catálogo o llamar a StockReserver.

Respuesta:
1. Cargar por sagaId o lanzar `CheckoutSagaNotFoundException`.
2. Aplicar el `on` correspondiente mediante switch exhaustivo sobre CheckoutReply y Clock.instant().
3. Extraer comandos; si hay progreso o efectos nuevos, guardar por CAS. Un guard ignorado sin efectos no consume versión.
4. Procesar ConfirmOrder/RejectOrder y publicar sus eventos; encolar comandos remotos; registrar solicitud de alerta tras commit. Todo dentro de la transacción exterior.
5. Un fallo descarta la instancia mutada y propaga la excepción; el siguiente intento vuelve a cargar. No capturar excepciones genéricas ni traducir un fallo de almacenamiento a mensaje inválido.

Una pequeña clase de aplicación `CheckoutCommandProcessor` comparte el switch de comandos entre los dos servicios. Depende de OrderRepository, PublishOrderEvents, EnqueueCheckoutCommands y ReportCheckoutCompensationStuck; recibe la SAGA y el instante. Evita duplicar el switch y constructores de más de cinco parámetros; no es un bus ni otro caso de uso. Los servicios dependen del store, ese procesador, Clock y, para inicio, política y repositorio.

### 4. Efectos locales y contrato del pedido

Añadir métodos de negocio a `Order` para confirmar el checkout desde PENDING y rechazar desde PENDING. Cada uno incrementa una sola versión y crea su evento en el agregado. El servicio nunca fija estados ni crea eventos. Mantener `confirm`, `registerPayment`, `abandonPayment`, cancelación y reembolso con sus reglas actuales.

ConfirmOrder toma fixedAmount de `saga.total()`, no de OrderPayments ni catálogo; no invoca ConfirmOrderService ni crea OrderPaymentStarted. Para guardar la transición usar un método condicional de OrderRepository que compare la versión anterior; su adaptador actualiza estado/versión sin reemplazar líneas y lanza conflicto optimista si no afecta una fila. No utilizar saveAndFlush como escritura ciega. La SAGA se guarda primero, antes de efectos del pedido, manteniendo orden de locks consistente.

Para expresar origen real sin exceder cinco parámetros, agrupar importe/origen en un value object `OrderConfirmation` del dominio y sustituir el componente fixedAmount de `OrderConfirmed` por ese valor. Actualizar sus consumidores y fixtures explícitamente, sin constructores ni sobrecargas legacy. Mantener la representación nullable del importe histórico donde ya se permite; el productor sigue rechazando una confirmación sin importe. Ambos mappers leen el origen y monto del valor: PENDING en checkout, PAYING en registerPayment.

Añadir `OrderRejected` a OrderEvent. Agrupar sagaId y motivo en un record de rechazo, manteniendo cinco componentes en el evento junto con orderId, líneas, versión y fecha. Motivo solo en snapshot y evento; no añadir campo a Order ni columna a orders, ni alterar la firma de restore para un dato que no almacena. Origen PENDING, destino REJECTED; líneas completas y payload.sagaId/reason según el esquema ya publicado.

Actualizar exhaustivamente `OrderEventsAdapter`, `OrderEventMapper` y `OrderIntegrationEventMapper`; `OrderEventsAdapter` no publica un evento Spring de cancelación para este rechazo. Revisar también todos los switches sobre OrderEvent fuera de esos archivos. No ampliar `OrderProjectionPayloadMapper`: la pasada legada solo consume filas con message null y todos los rechazos nuevos llevan message; las proyecciones de Kafka ya reconocen OrderRejected. No fabricar rechazos históricos sin contrato.

Callers afectados por el valor de confirmación: Order, sus tests, OrderPaymentPhasesServiceTest, OrderEventMapperTest, OrderIntegrationEventMapperTest, OrderEventsAdapterTest y el inventario real de OrderEventsContractTest. Añadir el séptimo evento a ese inventario y probar ambos orígenes contra el esquema existente. No modificar esquemas ni aceptar supuestos de compatibilidad mediante overloads; si aparece una firma usada por un guardián protegido, detenerse.

### 5. Frontera Kafka y política de fallos reutilizada

`CheckoutRepliesListener` en adapters.in.messaging solo valida/traduce con `CheckoutReplyKafkaMapper` y llama a HandleCheckoutReplyUseCase. DTO propio, sin compartir clases Java de participantes ni confiar en type headers. Grupo `checkout-orchestrator`, container id `checkoutRepliesListener`, factory propio `checkoutRepliesContainerFactory`; no cambiar el deserializador global de proyecciones.

Validar eventId, type exacto, version numérica integral 1, occurredAt con zona, sagaId UUID, payload objeto y clave UUID textual coherente. StockRejected exige uno de los tres motivos; admitir campos adicionales. Tabla del mapper:

| Externo | Dominio |
|---|---|
| StockRejected / INSUFFICIENT_STOCK | StockRejected / INSUFFICIENT_STOCK |
| StockRejected / UNKNOWN_PRODUCT | StockRejected / UNKNOWN_PRODUCT |
| StockRejected / RESERVATION_CANCELLED | StockRejected / INVENTORY_TIMEOUT |
| Otras cinco respuestas | Record de CheckoutReply correspondiente |

Un mensaje inválido produce `CheckoutReplyRejectedException` de aplicación; una SAGA ausente produce el rechazo explícito anterior. La política los clasifica como veneno. No usar OrderProjectionRejectedException para errores ajenos a proyecciones ni declarar veneno todos los errores de dominio. Anomalía de SAGA inexistente: DLT inmediato; un comando solo puede publicarse después del commit que creó su SAGA.

Reutilizar dentro de ordering KafkaConsumerFailurePolicy y KafkaConsumerFailureHandling, con extensión mínima para esos rechazos y limpieza del presupuesto tras éxito, recuperación, pérdida/revocación de asignación y cierre. Conectar los callbacks de ciclo de vida en el nuevo factory; no copiar la política desde Inventario ni importar sus clases. Mantener los callers existentes y cubrir cualquier cambio compartido con sus tests de regresión.

Config conecta al recoverer existente `OrderEventsDeadLetters.recoverer(...)`, cuyo destino ya depende del topic de origen. No editar `OrderEventsDeadLetters.java` ni `OrderProjectionsConsumerConfiguration.java`.

Inventario completo de fallos, sin ampliaciones genéricas:
- Veneno común: las seis clases fatales de Spring Kafka enumeradas en docs/events.md, más los rechazos explícitos de proyección/checkout.
- Infraestructura: TransientDataAccessException, RecoverableDataAccessException, DataAccessResourceFailureException, CannotCreateTransactionException, MongoSocketException, MongoTimeoutException y RetriableException.
- Recorrer causas con set de identidad; veneno prevalece, no inspeccionar suppressed ni texto.
- Esperas transitorias 500/1000/2000/4000/8000/16000/30000 ms, continuar a 30000 sin agotar ni reiniciar inesperadas.
- Presupuesto por grupo/topic/partición/offset; inesperadas 100/200/400 ms, cuarta ejecución fallida al DLT.
- DLT con bytes/objetos, cabeceras y misma partición; ACK obligatorio. Si falla el DLT, conservar presupuesto agotado y reintentar recuperación sin avanzar offset.

La excepción elegida del store, `ObjectOptimisticLockingFailureException`, hereda de OptimisticLockingFailureException → ConcurrencyFailureException → TransientDataAccessException: debe clasificarse como infraestructura sin añadir una excepción amplia. Verificar la jerarquía y decisión concretas con la dependencia instalada y tests, incluidos envoltorios. No convertirla a IllegalStateException sin causa ni a un rechazo de mensaje.

### 6. Alerta tras commit, sin nueva persistencia

Puerto `ReportCheckoutCompensationStuck` y record inmutable de aviso `(sagaId, orderId, step, retries)` en domain.port. El procesador completa esos datos desde la SAGA, ya que AlertCompensationStuck solo incluye sagaId/paso.

Adaptador `CheckoutCompensationLogAdapter` en adapters.out.observability: registra un callback de transacción y escribe SLF4J ERROR estructurado solo en afterCommit, campos sagaId/orderId/step/retries. No emitir logs de payload, datos personales o credenciales. Invocarlo fuera de una transacción es un error de ensamblaje, no un motivo para emitir prematuramente.

Decisión explícita de Oscar, que reemplaza para esta entrega la aspiración de «alerta durable» del diseño previo: no outbox de alertas, métrica ni tabla nueva. El snapshot COMPENSATION_STUCK es durable; el log puede perderse entre commit y ejecución del callback. No se promete entrega garantizada del log.

En 4a no hay entrada que agote timeouts. Probar el adaptador y enrutado del comando con fixtures de progreso/eventos de dominio en tests, sin añadir un caso de uso de timeout para alcanzarlo. El disparo productivo llegará en change 5.

### 7. Tareas PERSONA: contenido exacto y orden de desbloqueo

No son permisos de edición para el agente. Durante implementación, PERSONA aplica estos cambios o abre una ventana acotada antes de que el agente toque sus rutas. Las tablas y relaciones requieren primero el mapa (ADR 0013/0014, modificado para checkout por ADR 0021).

**P1 — `docs/domain/context-map.md`:** insertar tras «Participante de Inventario del checkout»:

> **Orquestador de checkout (lab S22, ADR 0021):** `ordering` es dueño de `checkout_saga` (snapshot completo, plazo y versión optimista, una SAGA por pedido) y de `checkout_command_outbox` (comandos remotos con clave `sagaId`, separado de `outbox_event`). Ningún otro contexto accede a estas tablas. Ordering consume `ordering.checkout-replies` con `checkout-orchestrator`; confirma y rechaza localmente en la misma transacción que guarda la SAGA y sus comandos. El inicio HTTP y la reserva síncrona actuales se conservan hasta el change 4b.

En filas 2b y 5b, retirar `(futuro)` de los dos adaptadores de ordering y sustituir estado por `✅ participantes y orquestador internos (ADR 0021); conexión HTTP pendiente del change 4b`. Conservar fila 2 y fila 5 síncronas. En «Se integra por» de ambas filas añadir `comandos por checkout_command_outbox; ordering declara respuestas y DLT`. No añadir puertos Java entre contextos.

**P2 — `src/test/java/com/codeja/master_acdc/architecture/TableOwnershipTest.java`:** añadir a OWNER, sin DEBT nuevo:

```java
Map.entry("checkout_saga", "ordering"),
Map.entry("checkout_command_outbox", "ordering"),
```

**P3 — `src/test/java/com/codeja/master_acdc/SchemaIT.java`:** cambiar únicamente la expectativa de versión actual de `"18"` a `"19"`; conservar migración desde cero, comprobaciones de éxito y validación JPA.

**P4 — `src/test/java/com/codeja/master_acdc/IntegrationTestBeans.java`:** retirar el bean test-only `checkoutRepliesTopic` cuando lo sustituya el de producción, evitando duplicación de nombre. Añadir únicamente el topic de Pagos necesario para los IT sin proceso payments-service:

```java
@Bean
NewTopic paymentsCheckoutCommandsTopic() {
  return TopicBuilder.name("payments.checkout-commands")
      .partitions(6).replicas(1)
      .config("retention.ms", "604800000")
      .config("retention.bytes", "-1")
      .config("cleanup.policy", "delete")
      .build();
}
```

No consumidor ni participante fake de Pagos en el contexto común. La producción sigue declarando ese topic desde payments-service.

**P5 — `src/test/java/com/codeja/master_acdc/IntegrationTest.java`:**
- Añadir `checkout_saga` y `checkout_command_outbox` a TRUNCATE_DOMAIN, manteniendo el resto:

```sql
TRUNCATE TABLE checkout_command_outbox, checkout_saga, customers, inventory_checkout_outbox, inventory_stock_outbox, order_lines, orders, outbox_event, password_reset_token, refresh_token, stock, stock_reservation, user_account
RESTART IDENTITY CASCADE
```

- Añadir el grupo de respuestas a la suma actual de projectionLag:

```java
+ consumerLag(admin, "ordering.checkout-replies", List.of("checkout-orchestrator"))
```

- Antes de truncar, drenar los dos outboxes de checkout mediante sus relays reales y esperar los grupos Inventario/orquestador hasta punto fijo: ambos outboxes sin pendientes y lag conjunto cero. Repetir porque consumir una respuesta puede producir otro comando. Mantener las esperas actuales de proyecciones y no exigir cero lag a payments-checkout, que no existe en estos IT.
- Inyectar los dos relays reales para ese drenaje. Añadir a la base, no a subclases, estos spies de puertos reales para barrera de concurrencia e inyección de fallos:

```java
@MockitoSpyBean protected CheckoutSagaStore spiedCheckoutSagas;
@MockitoSpyBean protected EnqueueCheckoutCommands spiedCheckoutCommands;
```

- Reutilizar spiedOrders, spiedOrderEvents y spiedClock. Ninguna subclase añade propiedades, perfiles, imports, mocks o contenedores. Añadir comprobaciones a `IntegrationTestInfrastructureIT` es también tarea PERSONA: verificar limpieza de las dos tablas y ausencia de mensajes atrasados que muten fixtures posteriores, sin debilitar sus aserciones anteriores.

**P6 — `src/main/resources/application.properties`:** añadir este bloque, sin cambiar productor, deserializador global, seguridad ni timeouts HTTP:

```properties
# Lab S22, orquestador interno: los plazos se persisten; no hay job de vencimientos en 4a.
shop.checkout.reservation-timeout=PT10S
shop.checkout.payment-timeout=PT30S
shop.checkout.refund-timeout=PT30S
shop.checkout.release-timeout=PT10S
shop.checkout-command-relay.initial-delay=PT10S
shop.checkout-command-relay.poll-delay=PT1S
```

**ADR:** no hace falta editar ADR 0021: ya autoriza persistencia V19, atomicidad, comandos por outbox y efectos locales. Registrar aquí y en docs/events.md la elección del outbox y la observabilidad. Si implementar exige cambiar esa decisión o cualquier protegido no listado, detenerse y consultar; no ampliar permisos por inferencia.

### 8. Verificación y trazabilidad de aceptación

Todo escenario nuevo tiene @DisplayName exacto de una línea, máximo 80 caracteres, y cada requisito menos de 500 caracteres. Mantener nombres heredados del MODIFIED.

Unitarios sin Spring: StartCheckoutServiceTest, HandleCheckoutReplyServiceTest, CheckoutCommandProcessorTest; tests de Order y valores/eventos; mappers de persistencia, comandos/respuestas y eventos; política/manejador de fallos. AssertJ sobre resultado, snapshot y comandos completos, nunca solo «no lanza». Clock fijo; no sleeps para vencimientos.

IT extienden IntegrationTest sin configuración propia. Datos después de limpiar: fixture de ordering que construye Order.place, guarda/publica por los puertos reales en una transacción, sin llamar a CreateOrderService ni reservar. Inventario procesa mensajes con su listener, repositorio y relay reales. Un helper Kafka de tests de ordering publica respuestas de Pagos v1 y captura comandos por sagaId; no importar helpers package-private de Inventario ni introducir un consumidor de Pagos en producción.

Clases propuestas:
- `CheckoutCompletedIT`, `CheckoutInsufficientStockIT`, `CheckoutPaymentDeclinedIT`: un camino por clase. Aserciones de SAGA/pedido, stock real, comandos y sobre de evento; la última observa PENDING antes de liberar y REJECTED después.
- `CheckoutStartIT`, `CheckoutSagaStoreIT`: unicidad, relectura completa, inicios compatibles/incompatibles, valores frontera y snapshot sin comandos; parametrizar todos los estados.
- `CheckoutAtomicityIT`: fallos en store, escritura de pedido, PublishOrderEvents y EnqueueCheckoutCommands; rollback real y reintento posterior. Inyectar en puertos reales mediante spies comunes, nunca simular resultados de consultas de BD.
- `CheckoutRepliesIT`: duplicados, reserva tardía, cobro tardío y SAGA inexistente. Para estados solo alcanzables por timeout, persistir fixtures de estado con adaptador real; no ejecutar un timeout productivo.
- `CheckoutReplyConcurrencyIT`: barrera en load del spy que delega al store real; dos llamadas en hilos/transacciones distintos cargan la misma versión antes de guardar. Una gana y otra obtiene ObjectOptimisticLockingFailureException. Reenviar la respuesta perdedora por Kafka; verificar un solo CapturePayment, progreso correcto y ningún DLT de esa saga. Además una colisión real durante el procesamiento Kafka prueba reentrega automática del listener sin DLT.
- `CheckoutCommandRelayIT`: topic/clave/contrato, dos relays, orden por saga, caída/envío no confirmado y fallo del marcado después de ACK; conservar eventId y occurredAt.
- `CheckoutRepliesDeadLetterIT`: veneno, ausencia de SAGA, infraestructura persistente, inesperadas intercaladas y DLT no confirmado. Filtrar cada lectura por topic y sagaId; no contar el DLT global.
- `CheckoutCompensationLogAdapterTest`/`CheckoutCompensationLogIT`: campos ERROR y afterCommit/rollback sobre transacciones reales. No prometer haber probado agotamiento de timeouts.

La concurrencia se fuerza por llamadas de caso de uso porque una partición Kafka serializa la misma clave; dos mensajes consecutivos de igual sagaId no prueban optimistic locking por sí solos. El segundo tramo Kafka debe consumir la excepción concreta dentro de una colisión real, no solo un mock de la excepción. Ubicar CheckoutReplyConcurrencyIT en el paquete de adapters.in.messaging para comprobar también `KafkaConsumerFailurePolicy.classify` sobre la excepción real capturada, sin publicar esa clase package-private ni deducir la categoría solo de que un reintento tuvo éxito.

`InventoryCheckoutKafka.records/noRecords` filtra actualmente por clave, y InventoryCheckoutDeadLetterIT consulta su propio DLT; confirmado por lectura, no por ejecución. Sus respuestas sin SAGA irán al DLT del orquestador. Ejecutar todos los `InventoryCheckout*IT` para confirmar que no interfieren y que la limpieza espera ese grupo. No cambiar sus expectativas para ignorar fallos reales.

Durante implementación, ejecutar secuencialmente:

```bash
bash scripts/remote-run.sh './mvnw -B test -Dtest="com.codeja.master_acdc.ordering.**.*Test"'
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test="com.codeja.master_acdc.ordering.**.*IT,com.codeja.master_acdc.identity.**.*IT,com.codeja.master_acdc.inventory.**.*IT" -Dspotbugs.skip -Dpmd.skip'
bash ./verify-quality.sh --fast
```

Usar patrones aceptados por la versión instalada de Surefire/Failsafe y comprobar informes: ningún grupo solicitado puede quedar con cero tests. SchemaIT y arquitectura se verifican con fast; ejecutar explícitamente el IT nuevo/cambiado de infraestructura común si no queda incluido. Timeout de Verify ≥ 600 s. Spotless al terminar cambios Java y `graphify update .` tras modificar código. No ejecutar Verify --full. Homelab no disponible = detenerse, no testear localmente ni sustituir infraestructura.

## Reglas de arquitectura

- ADR 0012: domain solo Java/dominio/JSpecify; application solo Java/dominio/application/JSpecify. TransactionTemplate, JDBC, Jackson y Kafka en infraestructura. Tests `domain_is_free_of_frameworks`, `application_is_free_of_frameworks`, listas blancas y `core_does_not_depend_on_kafka/http_clients`.
- Puertos de comando en application.port y domain.port; no moverlos a los puertos CQRS del ADR 0018. DTO/mapper/entity package-private, públicos solo adaptadores que config instancia; mappers estáticos finales con tests. Leer package-info antes de nuevas clases.
- Inbound → casos de uso; nunca puertos de salida. Config conecta recuperador outbound y política inbound, sin dependencia entre adaptadores. `adapters_do_not_know_each_other`, `inbound_adapters_do_not_use_outbound_ports`, `layers_only_point_towards_the_domain`.
- ADR 0013/0014 y 0021: ordering no importa inventory ni payments para checkout, solo contratos de transporte propios. Participantes no importan ordering. No shared kernel nuevo ni tablas ajenas; ContextMapTest, ModuleBoundariesTest y TableOwnershipTest.
- Eventos creados solo por Order, publicados por PublishOrderEvents con pullEvents no vacío. Restore solo en adaptadores de persistencia. Switches sellados sin default. Guardianes intactos.
- KafkaTemplate solo out.messaging; config declara ProducerFactory, listeners solo in.messaging. OrderingKafkaArchitectureTest vigente; no modificar reglas ni freeze.
- Actualizar workspace.dsl mínimamente: Pedidos persiste SAGA/comandos, publica ambos destinos y consume respuestas; conservar relaciones HTTP/síncronas antiguas. Justificar relaciones con CheckoutConfiguration, CheckoutRepliesListener y CheckoutCommandKafkaRelay. Actualizar descripción de Pedidos/Postgres/Kafka sin reordenar ni cambiar claves; diagramas solo con export.

## Risks / Trade-offs

- [Sin timeout job todavía] → compras sin respuesta permanecen pendientes; no activar inicio HTTP hasta completar los changes posteriores.
- [PENDING sigue cancelable por la API vieja] → 4a no conecta callers HTTP ni migra pedidos reales al flujo nuevo; el bloqueo semántico es condición de activación en 4b, no se promete aislamiento frente a esa API aquí.
- [Log perdido tras commit] → aceptado expresamente; COMPENSATION_STUCK permanece durable, consulta/vista en change 6. No afirmar entrega durable de alertas.
- [Pagos simulado desde el test] → se prueba contrato/coordinación, no que el participante haya cobrado exactamente una vez; no afirmar invariantes de dinero real ni reinicio.
- [Cambio compartido en política de fallos o valor de confirmación] → actualizar todos los callers/tests afectados, caracterización HTTP previa y posterior, sin tocar manejadores protegidos.
- [Respuestas huérfanas de IT antiguos] → DLT por sagaId, espera y drenaje común antes de limpieza, regresión completa de Inventario.
- [H4/H7/H8 abiertos para política general] → no decidir ventanas, cancelaciones generales ni precios de carrito; aplicar solo alcance acotado ya aprobado por Oscar/ADR 0021. Rotura tras cobro queda intacta.

## Migration Plan

1. PERSONA registra dueños y relaciones en el mapa; consumidores de OrderRejected ya preparados. Aplicar V19 aditiva y sincronizar expectativas/limpieza de tests mediante las tareas PERSONA.
2. Desplegar orquestador, declaraciones de respuestas/DLT, relay y ampliación del productor de eventos; no cambiar endpoints ni activar StartCheckout en la creación HTTP.
3. No fabricar SAGAs para históricos. El camino antiguo conserva datos, importes e intentos; el nuevo toma importe de su snapshot.
4. Rollback de código no borra V19, outboxes ni historial. Si hay compras internas en curso, mantener/drenar su procesador antes de retirarlo; nunca volver a un binario que deje comandos emitidos sin consumidor.
5. 4b conectará creación y SAGA en una transacción y cambiará contratos HTTP con revisión humana; change 5 añadirá findOverdue/job; change 6 motivo en read models, consulta de atascadas, soporte e historia. Nada de ello se da por hecho en esta entrega.
