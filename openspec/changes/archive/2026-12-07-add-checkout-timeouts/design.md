# Design

## Context

Motivación y alcance: `proposal.md`. Contrato: `specs/checkout-orchestration/spec.md`.

Evidencia comprobada en el repositorio:

- `CheckoutSaga.on(CheckoutTimeout, Instant)` implementa las cuatro esperas, tres reintentos adicionales por compensación y atasco sin plazo. `RetryCompensation` es exclusivamente el relanzamiento administrativo; el job no lo invoca.
- `HandleCheckoutReplyService` carga snapshot y versión, aplica el dominio, evita guardar un no-op, hace CAS y usa `CheckoutCommandProcessor`. `TransactionalHandleCheckoutReply` abre su transacción desde config.
- `CheckoutSagaStoreAdapter` implementa `load`, `loadByOrderId` y `save`; no tiene búsqueda ni reclamación de vencidas. V19 declara `checkout_saga_deadline ON checkout_saga(deadline) WHERE deadline IS NOT NULL`.
- El procesador existente separa comandos remotos, rechazo/confirmación locales y alerta. `CheckoutCompensationLogAdapter` registra el ERROR mediante sincronización after-commit, no antes.
- Las propiedades actuales son reserva/liberación PT10S y cobro/anulación PT30S. La política se serializa dentro del snapshot; no debe reemplazarse al cargar.
- `IntegrationTest` ya tiene `spiedClock`, `spiedCheckoutSagas` y `spiedCheckoutCommands`, limpieza y drenaje de Kafka. No hace falta otro spy ni cambiar la base.
- `PaymentCheckoutSilentIT.should_compensate_when_capture_was_charged_without_response`, con `@DisplayName("Cobro sin respuesta puede compensarse")`, ya prueba importe 40, silencio de captura, cobro durable, RefundPayment, respuesta y neto cero. `PaymentCheckoutCompensationIT` cubre la anulación repetida. No se modifica Pagos.

La tabla de la lección 2 y ADR 0021 son la decisión vigente. El contexto genérico de OpenSpec y algunos párrafos históricos aún mencionan reserva/autorización síncronas: no se toman como diseño actual. H4 no se resuelve: estos plazos coordinan mensajes, no una ventana comercial para reintentar con otro método. Tampoco se deciden H7/H8 ni roturas tras cobrar.

## Goals / Non-Goals

**Goals:** activar las transiciones existentes sin duplicar decisiones; bloquear una sola compra durante cada operación; confirmar progreso y efectos atómicamente; permitir varias instancias y fallos independientes.

**Non-Goals:** cambiar la máquina de estados o los contratos; crear tablas, índices, leases o puertos entre contextos; hacer llamadas HTTP o Kafka desde el procesamiento transaccional; exponer el relanzamiento administrativo.

## Decisions

### 1. Dos operaciones de entrada sobre el mismo caso de uso

Añadir `HandleCheckoutTimeoutUseCase` en `ordering.application.port`, con:

- `List<UUID> findOverdue()`: obtener hasta 50 identificadores candidatos usando el reloj, sin cargar agregados ni ejecutar efectos.
- `void handle(UUID sagaId)`: reclamar y cargar el progreso actualmente vencido, aplicar `on(new CheckoutTimeout(sagaId), now)`, guardar con su versión y pasar los comandos a `CheckoutCommandProcessor`.

`HandleCheckoutTimeoutService` recibe `CheckoutSagaStore`, procesador y `Clock`. Cada operación toma una vez su instante; `handle` lo utiliza tanto para elegibilidad como para dominio y efectos. Si no hay progreso elegible, no guarda ni emite nada. Conserva además el guard de snapshot/comandos del servicio de respuestas para no escribir no-ops.

Extender el puerto de salida existente `CheckoutSagaStore`:

- `List<UUID> findOverdue(Instant now, int limit)`, búsqueda de candidatos.
- `Optional<StoredCheckoutSaga> loadOverdue(UUID sagaId, Instant now)`, reclamación y carga atómica; vacío si no existe, ya no vence o otra transacción la tiene reclamada.

Ambas firmas usan solo tipos Java/dominio. Los nombres no exponen JDBC, locks ni transacciones. Hay un único implementador real; los consumidores actuales son inicio, respuesta y cancelación, más sus mocks, y no cambian sus firmas.

Alternativas descartadas: un segundo puerto equivalente al store, devolver agregados al scheduler, permitir que este llame a puertos de salida o pasarle un `TransactionTemplate`. Dos métodos en el mismo caso de uso evitan otro coordinador de aplicación sin mezclar su frontera con infraestructura.

