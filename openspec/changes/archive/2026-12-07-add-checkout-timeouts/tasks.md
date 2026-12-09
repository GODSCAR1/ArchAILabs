# Tasks

Solo planificación en este workflow: ninguna casilla implica trabajo ya implementado. Tras revisión humana, el apply debe respetar el diseño y detenerse ante una nueva necesidad de zona protegida.

## 1. PERSONA — propiedades protegidas antes de activar el job

- [x] 1.1 PERSONA: en `src/main/resources/application.properties`, sustituir únicamente el comentario y las seis líneas finales del bloque checkout por el bloque exacto siguiente. Verificación: `CheckoutTimeoutConfigurationTest.should_use_configurable_delays_when_loading_production_properties`; conservar PT10S/PT30S de los plazos.

```properties
# Lab S22: los plazos se persisten por compra; el job dispara los vencimientos.
shop.checkout.reservation-timeout=PT10S
shop.checkout.payment-timeout=PT30S
shop.checkout.refund-timeout=PT30S
shop.checkout.release-timeout=PT10S
shop.checkout-command-relay.initial-delay=PT10S
shop.checkout-command-relay.poll-delay=PT1S
shop.checkout.timeout-job.initial-delay=PT10S
shop.checkout.timeout-job.poll-delay=PT1S
```

- [x] 1.2 PERSONA: en `src/test/resources/application-test.properties`, añadir el bloque exacto siguiente después de `shop.checkout-command-relay.poll-delay=PT1H`, sin cambiar otras propiedades. Verificación: `CheckoutTimeoutConfigurationTest.should_defer_automatic_execution_when_test_properties_are_loaded`; los IT invocan el job directamente.

```properties
# Lab S22: los IT adelantan spiedClock e invocan el job de timeouts directamente.
shop.checkout.timeout-job.initial-delay=PT1H
shop.checkout.timeout-job.poll-delay=PT1H
```

No se propone modificar `AGENTS.md`, `IntegrationTest*`, `TestcontainersConfiguration`, `TableOwnershipTest`, context-map, ADR, reglas, contratos ni guardianes de `scripts/protected-tests.txt`. Los spies y la limpieza necesarios ya existen. El agente no aplicará 1.1/1.2 salvo autorización humana posterior y ventana exacta; marcar estas tareas solo tras comprobar el diff humano.

## 2. Persistencia y reclamación de compras vencidas

- [x] 2.1 Extender `ordering.domain.port.CheckoutSagaStore` con las dos firmas de búsqueda/reclamación del diseño e implementarlas en `CheckoutSagaStoreAdapter`, SQL estático parametrizado, búsqueda acotada y orden `deadline, id`. Verificar `CheckoutOverdueSagasIT.should_find_due_identifiers_when_deadline_is_reached`, `should_limit_and_order_candidates_when_more_than_fifty_are_due` y `should_exclude_sagas_when_deadline_is_absent_or_future`; probar más de 50 filas y todos los estados sin plazo. No editar V19 ni añadir índice.
- [x] 2.2 Implementar carga/reclamación con `FOR UPDATE SKIP LOCKED`, restauración con el mapper existente y lock mantenido hasta fin de transacción. Verificar en PostgreSQL real `CheckoutOverdueSagasIT.should_skip_claimed_saga_when_another_transaction_holds_lock`, `should_release_claim_when_transaction_rolls_back` y `should_return_empty_when_candidate_is_missing_or_no_longer_due`, con latches y otra SAGA que avance antes de soltar el lock.
- [x] 2.3 Ejecutar regresión de store, mapper y consumidores de las firmas existentes: `CheckoutSagaStoreIT`, `CheckoutSagaPersistenceMapperTest`, `StartCheckoutServiceTest`, `HandleCheckoutReplyServiceTest`, `CancelOrderServiceTest`; comprobar snapshot, CAS e idempotencia sin modificar los contratos anteriores. Registrar el resultado focalizado de persistencia en la futura sección de timeouts de `docs/lab-s22.md`.

## 3. Caso de uso y atomicidad por SAGA

