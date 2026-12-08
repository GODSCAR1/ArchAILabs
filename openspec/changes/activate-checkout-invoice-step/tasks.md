# Tasks

> Todos los tests en el homelab con `remote-run` (Docker no responde en local). Ventana protegida: solo
> `src/test/java/com/codeja/master_acdc/SchemaIT.java` (expectativa "21"). El resto de la zona protegida
> va como propuesta en `person/`.

## 1. Tests de transición de `CheckoutSaga` (primero, en rojo)

- [x] 1.1 Escribir `CheckoutSagaInvoiceStepTest` en `ordering.domain.checkout` con los escenarios de transición: cobro aceptado → ISSUING_INVOICE con `ConfirmOrder` e `IssueInvoice`; `InvoiceIssued` → COMPLETED; vencimientos 1, 2, 3 (aviso) y 4+ (sin aviso repetido); saturación del contador en `Integer.MAX_VALUE`; duplicados y tardíos; y que nada en ISSUING_INVOICE produce `RefundPayment`/`ReleaseStock`/`RejectOrder`. Verificación: rojo porque el dominio aún no tiene los tipos (`mvnw` falla en compilación), `bash scripts/remote-run.sh './mvnw -B test -Dtest=CheckoutSagaInvoiceStepTest -Dsurefire.failIfNoSpecifiedTests=false'`.
- [x] 1.2 Implementar en el dominio `ordering.domain.checkout`: `CheckoutState.ISSUING_INVOICE`, `CheckoutStep.{INVOICE_REQUESTED,INVOICE_RETRY_WARNING,INVOICE_ISSUED}`, `CheckoutCommand.IssueInvoice` y `CheckoutCommand.WarnInvoiceRetry` (local), `CheckoutReply.InvoiceIssued`, `CheckoutPolicy.invoiceTimeout`, transiciones de `PaymentCaptured`/`InvoiceIssued`/timeout y coherencia de reconstrucción. Verificación: `CheckoutSagaInvoiceStepTest` en verde con `@DisplayName("<nombre exacto>")`, `bash scripts/remote-run.sh './mvnw -B test -Dtest=CheckoutSagaInvoiceStepTest -Dsurefire.failIfNoSpecifiedTests=false'`.
- [x] 1.3 Ejecutar toda la suite de dominio del checkout y los tests afectados por el cambio de firma de `CheckoutPolicy` (5 plazos). Verificación: `bash scripts/remote-run.sh './mvnw -B test -Dtest="com.codeja.master_acdc.ordering.domain.checkout.*Test" -Dsurefire.failIfNoSpecifiedTests=false'`.

## 2. Persistencia y migración V21

- [x] 2.1 Actualizar `CheckoutSagaPersistenceMapper` para leer/escribir `invoiceTimeout` en la política y serializar `ISSUING_INVOICE`/contador. Verificación: `CheckoutSagaPersistenceMapperTest` en verde, `bash scripts/remote-run.sh './mvnw -B test -Dtest=CheckoutSagaPersistenceMapperTest -Dsurefire.failIfNoSpecifiedTests=false'`.
- [x] 2.2 Crear `V21__activate_checkout_invoice_step.sql` (expandir, sin tocar V19/V20): `invoiceTimeout=PT30S` en `policy` de todas las filas, `ISSUING_INVOICE` en el CHECK de `state`, `retries` sin tope solo en ISSUING_INVOICE (`0..3` en compensaciones) y `billing.checkout-commands` en el CHECK de topics del outbox. Verificación: migración aplica desde V20 sin errores en `SchemaIT`.
- [x] 2.3 Actualizar `SchemaIT` a la expectativa de versión "21" (única ruta con ventana abierta). Verificación: `bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=SchemaIT'`.

## 3. Transporte: IssueInvoice e InvoiceIssued

- [x] 3.1 Añadir el caso `IssueInvoice → billing.checkout-commands` al discriminador de topics de `CheckoutCommandKafkaRelay` y a su mapper de comando, con payload `total`/`currency` exactos y clave sagaId. Verificación: test unitario del relay/mapper, `bash scripts/remote-run.sh './mvnw -B test -Dtest=CheckoutCommandKafkaRelayTest -Dsurefire.failIfNoSpecifiedTests=false'`.
- [x] 3.2 Reconocer `InvoiceIssued` v1 en el consumidor de respuestas (`ordering.checkout-replies`) y traducirlo a `CheckoutReply.InvoiceIssued`; inválido → veneno, saga inexistente → anomalía. Verificación: test del mapper/listener de respuestas, `bash scripts/remote-run.sh './mvnw -B test -Dtest="CheckoutReplies*Test" -Dsurefire.failIfNoSpecifiedTests=false'`.

## 4. Productor de progreso v2

- [x] 4.1 Emitir `order.checkout-progressed.v2` para todos los pasos y registrar solo `INVOICE_REQUESTED`, `INVOICE_RETRY_WARNING` (una vez) e `INVOICE_ISSUED` para la factura. Verificación: `CheckoutSagaProgressTest` y el test de contrato v2, `bash scripts/remote-run.sh './mvnw -B test -Dtest="CheckoutSagaProgressTest,CheckoutProgressV2ContractTest" -Dsurefire.failIfNoSpecifiedTests=false'`.

## 5. Soporte de tests, invariantes y reinicio