### 2. Lote de 50 candidatos y una transacción por SAGA

El scheduler obtiene una lista acotada, estable por `deadline, id`, y llama una vez a `handle` por candidata. No hay transacción envolviendo la pasada ni reintentos internos de una candidata en esa pasada.

La búsqueda JDBC usa SQL estático en text block, parámetros enlazados y:

```sql
SELECT id
FROM checkout_saga
WHERE deadline IS NOT NULL AND deadline <= ?
ORDER BY deadline, id
LIMIT ?
```

La lista no es una reclamación. Dentro de la transacción de `handle`, `loadOverdue` selecciona las columnas completas con:

```sql
WHERE id = ? AND deadline IS NOT NULL AND deadline <= ?
FOR UPDATE SKIP LOCKED
```

El adaptador reutiliza `CheckoutSagaPersistenceMapper` y la restauración actual, sin crear otro mapper. La búsqueda aprovecha el índice parcial de V19; reclamar un id usa su clave primaria. No se modifica V19 ni se fuerza al planificador a elegir un índice en fixtures pequeños.

`TransactionalHandleCheckoutTimeout`, en `infrastructure.config`, delega `findOverdue` sin transacción y envuelve `handle` con `TransactionTemplate` configurado como `REQUIRES_NEW`. Así cada SAGA tiene un commit o rollback propio incluso si un futuro caller abre una transacción exterior. El lock permanece hasta ese commit/rollback, incluyendo CAS y escritura de outbox; nunca se reclama en una transacción y se procesa en otra.

Se elige 50 porque acota memoria y trabajo por tick sin retener 50 locks; solo hay un lock de SAGA activo por ejecución secuencial. El resto se atiende en ticks posteriores. No se añade configuración de tamaño de lote que nadie pidió.

Alternativas descartadas:

- Un `SELECT ... LIMIT 50 FOR UPDATE` y una única transacción: un error revertiría y bloquearía todo el lote.
- Reclamar un lote y confirmar antes de manejarlo: el lock dejaría de protegerlo.
- Repetir `LIMIT 1` sin excluir la fallida: puede reclamar la misma compra fallida durante toda la pasada.
- Un `findAll` o sondeo de todas las SAGAs: trabajo no acotado y pérdida del índice parcial.

### 3. Bloqueo exclusivo entre jobs, CAS frente a respuestas

Dos jobs pueden ver las mismas candidatas; solo uno obtiene su lock. El otro descarta la reclamación vacía y continúa. Tras el primer commit, el nuevo plazo es posterior al instante anterior o desaparece, por lo que una segunda reclamación de ese vencimiento no tiene efectos.

No se cambia `load` de las respuestas a pesimista ni se quita el CAS:

| Intercalado | Resultado |
|---|---|
| Respuesta confirma antes de reclamar | Se reevalúa el plazo vigente; si ya no vence, no-op sin incrementar versión. |
| Respuesta cargó versión v, job reclama v y confirma v+1 | El UPDATE de la respuesta pierde el CAS y revierte sus efectos; Kafka la reentrega con la política común. |
| Fallo técnico/CAS al ejecutar el timeout | Rollback completo; la compra conserva el plazo y vuelve a ser candidata en una pasada posterior. |
| Respuesta tardía tras timeout | Se aplican los guards existentes, incluida la anulación reiterada cuando corresponde. |

La política común significa que un conflicto optimista es transitorio, no veneno ni rechazo de negocio. No significa copiar los presupuestos por offset ni el DLT a un job sin mensajes entrantes. No se importa `KafkaConsumerFailurePolicy` desde otro adaptador: su implementación y la configuración Kafka no se tocan.

La garantía es un avance confirmado por vencimiento, no entrega exactamente una vez a Kafka. Los reenvíos del relay conservan su eventId; los nuevos intentos de compensación y las anulaciones reiteradas tienen eventId nuevo pero la misma identidad económica `sagaId` / `refund-{sagaId}`.

### 4. Scheduler de entrada y aislamiento de fallos

Añadir `CheckoutTimeoutJob` público y final en `ordering.infrastructure.adapters.in.scheduler`, ensamblado en `CheckoutTimeoutConfiguration` mediante `@Bean`. Solo depende del puerto de entrada; no accede a JDBC, store, agregados, otros adaptadores ni Spring para buscar beans.