- [x] 3.1 Añadir `HandleCheckoutTimeoutUseCase` y `HandleCheckoutTimeoutService`: ambos métodos públicos tienen unitarios sin Spring en `HandleCheckoutTimeoutServiceTest`. Verificar reloj/corte/límite, candidata ausente u obsoleta, anticipación, estados sin plazo y no-op sin `save` ni efectos; usar `Clock.fixed` y las decisiones existentes del dominio.
- [x] 3.2 Verificar en `HandleCheckoutTimeoutServiceTest` las cuatro esperas, incremento CAS antes del procesador, política persistida distinta de los valores de creación actuales, renovación desde now, reintentos/atasco y propagación sin retry interno de los fallos de store/procesador. Añadir a `StartCheckoutServiceTest` la comprobación complementaria de política de nuevas compras; ambos llevan `@DisplayName("Cadencia independiente conserva la política de cada compra")`.
- [x] 3.3 Añadir el decorador `TransactionalHandleCheckoutTimeout` y ensamblarlo desde `CheckoutTimeoutConfiguration`, `TransactionTemplate` con `REQUIRES_NEW` solo en `handle`. Verificar `CheckoutTimeoutConfigurationTest` sin contexto Spring y `CheckoutTimeoutAtomicityIT`: fallos dirigidos de `save`/`enqueue` por spies existentes revierten versión, plazo, contador y outbox, liberan la reclamación y permiten repetir una sola vez. Caso con transacción exterior para comprobar independencia real.
- [x] 3.4 Documentar en `docs/lab-s22.md` el circuito búsqueda → reclamación → dominio → CAS → procesador → commit, una transacción por SAGA y la ausencia de envío Kafka dentro de ella. Contrastar con `CheckoutTimeoutAtomicityIT` y `CheckoutSagaStoreIT`; no atribuirles recuperación tras reinicio.

## 4. Scheduler, concurrencia y fallos aislados

- [x] 4.1 Crear `CheckoutTimeoutJob` en `infrastructure.adapters.in.scheduler`, su `package-info.java` y bean en `CheckoutTimeoutConfiguration`; scheduler solo llama al caso de uso, sin transacción de lote. Verificar `CheckoutTimeoutJobTest`: lote vacío, una llamada por candidata, continuación tras cada categoría concreta del diseño y log saneado sin payloads ni mensajes de excepción; sin catch genérico, supresiones ni nuevo executor.
- [x] 4.2 Añadir unitarios de propiedades/planificación en `CheckoutTimeoutConfigurationTest`: placeholders `shop.checkout.timeout-job.*`, valores de producción, PT1H en tests y separación respecto a los cuatro plazos. Verificar anotaciones de métodos públicos o lectores package-private, nunca campos privados por reflexión. Requiere 1.1/1.2 aplicadas.
- [x] 4.3 Añadir `CheckoutTimeoutJobIT`: frontera exacta y posterior de vencimiento, futuras intactas, estados sin plazo, repetición de pasada sin doble avance; invocar directamente `runOnce()` con `spiedClock`. Cada escenario usa su `@DisplayName` exacto de la tabla de trazabilidad.
- [x] 4.4 Añadir `CheckoutTimeoutConcurrencyIT`: dos invocaciones reales concurrentes del job sobre varias SAGAs y fallo de almacenamiento dirigido a una. Verificar lock retenido hasta commit, avance de la otra SAGA durante el bloqueo, un incremento de versión/comando por vencimiento, rollback aislado y éxito posterior de la fallida; barreras y Awaitility, sin sleeps.
- [x] 4.5 Añadir `CheckoutTimeoutReplyRaceIT`: respuesta Kafka que gana antes de reclamar y respuesta que ya cargó v y pierde contra timeout v+1. Usar los spies comunes para barreras, verificar CAS transitorio, reentrega y guards, sin DLT ni confirmación/rechazo duplicados. Conservar `CheckoutReplyConcurrencyIT` sin debilitarlo.
- [x] 4.6 Documentar en `docs/lab-s22.md` lote 50, reclamación diferida por id, política de conflicto, fallos aislados y límites de cadencia/saturación; verificar el texto contra `CheckoutTimeoutJobIT`, `CheckoutTimeoutConcurrencyIT` y `CheckoutTimeoutReplyRaceIT`. No añadir componentes ni relaciones C4 inexistentes.

## 5. Flujos Kafka de compensación y documentación de decisiones

