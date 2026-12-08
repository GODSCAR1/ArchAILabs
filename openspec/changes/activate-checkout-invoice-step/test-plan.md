# Test plan

Estado: plan y registro de evidencias. Un escenario del delta se considera cubierto solo cuando
existe un test con `@DisplayName("<nombre exacto>")` y su ejecución remota está anotada aquí. Un
unitario no acredita persistencia, Kafka ni reinicio de proceso. Todos los tests e IT se ejecutan en
el homelab con `scripts/remote-run.sh`; Docker no responde en local.

## 1. Evidencia de rojo antes del dominio

| Cuándo | Comando remoto | Resultado | Evidencia |
|---|---|---|---|
| 2026-12-08, antes de tocar `ordering.domain.checkout` | `bash scripts/remote-run.sh './mvnw -B test -Dtest=CheckoutSagaInvoiceStepTest -Dsurefire.failIfNoSpecifiedTests=false'` | **ROJO confirmado** (exit 1): `cannot find symbol` para `CheckoutState.ISSUING_INVOICE`, `CheckoutStep.INVOICE_*`, `CheckoutCommand.IssueInvoice`, `CheckoutCommand.WarnInvoiceRetry`, `CheckoutReply.InvoiceIssued`, `CheckoutPolicy.invoiceTimeout` y `CheckoutSagaFixture.issuing`. No fue un fallo de aserción. | Foto remota `6753125709bc` (tras un primer intento abortado por Spotless, ya aplicado); log `/tmp/red-invoice-step.log` |

El rojo debe ser de compilación por los tipos ausentes, no un fallo de aserción: es la prueba de que
el test describe el comportamiento nuevo antes de implementarlo.

Evidencia verde ya obtenida (todas en el homelab, una suite a la vez):

| Tarea | Comando remoto | Resultado |
|---|---|---|
| 1.2 / 1.3 | `./mvnw -B test -Dtest="com.codeja.master_acdc.ordering.domain.checkout.*Test,com.codeja.master_acdc.ordering.application.CheckoutCommandProcessorTest"` | **357 tests, 0 fallos**: `CheckoutSagaInvoiceStepTest` 20/20, `CheckoutSagaSnapshotTest` 173/173, `CheckoutSagaProgressTest` 68/68 |
| 2.1 | `./mvnw -B test -Dtest=CheckoutSagaPersistenceMapperTest` | **15 tests, 0 fallos** (incluye ISSUING_INVOICE y COMPLETED con retries 5) |
| 2.2 / 2.3 | `./mvnw -B verify -Dtest=NoUnitTests ... -Dit.test=SchemaIT` | **1 test, 0 fallos**: Flyway aplica V21 y la versión esperada es "21" |
| 3.1 / 3.2 | `./mvnw -B test -Dtest="CheckoutCommandMessageMapperTest,CheckoutReplyKafkaMapperTest,CheckoutRepliesListenerTest"` | **17 tests, 0 fallos** |
| 4.1 | `./mvnw -B test -Dtest="CheckoutSagaProgressTest,CheckoutProgressV2ContractTest,CheckoutProgressContractTest,CheckoutEventsOutboxMapperTest,CheckoutEventsOutboxAdapterTest"` | **170 tests, 0 fallos**: el productor serializa v2 y el contrato v2 acepta los pasos de factura |
| 5.1 | `./mvnw -B verify -Dtest=NoUnitTests ... -Dit.test=CheckoutSupportIT` | **3 tests, 0 fallos**: el drenado incluye el relay de Facturación |
| 7.1 | `bash ./verify-quality.sh --fast` | **exit 0**: specs, capas 1 y 2, 1333 unitarios, ArchUnit y `SchemaIT` en verde |

## 2. Matriz de los 42 escenarios del delta