La pasada no es transaccional. Captura fuera de cada llamada transaccional las excepciones concretas de persistencia/transacción (`DataAccessException`, `TransactionException`), los datos de checkout inválidos y errores concretos de lectura/serialización (`InvalidCheckoutException`, `IllegalArgumentException`, `DateTimeException`, `JacksonException`) y la infracción explícita de estado `IllegalStateException`; registra diagnóstico saneado y continúa con la siguiente candidata. No captura `Exception`, `RuntimeException` ni `Throwable`, ni crea un catch vacío. Los errores fatales de JVM no son recuperables por el job.

Los fallos de consulta de candidatos impiden esa pasada, no cambian datos y permiten el tick siguiente. Un fallo por candidata deja su fila intacta y no consume el contador de compensación. El log técnico contiene solo sagaId y clase/categoría del fallo, nunca el mensaje de la excepción, su stacktrace con posibles valores de datos, payloads ni datos personales. El ERROR de atasco sigue siendo exclusivamente el del adaptador after-commit ya existente.

La planificación usa `@Scheduled` con:

- `shop.checkout.timeout-job.initial-delay`, producción PT10S.
- `shop.checkout.timeout-job.poll-delay`, producción PT1S.
- En el perfil test ambas PT1H, como los relays: no dispara durante los IT ordinarios; se invoca `runOnce()` directamente.

Un unitario verifica placeholders y lectura de propiedades sin arrancar Spring. Si se necesitan lectores de configuración, son package-private; no se inspeccionan campos privados por reflexión. La lectura de anotaciones de métodos públicos sí sigue el patrón existente.

Alternativas descartadas: un nuevo executor, paralelismo interno, captura genérica para esconder fallos, reintentos de infraestructura en bucle y otra política de alertas.

### 5. Tabla aplicada sin reinterpretar el timeout

| Estado al vencer | Transición / motivo | Comando | Espera siguiente |
|---|---|---|---|
| RESERVING_STOCK | RELEASING_STOCK / INVENTORY_TIMEOUT | ReleaseStock | release-timeout, inicial PT10S |
| CAPTURING_PAYMENT | REFUNDING_PAYMENT / PAYMENT_TIMEOUT | RefundPayment | refund-timeout, inicial PT30S |
| REFUNDING_PAYMENT con retries < 3 | Mismo estado y motivo; retries + 1 | RefundPayment | refund-timeout desde now |
| RELEASING_STOCK con retries < 3 | Mismo estado y motivo; retries + 1 | ReleaseStock | release-timeout desde now |
| Cualquier compensación con retries = 3 | COMPENSATION_STUCK; conservar motivo/paso, sin deadline | AlertCompensationStuck | Sin retry automático |
| COMPLETED, FAILED, COMPENSATION_STUCK sin deadline | Sin transición | Ninguno | Ninguna |

`PaymentRefunded` inicia liberación y reinicia el presupuesto del paso. `StockReleased` confirma FAILED y aplica RejectOrder con el motivo conservado. Durante la compensación/atasco el pedido sigue PENDING. `PaymentCaptured` en REFUNDING_PAYMENT no añade comandos: ya hay anulación durable; en RELEASING_STOCK/FAILED/COMPENSATION_STUCK reitera RefundPayment si `paymentRequested`. No hay rechazo prematuro al vencer ni relanzamiento administrativo desde el job.

### 6. Pruebas al nivel mínimo y límites de la simulación

- Unitarios sin Spring de ambos métodos del servicio con `Clock.fixed`, mocks de puertos y aserciones de versión/comandos, no solo `doesNotThrow`.
- IT PostgreSQL reales para búsqueda, límite/orden estable, ausencia de plazo, `SKIP LOCKED`, liberación del lock al fallar y CAS. La prueba mantiene un lock con latches y demuestra que otra candidata avanza antes de liberarlo.
- IT de ordering como 4a/4b: SAGA/outboxes/relay y consumidor reales; respuestas contractuales simuladas por Kafka, nunca llamada directa a `handleReply` como sustituto del escenario end-to-end. Reutilizar `CheckoutSupport`, `CheckoutHttpSupport` y `CheckoutKafka`, con fixture de timeout local no protegido si aporta claridad.
- Reserva sin respuesta: dejar la reserva pendiente hasta después del timeout, verificar primero la liberación durable y después dejar avanzar Inventario real. Las respuestas de reserva que lleguen entonces son tardías; el stock final debe ser el inicial.
- Pago sin respuesta: alcanzar CAPTURING_PAYMENT con Inventario real, publicar la captura sin simular respuesta hasta vencer y comprobar RefundPayment. Simular PaymentRefunded por Kafka y dejar completar liberación/rechazo. El neto monetario real se comprueba en el IT separado de Pagos, no se atribuye al proceso de ordering.
- Compensaciones sin respuesta: probar ambos pasos, envío inicial + tres reintentos y vencimiento final; para liberación, controlar la publicación del outbox de Inventario hasta terminar las aserciones. No desactivar listeners ni crear contextos. Después dejar drenar los mensajes según la base común.
- Adelantar el reloj con `doReturn(instant).when(spiedClock).instant()` hasta el deadline persistido; no cambiar deadlines por SQL ni acortar plazos. Conservar la precisión real de PostgreSQL para pruebas de frontera. Awaitility para Kafka; latches/barreras para carreras, sin `Thread.sleep`.
- Un test parametrizado con `@DisplayName` fijo cubre cada variante de estado/paso. Todos los escenarios, también los nuevos, tienen traza explícita en `tasks.md`. No se archiva ni sincroniza en este flujo.