- [x] 5.1 Añadir `CheckoutTimeoutIT` usando las bases de checkout existentes, con inicio real (incluir POST /api/orders 202 en el flujo de reserva), job directo y respuestas por Kafka. Verificar timeout RESERVING_STOCK: ReleaseStock durable antes de rechazar, PENDING intermedio, FAILED/REJECTED final, motivo INVENTORY_TIMEOUT en progreso/evento y stock inicial sin unidades extra; conservar identidad, líneas e importe.
- [x] 5.2 En `CheckoutTimeoutIT`, verificar timeout CAPTURING_PAYMENT sin respuesta: RefundPayment antes de ReleaseStock, PENDING hasta terminar, presupuesto nuevo al cambiar de paso y FAILED/REJECTED con PAYMENT_TIMEOUT y un evento. Verificar el contrato de RefundPayment y su identidad económica sin afirmar que el proceso de ordering ejecuta movimientos monetarios.
- [x] 5.3 Añadir en `CheckoutTimeoutIT` casos de PaymentCaptured tardío por Kafka: REFUNDING_PAYMENT conserva la anulación pendiente sin otro comando; parametrizar RELEASING_STOCK, FAILED y COMPENSATION_STUCK para comprobar otra anulación durable con misma identidad y ninguna confirmación, rechazo o alerta adicional. Aserciones también sobre plazo, contador, motivo y stock.
- [x] 5.4 Añadir `CheckoutTimeoutCompensationIT` parametrizado para REFUND_PAYMENT y RELEASE_STOCK, sin publicar la respuesta del paso hasta acabar las aserciones: envío inicial + tres reintentos y vencimiento final → COMPENSATION_STUCK, retries=3, sin plazo y una alerta after-commit con sagaId/paso. Comprobar PENDING, ausencia de quinto envío/nueva alerta, confirmación Kafka tardía que permite continuar y stock restituido al terminar.
- [x] 5.5 Reutilizar y ejecutar en Pagos `PaymentCheckoutSilentIT` (`Cobro sin respuesta puede compensarse`, importe 40) y `PaymentCheckoutCompensationIT` (`Compensación duplicada responde sin otra anulación`). Ya existen: no añadir código, scenario ni delta de `payments-checkout`. Verificar silencio, exactamente un cobro/anulación y neto cero con sus aserciones reales.
- [x] 5.6 Completar la sección «Timeouts» de `docs/lab-s22.md` con la tabla de decisiones del diseño, propiedades, conservación de motivos y PENDING durante compensaciones, alerta no terminal y exclusiones del change 6. Rectificar solo la frase final que declara que no hay timeouts; mantener el IT de reinicio como pendiente de change 6. Verificar la tabla contra `CheckoutSagaTimeoutTest`, `CheckoutTimeoutIT` y `CheckoutTimeoutCompensationIT` y dejar comandos/resultados realmente ejecutados.

## 6. Comprobaciones integradas antes de cerrar implementación

- [x] 6.1 Ejecutar los unitarios focalizados y los IT nuevos/modificados en el homelab con los comandos inferiores; registrar clases, resultados y log, sin dar por ejecutado un escenario no incluido. Después ejecutar todos los IT de ordering e identity por afectar escrituras del pedido y la suite de Pagos indicada en 5.5, siempre secuencialmente.
- [x] 6.2 Aplicar Spotless al terminar código y ejecutar ArchUnit/guardianes sin editarlos: `HexagonalArchitectureTest`, `ModuleBoundariesTest`, `ContextMapTest`, `TableOwnershipTest`, `PersistenceRulesTest`, `OrderingKafkaArchitectureTest`. Actualizar el grafo con `graphify update .` tras modificar código; verificar dependencias reales, no inferir ausencia de uso del grafo.
- [x] 6.3 Validar `openspec validate add-checkout-timeouts --strict`, cotejar todos los `@DisplayName` de la tabla con los tests y revisar diff de zona protegida con PERSONA. Recoger el resultado del Verify `--fast` del harness y resolver sus causas sin relajar reglas. `--full` lo ejecuta PERSONA antes del PR; no archivar ni sincronizar specs.

### Comandos de verificación de implementación

Ejecutar uno tras otro, no suites de integración en paralelo. El homelab indisponible bloquea la verificación; no hay fallback local.

```bash
bash scripts/remote-run.sh './mvnw -B test -Dtest=HandleCheckoutTimeoutServiceTest,CheckoutTimeoutJobTest,CheckoutTimeoutConfigurationTest,StartCheckoutServiceTest,HandleCheckoutReplyServiceTest,CancelOrderServiceTest,CheckoutCommandProcessorTest,CheckoutSagaTimeoutTest,CheckoutSagaPersistenceMapperTest -Dsurefire.failIfNoSpecifiedTests=false'
```

```bash
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutOverdueSagasIT,CheckoutTimeoutAtomicityIT,CheckoutTimeoutJobIT,CheckoutTimeoutConcurrencyIT,CheckoutTimeoutReplyRaceIT,CheckoutTimeoutIT,CheckoutTimeoutCompensationIT,CheckoutSagaStoreIT,CheckoutAtomicityIT,CheckoutReplyConcurrencyIT,CheckoutCompensationLogIT -Dspotbugs.skip -Dpmd.skip'
```

```bash
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test="com.codeja.master_acdc.ordering.**.*IT,com.codeja.master_acdc.identity.**.*IT" -Dspotbugs.skip -Dpmd.skip'
```

```bash
bash scripts/remote-run.sh './mvnw -f payments-service/pom.xml -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=PaymentCheckoutSilentIT,PaymentCheckoutCompensationIT -Dspotbugs.skip -Dpmd.skip'
```

### Trazabilidad obligatoria de escenarios