| Delta | Scenario / DisplayName exacto | Test previsto o existente | Comprobación decisiva |
|---|---|---|---|
| billing-checkout | Respuesta pendiente sobrevive al reinicio | `BillingRelayIT` existente | Respuesta publicada con eventId, fecha, sagaId y contenido originales; una sola factura |
| billing-checkout | Fallo tras enviar permite reenviar sin duplicar emisión | `BillingRelayIT` existente | ACK antes del fallo de marcado: fila pendiente idéntica, sin segunda emisión |
| billing-checkout | Compra real solicita y emite la factura | `BillingCheckoutIsolationIT` (se reescribe como participante activo) | `IssueInvoice` publicado, una factura y una respuesta, COMPLETED, pedido/stock/dinero sin cambios |
| checkout-messaging-contracts | Canal de factura con productor de comandos activo | `BillingChannelPreparationIT` (DisplayName y aserciones de documentación actualizados) | Topics, particiones, retención, grupo `billing-checkout` y productor de Pedidos activo |
| checkout-messaging-contracts | Veneno y caída del destino de fallos no pierden comandos | `BillingDeadLettersIT` existente | DLT confirmado antes del offset; presupuestos de reintento intactos |
| checkout-orchestration | Comando de factura llega al canal contractual de Facturación | `CheckoutInvoiceCommandIT` (nuevo) | Clave sagaId, topic `billing.checkout-commands`, payload total/currency exactos, sin evento del pedido |
| checkout-orchestration | Fallo al encolar la factura revierte el avance | `CheckoutInvoiceAtomicityIT` (nuevo) | Bloqueo del insert de `IssueInvoice`: SAGA sigue CAPTURING_PAYMENT, pedido PENDING, sin evento; reintento encola una sola vez |
| checkout-orchestration | Factura emitida completa la compra durablemente | `CheckoutInvoiceCompletionIT` (nuevo) | `InvoiceIssued` real por Kafka → COMPLETED, PAID, stock descontado, sin nuevo cobro ni comando |
| checkout-orchestration | Vencimiento de factura reenvía y renueva el plazo | `CheckoutInvoiceTimeoutIT` (nuevo) | Reloj adelantado: nuevo `IssueInvoice` con misma SAGA y eventId distinto, plazo renovado, ISSUING_INVOICE |
| checkout-orchestration | Aviso de reintentos confirmado tras commit | `InvoiceRetryWarningLogAdapterTest` (nuevo), `CheckoutSagaInvoiceStepTest` | WARN solo en `afterCommit` con sagaId/orderId; rollback no lo registra; comando local una sola vez |
| checkout-orchestration | Progreso v2 cubre solicitud aviso y emisión | `CheckoutProgressIT` (nuevo método) | Pasos de factura exactos, aviso una vez, sin entradas por reintento intermedio, detalle del cliente idéntico |
| checkout-orchestration | Compra completada con Inventario real | `CheckoutCompletedIT` existente (ampliado) | ISSUING_INVOICE intermedio, COMPLETED final, una factura, una confirmación, stock descontado una vez |
| checkout-orchestration | Comandos llegan al participante correcto | `CheckoutCommandMessageMapperTest` existente (ampliado con IssueInvoice) | Cada comando al topic contractual, clave sagaId, v1 válido, sin evento del pedido |
| checkout-orchestration | Seis respuestas válidas alcanzan el coordinador | `CheckoutReplyKafkaMapperTest` existente | Las seis respuestas previas conservan sagaId y significado |
| checkout-orchestration | Respuesta de factura emitida válida alcanza el coordinador | `CheckoutReplyKafkaMapperTest` (nuevo método) | `InvoiceIssued` v1 válido, también con campos adicionales, traducido sin depender de tipos del productor |
| checkout-orchestration | Respuesta inválida no modifica la compra | `CheckoutReplyKafkaMapperTest` existente | Tipo, versión, UUID, fecha, payload y clave inválidos → veneno sin efectos |
| checkout-orchestration | Reserva cancelada se traduce sin ampliar motivos | `CheckoutReplyKafkaMapperTest` existente | RESERVATION_CANCELLED → INVENTORY_TIMEOUT |
| checkout-orchestration | Compra completada conserva reserva cobro y confirmación | `CheckoutProgressIT` existente (historia ampliada) | Historia ordenada con PAYMENT_CAPTURED, INVOICE_REQUESTED, OrderConfirmed, INVOICE_ISSUED; versiones 1 y 2 |
| checkout-orchestration | Fallos y recuperación conservan cada paso y su motivo | `CheckoutProgressRecoveryIT` existente | Cada avance con su paso y motivo; timeout no es rechazo definitivo |
| checkout-saga | Cobro aceptado confirma y solicita factura | `CheckoutSagaInvoiceStepTest` (nuevo) | ISSUING_INVOICE, plazo t+30 s, ConfirmOrder + IssueInvoice, sin Refund/Release |
| checkout-saga | Cobro aceptado duplicado durante la espera de factura | `CheckoutSagaInvoiceStepTest` | Estado, plazo, contador y cola intactos; sin comandos nuevos |
| checkout-saga | Factura emitida completa la compra | `CheckoutSagaInvoiceStepTest` | COMPLETED sin plazo, contador conservado, sin comandos |
| checkout-saga | Factura emitida duplicada tras completar se ignora | `CheckoutSagaInvoiceStepTest` | Snapshot idéntico y cola vacía |
| checkout-saga | Factura emitida fuera de la espera no reabre la compra | `CheckoutSagaInvoiceStepTest` | RESERVING_STOCK, CAPTURING_PAYMENT, compensaciones, FAILED y STUCK intactos |
| checkout-saga | Primer y segundo vencimiento reintentan sin aviso | `CheckoutSagaInvoiceStepTest` | Reenvía IssueInvoice, retries+1, plazo renovado y sin aviso/compensación |
| checkout-saga | Tercer vencimiento registra el aviso una vez | `CheckoutSagaInvoiceStepTest` | retries 3, `INVOICE_RETRY_WARNING` y `WarnInvoiceRetry` una sola vez, sin compensar |
| checkout-saga | Vencimientos posteriores no repiten el aviso | `CheckoutSagaInvoiceStepTest` | retries 4+, reenvío y ningún aviso adicional ni atasco |
| checkout-saga | Contador de reintentos se satura sin overflow | `CheckoutSagaInvoiceStepTest` | `Integer.MAX_VALUE` se conserva y el reenvío continúa |
| checkout-saga | Vencimiento de factura no produce compensación | `CheckoutSagaInvoiceStepTest` | Nunca RefundPayment/ReleaseStock/RejectOrder desde ISSUING_INVOICE |
| checkout-saga | Extraer comandos vacía la cola | `CheckoutSagaSnapshotTest` existente | Primera colección inmutable, segunda vacía |
| checkout-saga | Reinicio del orquestador desde estado | `CheckoutSagaSnapshotTest` existente (actualizado) | Restaurar CAPTURING_PAYMENT no emite nada; el cobro lleva a ISSUING_INVOICE con confirmación y factura, sin otra reserva ni cobro |
| checkout-saga | Reconstrucción de todos los estados conserva decisiones | `CheckoutSagaSnapshotTest` existente (ampliado con ISSUING_INVOICE) | Conserva sagaId, pedido, líneas, total, moneda, política, estado, plazo, retries, motivo y paso |
| checkout-saga | Reinicio de listeners completa la compra con una única solicitud de captura | `CheckoutOrchestratorRestartIT` existente (ampliado) | Aceptación pendiente tras parar listeners → ISSUING_INVOICE; `InvoiceIssued` pendiente → COMPLETED sin otro cobro ni reserva |
| checkout-saga | Cinco caminos de checkout conservan los saldos medidos | `CheckoutFailurePathsIT` existente (ampliado) | Tabla de estados/saldos; una factura en COMPLETED, ninguna en FAILED |
| checkout-saga | Fallos compensados restituyen stock y dinero | `CheckoutFailurePathsIT` existente (ampliado, semilla 2209) | 20 facturas que suman 2000.00; ninguna compra en ISSUING_INVOICE tras drenar |
| checkout-saga | Una semilla reproduce el plan de cien compras | `CheckoutWorkloadTest` existente | Misma semilla → mismo plan de 100 casos, 20 por camino |
| order-events-contract | Cuatro consumidores aceptan el progreso aditivo | `CheckoutProgressConsumersIT` existente | v1, campos extra y duplicado: solo detalle cambia, sin DLT |
| order-events-contract | Cuatro consumidores aceptan progreso v2 del productor activo | `CheckoutProgressConsumersIT` (DisplayName actualizado) y `CheckoutProgressV2ConsumerIT` de Catálogo | v2 real/mezclado con v1, deduplicación y última versión por sagaVersion/stepIndex, sin DLT |
| order-events-contract | Versiones no soportadas conservan el rechazo previo | `CheckoutProgressV2ConsumerIT` y tests de mappers existentes | v99 y ciclo de vida v2 siguen rechazados sin mutar vistas |
| order-events-contract | Progreso v2 representa solicitud aviso y factura emitida | `CheckoutProgressV2ContractTest` existente | Tres pasos, ISSUING_INVOICE/completed, retries 0/3/5/máximo y compensaciones 0..3 |
| order-events-contract | Progreso v1 no adopta vocabulario de factura | `CheckoutProgressV2ContractTest` existente | v1 idéntico; vocabulario de factura rechazado en v1 |
| order-events-contract | Progreso v2 incoherente se rechaza | `CheckoutProgressV2ContractTest` existente | Enum desconocido, retries inválidos, plazo indebido y compensación incoherente |