### Reglas de arquitectura

- ADR 0012: `domain` solo Java/dominio/JSpecify; `application` solo Java/dominio/aplicación. No Clock de Spring, Kafka, JDBC ni transacciones en el core.
- Scheduler → `ordering.application.port` → servicio → `ordering.domain.port`; no scheduler → puertos de salida ni dependencia entre adaptadores. Config ensambla implementaciones con nombre y garantiza transacciones.
- ADR 0013/0014 y su modificación en ADR 0021: Pedidos no importa ni lee persistencia de Inventario/Pagos para vencer. Los efectos remotos usan los comandos/outbox existentes; la única persistencia consultada por el nuevo código es de ordering. No hay puerto nuevo entre contextos.
- `ContextMapTest`, `TableOwnershipTest`, `HexagonalArchitectureTest`, `ModuleBoundariesTest`, `PersistenceRulesTest` y `OrderingKafkaArchitectureTest` siguen sin cambios. Ninguna regla/baseline se ajusta para admitir el scheduler.
- `workspace.dsl` ya modela Pedidos como componente, su relación con PostgreSQL y su relay. El scheduler es detalle interno: no añade componente C4, contenedor ni relación entre módulos. No requiere nueva flecha ni export de diagramas; se puede precisar únicamente la descripción existente de Pedidos al documentar el trabajo, sin reordenar vistas.

## Risks / Trade-offs

- [Cadencia PT1S no es una fecha límite de ejecución garantizada] → Se procesa todo deadline <= now; retrasos de carga o BD solo posponen compensaciones, nunca autorizan asumir que no se cobró.
- [Dos instancias pueden inspeccionar el mismo lote] → La reclamación bajo lock excluye duplicados; se acepta trabajo de lectura repetido y no se añaden leases.
- [Más de 50 candidatas o muchas fallidas/bloqueadas al principio] → Las sanas del lote siguen avanzando y las restantes esperan pasadas siguientes; no se promete equidad global ni latencia acotada bajo saturación. Si el lote completo permanece bloqueado/fallido se requiere diagnóstico operativo, no elevar el contador de negocio.
- [BD completamente caída] → No hay progreso posible; tampoco commits parciales ni mensajes emitidos desde el manejador. El siguiente tick vuelve a consultar.
- [Caída después de commit y antes de log] → COMPENSATION_STUCK sigue siendo la fuente durable; no se promete log exactamente una vez.
- [Un error de programación no catalogado] → No se silencia con captura genérica; lo expone el scheduler y la siguiente pasada conserva la fila. No se promete recuperación de errores fatales.
- [Cambios protegidos pendientes] → No integrar ni ejecutar la suite con el job activado automáticamente hasta que PERSONA aplique las propiedades de test.
- [Docker local no disponible] → Tests exclusivamente en homelab. Si no responde, detenerse y comunicar el bloqueo, sin fallback local.

## Migration Plan

1. PERSONA aplica las propiedades exactas de `tasks.md`; no modifica los plazos existentes. Revisar y aprobar estos artefactos antes del apply.
2. Implementar y probar el servicio, store, ensamblado y scheduler sin migración ni modificación de contratos o guardianes.
3. Desplegar: el scheduler atiende también las compras ya vencidas guardadas por versiones anteriores, usando su política persistida; no recrea ni vuelve a cobrar.
4. Rollback: volver al binario anterior detiene el disparo automático. Mantener filas/outboxes y dejar publicados sus comandos; no deshacer compensaciones ni editar manualmente estados. El siguiente despliegue reanuda desde lo confirmado.
5. Cerrar con IT en homelab y Verify del harness. `--full`, revisión, archivo y sincronización quedan a PERSONA.