Cada nombre de la primera columna es el literal de `@DisplayName("…")`, no solo un comentario, un nombre de método o el nombre variable de un caso parametrizado. Los tests «nuevo» se crean durante apply; los existentes se conservan. Las clases nuevas de IT se ubican bajo `src/test/java/com/codeja/master_acdc/ordering/` y extienden `CheckoutSupport`/`CheckoutHttpSupport` según corresponda, sin configuración propia; los unitarios viven en sus paquetes de aplicación/infraestructura.

| Scenario / @DisplayName exacto | Test que lo verifica |
|---|---|
| Recargar conserva todas las decisiones | Existente `CheckoutSagaPersistenceMapperTest.should_preserve_every_decision_when_reloading_saga` |
| Fallo al encolar reserva revierte el inicio | Existente `CheckoutAtomicityIT.should_rollback_start_when_enqueue_fails` |
| Fallo local o de mensajes revierte la respuesta | Existente `CheckoutAtomicityIT.should_rollback_reply_when_enqueue_fails` |
| Dos respuestas concurrentes conservan un único avance | Existente `CheckoutReplyConcurrencyIT.should_keep_one_advance_when_two_use_cases_load_same_version` y caso de listener |
| Pasada procesa solo compras vencidas | Nuevo `CheckoutTimeoutJobIT.should_process_only_due_sagas_when_running_one_pass` |
| Compras sin plazo no se relanzan automáticamente | Nuevo `CheckoutTimeoutJobIT.should_keep_unexpired_states_when_running_repeated_passes` parametrizado COMPLETED/FAILED/COMPENSATION_STUCK |
| Cadencia independiente conserva la política de cada compra | Nuevos `HandleCheckoutTimeoutServiceTest.should_keep_persisted_policy_when_creation_defaults_change` y `StartCheckoutServiceTest.should_use_new_policy_when_starting_another_saga`; configuración complementaria en `CheckoutTimeoutConfigurationTest` |
| Reserva sin respuesta termina rechazada tras liberar | Nuevo `CheckoutTimeoutIT.should_reject_after_release_when_inventory_reply_is_missing` |
| Cobro incierto se anula antes de liberar y rechazar | Nuevo `CheckoutTimeoutIT.should_refund_before_release_when_capture_reply_is_missing`; neto e idempotencia reales complementados por los dos IT existentes de Pagos de 5.5 |
| Cobro tardío durante la anulación mantiene la compensación pendiente | Nuevo `CheckoutTimeoutIT.should_keep_pending_refund_when_capture_reply_arrives_during_refund` |
| Cobro tardío después del timeout reitera la anulación | Nuevo `CheckoutTimeoutIT.should_reiterate_refund_when_capture_reply_arrives_after_timeout` parametrizado RELEASING_STOCK/FAILED/COMPENSATION_STUCK |
| Compensación sin respuesta agota tres reintentos y alerta | Nuevo `CheckoutTimeoutCompensationIT.should_alert_once_when_compensation_retries_are_exhausted` parametrizado ambos pasos |
| Respuesta tardía del paso atascado permite continuar | Nuevo `CheckoutTimeoutCompensationIT.should_continue_when_stuck_step_reply_arrives` parametrizado ambos pasos |
| Dos pasadas concurrentes procesan cada vencimiento una vez | Nuevo `CheckoutTimeoutConcurrencyIT.should_process_each_deadline_once_when_two_jobs_overlap` |
| Fallo de una compra no revierte las demás | Nuevo `CheckoutTimeoutConcurrencyIT.should_continue_other_sagas_when_one_transaction_fails` |
| Respuesta gana antes de reclamar el vencimiento | Nuevo `CheckoutTimeoutReplyRaceIT.should_skip_old_deadline_when_reply_commits_before_claim` |
| Timeout gana frente a una respuesta con versión antigua | Nuevo `CheckoutTimeoutReplyRaceIT.should_redeliver_stale_reply_when_timeout_commits_first` |
| Fallo al guardar o encolar timeout revierte su avance | Nuevo `CheckoutTimeoutAtomicityIT.should_rollback_and_retry_when_timeout_save_or_enqueue_fails` parametrizado SAVE/ENQUEUE |

Los escenarios de alarma after-commit/rollback ya están en `CheckoutCompensationLogIT` y se vuelven a ejecutar; no se necesita cambiar su contrato. Ningún escenario de dominio se considera IT de reinicio del orquestador.

## Workflow follow-up

- PERSONA revisa el diff y ejecuta `--full` antes del PR, conservando todos los umbrales.
- La implementación empieza únicamente mediante una petición posterior de `/opsx-apply`, nunca al terminar esta propuesta.
- Archivo y sincronización de specs son operaciones humanas después de revisar el PR; no forman parte de este encargo.