## 3. Verificación automática de la matriz

`openspec/changes/activate-checkout-invoice-step/check-scenarios.py` compara cada
`#### Scenario:` de `openspec/specs` (excluyendo los requisitos que este delta elimina o modifica,
que se sustituyen por los del delta) y del delta con los `@DisplayName` literales de `src/test`,
`catalog-service/src/test`, `payments-service/src/test` y `gateway/src/test`. Falla si falta uno.

## 4. Comandos remotos por tarea

Se ejecutan de uno en uno, nunca dos suites con infraestructura en paralelo.

```bash
# 1.1 / 1.2 dominio
bash scripts/remote-run.sh './mvnw -B test -Dtest=CheckoutSagaInvoiceStepTest -Dsurefire.failIfNoSpecifiedTests=false'
# 1.3 suite de dominio
bash scripts/remote-run.sh './mvnw -B test -Dtest="com.codeja.master_acdc.ordering.domain.checkout.*Test" -Dsurefire.failIfNoSpecifiedTests=false'
# 2.1 mapper de persistencia
bash scripts/remote-run.sh './mvnw -B test -Dtest=CheckoutSagaPersistenceMapperTest -Dsurefire.failIfNoSpecifiedTests=false'
# 2.3 migración
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=SchemaIT'
# 3.1 / 3.2 transporte
bash scripts/remote-run.sh './mvnw -B test -Dtest="CheckoutCommandMessageMapperTest,CheckoutReplyKafkaMapperTest" -Dsurefire.failIfNoSpecifiedTests=false'
# 4.1 progreso v2
bash scripts/remote-run.sh './mvnw -B test -Dtest="CheckoutSagaProgressTest,CheckoutProgressV2ContractTest,CheckoutEventsOutboxMapperTest" -Dsurefire.failIfNoSpecifiedTests=false'
# 5.x soporte, IT de factura y reinicio
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test="CheckoutCompletedIT,BillingCheckoutIsolationIT,BillingChannelPreparationIT,CheckoutProgressConsumersIT,CheckoutInvoiceProgressSupportIT,CheckoutHttpAtomicityIT,OrderPreparationTransactionBoundaryIT,CheckoutProgressIT,CheckoutProgressAtomicityIT"'
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutInvoiceCommandIT,CheckoutInvoiceAtomicityIT,CheckoutInvoiceCompletionIT,CheckoutInvoiceTimeoutIT'
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutOrchestratorRestartIT'
# 6.1 documentación
bash scripts/remote-run.sh './mvnw -B test -Dtest=CheckoutMessagingContractDocumentationTest -Dsurefire.failIfNoSpecifiedTests=false'
# 7.1 verify
bash ./verify-quality.sh --fast
# 7.2 regresión completa en serie (ver tasks.md)
```