- [x] 5.1 Ampliar `CheckoutSupport.settleCheckout` para drenar también el relay de Facturación. Verificación: los IT que drenan el checkout alcanzan el punto fijo, `bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutSupportIT'`.
- [x] 5.2 Ajustar los IT de la entrega anterior que esperaban COMPLETED sin factura o «sin productor activo»: `CheckoutCompletedIT`, `BillingCheckoutIsolationIT`, `BillingChannelPreparationIT`, `CheckoutProgressConsumersIT` y `CheckoutInvoiceProgressSupportIT`. Además, cambiar de v1 a v2 en los tests que comprueban literalmente `order.checkout-progressed.v1` porque el productor ahora emite v2: `CheckoutHttpAtomicityIT`, `OrderPreparationTransactionBoundaryIT`, `CheckoutProgressIT`, `CheckoutProgressAtomicityIT`, `CheckoutEventsOutboxAdapterTest`, `SecurityMatrixCheckoutOperations`, `BillingCheckoutIsolationIT` y `CheckoutSupport.progressRows` (grep en `src/test`; en `catalog-service/src/test` los ejemplos v1 siguen siendo fixtures de compatibilidad y no aserciones del productor). Cambiar v1 por v2 donde el productor emite v2 no es debilitar; quitar la comprobación sí lo sería. Ninguna aserción se debilita. Verificación: `bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test="CheckoutCompletedIT,BillingCheckoutIsolationIT,BillingChannelPreparationIT,CheckoutProgressConsumersIT,CheckoutInvoiceProgressSupportIT,CheckoutHttpAtomicityIT,OrderPreparationTransactionBoundaryIT,CheckoutProgressIT,CheckoutProgressAtomicityIT"'`.
- [x] 5.3 Ampliar las invariantes de `CheckoutFailurePathsIT` sin rebajar las existentes: tras drenar, ninguna compra en ISSUING_INVOICE; cada COMPLETED con exactamente una fila en `billing_invoice` (sagaId, total = importe fijado, COP); cada FAILED sin ninguna; con semilla 2209, 20 facturas que suman 2000.00. La consulta a `billing_invoice` solo en `src/test`. Verificación: `bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutFailurePathsIT -Dcheckout.failure.seed=2209'`.
- [x] 5.4 Reinicio honesto: ampliar `CheckoutOrchestratorRestartIT` (o nuevo `CheckoutInvoiceRestartIT`) para que una `InvoiceIssued` pendiente durante la parada lleve a COMPLETED sin otro cobro ni otra reserva. Verificación: `bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutOrchestratorRestartIT'`.

## 6. Documentación y propuestas de zona protegida

- [x] 6.1 Actualizar `docs/events.md`: productor de `IssueInvoice` activo, `InvoiceIssued` interpretado por el coordinador y progreso v2 activo. Verificación: `CheckoutMessagingContractDocumentationTest` coteja la sección con los contratos, `bash scripts/remote-run.sh './mvnw -B test -Dtest=CheckoutMessagingContractDocumentationTest -Dsurefire.failIfNoSpecifiedTests=false'`.
- [x] 6.2 Añadir a `docs/lab-s22.md` la sección del paso 10 con evidencia factual (orden respecto al pivote, tipo de paso reintentable, por qué no falla por negocio, qué pasa si Facturación no responde, los tests que lo demuestran), marcada «pendiente de revisión humana», más el límite del reembolso con factura pendiente. Verificación: revisión humana del documento.
- [x] 6.3 Actualizar `docs/architecture/workspace.dsl` con los pasos IssueInvoice → Facturación → InvoiceIssued → COMPLETED en la vista del checkout confirmado, usando solo relaciones existentes (diagramas los regenera la persona). Verificación: revisión humana; `validate` de Structurizr corre en `verify-quality.sh --full`.
- [x] 6.4 Crear `person/context-map.md` con la propuesta de edición de `docs/domain/context-map.md` (relación 5c: de «activación pendiente» a participante y orquestador conectados a POST `/api/orders` 202). Verificación: lo aplica una persona, no el apply.

## 7. Verify final

- [x] 7.1 `bash ./verify-quality.sh --fast` en verde (specs, capas 1 y 2, unitarios, ArchUnit de raíz y servicios, `SchemaIT`).
- [x] 7.2 Antes de cerrar, regresión completa en serie en el homelab (nunca dos suites en paralelo): IT de `ordering`, `identity`, `inventory` y `billing`; `CheckoutFailurePathsIT` con semilla 2209 empaquetando Pagos en el mismo payload; IT de consumidores de Catálogo; y `PaymentCheckoutCaptureIT`, `PaymentCheckoutSilentIT`, `PaymentCheckoutRestartIT` y `PaymentCheckoutCompensationIT` desde `payments-service`.
  ```bash
  bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test="com.codeja.master_acdc.billing.**.*IT,com.codeja.master_acdc.ordering.**.*IT,com.codeja.master_acdc.identity.**.*IT,com.codeja.master_acdc.inventory.**.*IT"'
  bash scripts/remote-run.sh '(cd payments-service && bash ./mvnw -B clean package -DskipTests) && ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutFailurePathsIT -Dcheckout.failure.seed=2209'
  bash scripts/remote-run.sh './mvnw -f catalog-service/pom.xml -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutProgressV2ConsumerIT,OrderEventsConsumerIT'
  bash scripts/remote-run.sh 'cd payments-service && bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test="PaymentCheckoutCaptureIT,PaymentCheckoutSilentIT,PaymentCheckoutRestartIT,PaymentCheckoutCompensationIT"'
  ```
  Cada comando termina en verde antes de lanzar el siguiente; los informes remotos se leen con `bash scripts/remote-run.sh 'tail -100 target/failsafe-reports/<clase>-output.txt'`.
- [x] 7.3 `openspec validate activate-checkout-invoice-step --strict` en verde antes de entregar (no implementar nada en esta fase).

## Workflow follow-up

- Una persona revisa `person/context-map.md` y aplica la actualización de `docs/domain/context-map.md` (relación 5c) y cierra la ventana de `SchemaIT.java`.
- Una persona ejecuta `verify-quality.sh --full` y el archivo del change tras la revisión del PR.