## 5. Resumen final

**Estado: apply completo; `--fast` y la regresión de 7.2 en verde.** No se ejecutó `--full` ni se
archivó ni se hizo commit. La ventana protegida está cerrada y las tres secciones de
`person/security-matrix-guardian.md` están aplicadas por la persona.

### Tareas cerradas

- [x] 1.1, 1.2, 1.3 — test de transición primero (rojo confirmado) y dominio ISSUING_INVOICE.
- [x] 2.1, 2.2, 2.3 — mapper, V21 y `SchemaIT` "21".
- [x] 3.1, 3.2 — `IssueInvoice` en el outbox y `InvoiceIssued` en la frontera de respuestas.
- [x] 4.1 — productor de progreso v2.
- [x] 5.1 — `CheckoutSupport` drena el relay de Facturación.
- [x] 6.4 — `person/context-map.md` ya existía; queda para revisión humana.
- [x] 5.2 — IT de la entrega anterior y literales v1→v2 corregidos; 26 pruebas verdes en el
  subconjunto (incluye `CheckoutInvoiceProgressSupportIT` con un pedido PAID sembrado sin progreso
  real para que el fixture v2 sea la única historia).
- [x] 5.3 — `CheckoutFailurePathsSupport` drena Facturación; `CheckoutFailurePathsIT` con semilla
  2209: 2 pruebas verdes, 20 facturas que suman 2000.00.
- [x] 5.4 — `CheckoutOrchestratorRestartIT`: una `InvoiceIssued` pendiente durante la parada lleva a
  COMPLETED sin otro cobro ni otra reserva; 2 pruebas verdes.
- [x] 6.1 — `docs/events.md` actualizado; `CheckoutMessagingContractDocumentationTest` 4/4.
- [x] 6.2 — sección de activación en `docs/lab-s22.md`, marcada pendiente de revisión humana, con el
  límite del reembolso con factura pendiente.
- [x] 6.3 — `workspace.dsl` con IssueInvoice → Facturación → InvoiceIssued → COMPLETED en la vista
  `CheckoutConfirmado`, usando relaciones existentes.
- [x] 7.1 — `verify-quality.sh --fast` exit 0 (49 changes, unitarios, capas 1 y 2, ArchUnit, `SchemaIT`).
- [x] 7.2 — regresión completa en serie en el homelab:
  - raíz (`billing`, `ordering`, `identity`, `inventory`): **928 pruebas, 0 fallos**;
  - `CheckoutFailurePathsIT` con Pagos empaquetado y semilla 2209: **2 pruebas, 0 fallos**,
    distribución 20/20/20/20/20, cuatro facturas por COMPLETED, total 2000.00;
  - consumidores de Catálogo (`CheckoutProgressV2ConsumerIT`, `OrderEventsConsumerIT`): **11, 0 fallos**;
  - Pagos (`PaymentCheckoutCaptureIT`, `PaymentCheckoutSilentIT`, `PaymentCheckoutRestartIT`,
    `PaymentCheckoutCompensationIT`): **20, 0 fallos**.
- [x] 7.3 — `openspec validate --strict` en verde y script de escenarios: **695 escenarios con
  `@DisplayName` literal**.

### Verificación adicional

- `SecurityMatrixIT`: **230, 0 fallos** tras aplicar la sección 3 de
  `person/security-matrix-guardian.md` (política con `invoiceTimeout`, progreso v2/versión 2 y
  `seedCheckout` procesando `InvoiceIssued`).
- IT nuevos de factura: `CheckoutInvoiceCommandIT`, `CheckoutInvoiceCompletionIT`,
  `CheckoutInvoiceAtomicityIT` y `CheckoutInvoiceTimeoutIT`, más
  `InvoiceRetryWarningLogAdapterTest` (3 unitarios). Todos verdes.
- `graphify update .`: 14.556 nodos, 35.156 aristas. Spotless aplicado.

### Decisiones tomadas sin consulta

Ver `design.md` («Decisiones tomadas sin consulta»): valor por defecto `PT30S` en la anotación para
no editar `application.properties`; CHECK de `retries` de V21 también admite COMPLETED para
conservar el contador; aviso `WarnInvoiceRetry` con el patrón after-commit de la alerta de
compensación; evidencia roja antes del dominio.

### Propuestas de `person/` pendientes

- `person/context-map.md` — aplicar la relación 5c y las dos frases de Facturación. Es la única
  propuesta pendiente.
- `person/security-matrix-guardian.md` — **aplicada completa** por la persona (política con
  `invoiceTimeout`, progreso v2/versión 2 y `seedCheckout` procesando `InvoiceIssued`).
- La ventana de `SchemaIT.java` ("21") está cerrada por la persona.

### Riesgos

- `--full` no se ha ejecutado (lo lanza una persona antes del PR): quedan sin ejecutar en esta
  sesión PIT, cobertura, matrices completas y el `validate` de Structurizr. `workspace.dsl` solo se
  revisó a mano.
- El reembolso de un PAID con factura pendiente sigue sin bloquearse: la factura se emite igualmente
  y la rectificativa es futura (límite conocido, documentado en el diseño y en `docs/lab-s22.md`).
- La espera de factura comparte disponibilidad con ordering-service (ADR 0022); no es un
  aislamiento. Un vencimiento cada 30 s mantiene la SAGA en ISSUING_INVOICE sin agotarse.
- `docs/lab-s22.md` está marcado «pendiente de revisión humana»; las cifras de la entrega
  preparatoria se conservan como históricas y no deben leerse como estado actual.
- Rollback: antes de desplegar el productor v2 no hay vuelta a lectores solo-v1 sin el
  procedimiento descrito en el diseño; los topics, tablas y contratos aditivos se conservan.
