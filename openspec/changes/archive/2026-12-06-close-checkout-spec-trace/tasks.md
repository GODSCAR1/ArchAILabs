# Tasks

Estas tareas son para un apply posterior a la revisión humana. Ninguna está implementada por esta propuesta. Ejecutar suites secuencialmente y siempre en el homelab; si no responde, detenerse sin ejecutar tests locales.

## 1. Pagos: regresión roja y corrección mínima

- [x] 1.1 Añadir primero en `payments-service/src/test/java/com/codeja/master_acdc/payments/infrastructure/adapters/in/messaging/KafkaConsumerFailureHandlingTest.java` la regresión con `@DisplayName("Fin de procesamiento libera el presupuesto en memoria")`: dejar `recoveryFailed` pendiente, revocar/perder asignación y comprobar ausencia de seguimiento y nueva espera de 100 ms. Verificar **antes de editar producción** con el comando rojo indicado abajo y guardar informe con fallo de aserción por estado retenido/500 ms; compilación o entorno fallidos no cuentan.
- [x] 1.2 Después del rojo, corregir únicamente `payments-service/src/main/java/com/codeja/master_acdc/payments/infrastructure/adapters/in/messaging/KafkaConsumerFailureHandling.java` y `KafkaConsumerFailurePolicy.java` según ordering 4a: liberar contadores, mapas y espera correspondiente al terminar/recuperar/revocar/perder/cerrar, con cierre `AutoCloseable` y limpieza total de la política. No cambiar categorías, constantes ni presupuestos. Verificar la misma regresión ahora verde y `KafkaConsumerFailurePolicyTest`, conservando todas sus aserciones.
- [x] 1.3 Completar la matriz del test del manejador para siguiente offset tras éxito, recuperación DLT confirmada, revocación, pérdida y cierre; comprobar limpieza total, aislamiento de otros grupos y presupuesto nuevo, manteniendo `@DisplayName("Fin de procesamiento libera el presupuesto en memoria")`. Verificar también `should_keep_budget_exhausted_when_recovery_fails` y esperas 100/200/400 y 500…30000 ms; un DLT fallido no debe liberar estado.
- [x] 1.4 Añadir en `payments-service/src/test/java/com/codeja/master_acdc/payments/infrastructure/config/PaymentCheckoutKafkaConfigurationTest.java` un test mínimo de destrucción del bean real, con `@DisplayName("Cerrar el consumidor de Pagos libera su seguimiento")`, sin bases ni otro contexto de integración. Verificar que el cierre inferido de `AutoCloseable` se ejecuta y elimina seguimiento; ejecutar los tres tests unitarios de este grupo con el comando verde.
- [x] 1.5 **PERSONA, solo si 1.4 demuestra que hace falta configuración protegida:** en `payments-service/src/main/java/com/codeja/master_acdc/payments/infrastructure/config/PaymentCheckoutKafkaConfiguration.java`, conectar exclusivamente la limpieza del mismo manejador al cierre/ciclo de vida que falte, sin cambiar topics, grupos, ACK, DLT ni reintentos. Verifica 1.4 y `PaymentCheckoutKafkaConfigurationTest`. Si no hace falta editarlo, registrar «sin cambio de configuración: cierre inferido probado» y no tocarlo. Un guardián o ruta protegida adicional bloquea apply hasta una nueva tarea PERSONA con el diff exacto; no modificar `scripts/protected-tests.txt`.
  - Sin cambio de configuración: cierre inferido probado. El bean `@Bean` de `PaymentCheckoutKafkaConfiguration` se destruye con el `close()` inferido de `AutoCloseable`; el test de 1.4 lo demuestra con un contexto Spring mínimo y sin editar la configuración. Ese test vive en `KafkaConsumerFailureHandlingTest` (mismo paquete que los lectores package-private `isTracking`/`hasTracking`) y registra la configuración real; no usa reflexión, `setAccessible` ni supresiones.

Comando para demostrar el rojo de 1.1 (elegir el método nuevo concreto al escribir el test):

```bash
bash scripts/remote-run.sh 'cd payments-service && bash ./mvnw -B test -Dtest=KafkaConsumerFailureHandlingTest'
```

Comando verde del grupo:

```bash
bash scripts/remote-run.sh 'cd payments-service && bash ./mvnw -B test -Dtest=KafkaConsumerFailureHandlingTest,KafkaConsumerFailurePolicyTest,PaymentCheckoutKafkaConfigurationTest'
```

## 2. Atomicidad de la respuesta con reentrega

- [x] 2.1 Añadir en `src/test/java/com/codeja/master_acdc/ordering/CheckoutAtomicityIT.java` `should_rollback_and_reapply_reply_when_local_effect_fails` parametrizado para publicación al confirmar, escritura de rechazo y encolado remoto, con `@DisplayName("Fallo al aplicar efecto local revierte el avance")`. Verificar snapshot completo sin cambios tras la excepción, reentrega correcta al retirar el fallo y ausencia de duplicados al repetir; conservar las pruebas existentes y spies comunes.
- [x] 2.2 Ejecutar el IT anterior en el homelab y revisar sus casos en Failsafe; verifica el escenario exacto y las aserciones de pedido, SAGA, versiones, historial, mensajes y stock, no solo que el nombre exista.

```bash
bash scripts/remote-run.sh 'bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutAtomicityIT -Dspotbugs.skip -Dpmd.skip'
```

## 3. Compensaciones en ambos participantes

- [x] 3.1 Añadir en `src/test/java/com/codeja/master_acdc/inventory/InventoryCheckoutCompensationIT.java` la matriz normal/duplicada/anticipada/acción tardía con `@DisplayName("Compensación duplicada o anterior a su acción")`; verificar una respuesta por procesamiento, estado durable RELEASED y stock sin unidades extra. No renombrar ni debilitar los tests de `inventory`.
- [x] 3.2 Añadir la misma matriz en `payments-service/src/test/java/com/codeja/master_acdc/payments/PaymentCheckoutCompensationIT.java` con `@DisplayName("Compensación duplicada o anterior a su acción")`; verificar respuestas durables, marca anticipada, cobro neto cero y como máximo una anulación. No renombrar ni debilitar los tests de `payments-checkout`.
- [x] 3.3 Ejecutar los dos IT de este grupo secuencialmente con los comandos siguientes; la evidencia conjunta verifica «cada participante», sin consultar tablas ajenas ni presentar una respuesta simulada como dinero medido.

```bash
bash scripts/remote-run.sh 'bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=InventoryCheckoutCompensationIT -Dspotbugs.skip -Dpmd.skip'
```

```bash
bash scripts/remote-run.sh 'cd payments-service && bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=PaymentCheckoutCompensationIT -Dspotbugs.skip -Dpmd.skip'
```

## 4. Cancelación PAID con y sin SAGA

- [x] 4.1 Añadir en `src/test/java/com/codeja/master_acdc/ordering/CheckoutCancellationIT.java` `should_preserve_paid_order_when_cancellation_has_or_has_no_saga`, parametrizado con/sin SAGA y `@DisplayName("Pedido PAID no admite cancelación con ni sin SAGA")`. Verificar precondiciones PAID y asociación, HTTP 409/type `https://api.master-acdc.dev/problems/order-not-cancellable`, snapshot íntegro sin efectos, ningún comando de liberación/devolución ni autorización HTTP. No cambiar `OrderCancellationIT`, la matriz de seguridad ni la caracterización.
- [x] 4.2 Ejecutar `CheckoutCancellationIT` y `OrderCancellationIT` en el homelab; verificar ambos casos nuevos y conservar el escenario legado y el de compras terminadas con sus nombres actuales.

```bash
bash scripts/remote-run.sh 'bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutCancellationIT,OrderCancellationIT -Dspotbugs.skip -Dpmd.skip'
```

## 5. Evidencia de los requisitos de reemplazo

- [x] 5.1 Verificar sin editar los tests documentales `CheckoutMessagingContractDocumentationTest` y `OrderEventsContractDocumentationTest` con `@DisplayName("DLT y reintentos quedan definidos con el orquestador activo")` y `@DisplayName("Contrato de rechazo y su productor activo")`; verificar asimismo `CheckoutCommandProcessorTest` y `OrderTest` con `@DisplayName("Confirmación orquestada conserva origen e importe")`. Ejecutar el comando unitario de raíz siguiente y conservar nombres y aserciones.
- [x] 5.2 Añadir en `src/test/java/com/codeja/master_acdc/ordering/OrderRejectedProjectionIT.java` un caso con `@DisplayName("Consumidores activos aceptan rechazo con campos adicionales")`, enviando sobre y payload ampliados a los tres consumidores reales de ordering. Verificar resumen/detalle REJECTED, historial, ventas diarias sin contribución, ausencia de DLT y pedido/stock sin cambios. Ejecutarlo junto con `CheckoutCompletedIT`, que verifica origen e importe persistidos.
- [x] 5.3 Ejecutar sin editar Catálogo `catalog.infrastructure.adapters.in.messaging.OrderEventMessageContractTest` y `OrderEventMessageMapperTest`; su caso `should_map_release_when_canonical_rejection_example_arrives` completa la evidencia del cuarto consumidor con campos adicionales y RELEASE. Ejecutar también `OrderRejectedConsumerIT` y `ProductSalesViewIdempotencyIT` con los comandos siguientes. No cambiar contratos, fixtures copiados ni configuración de errores de Catálogo.
- [x] 5.4 Revisar los cuatro deltas contra la matriz de `design.md`: cuatro requirements retirados con Reason/Migration, garantías vigentes conservadas y los dos escenarios futuros diferidos a change 6/paso 9. Verificar `openspec validate close-checkout-spec-trace --strict` y `bash scripts/spec-trace.sh`; comprobar expresamente los cuatro nombres de escenarios de los deltas, ya que spec-trace solo recorre specs principales. No tocar specs principales ni archives.

```bash
bash scripts/remote-run.sh 'bash ./mvnw -B test -Dtest=CheckoutMessagingContractDocumentationTest,OrderEventsContractDocumentationTest,CheckoutCommandProcessorTest,OrderTest'
```

```bash
bash scripts/remote-run.sh 'bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=OrderRejectedProjectionIT,CheckoutCompletedIT -Dspotbugs.skip -Dpmd.skip'
```

```bash
bash scripts/remote-run.sh 'cd catalog-service && bash ./mvnw -B test -Dtest=OrderEventMessageContractTest,OrderEventMessageMapperTest'
```

```bash
bash scripts/remote-run.sh 'cd catalog-service && bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=OrderRejectedConsumerIT,ProductSalesViewIdempotencyIT -Dspotbugs.skip -Dpmd.skip'
```

## 6. Integración final y cierre de apply

- [x] 6.1 Ejecutar todos los IT de `ordering` e `identity`, además de Inventario, con el comando de raíz siguiente: los cambios de tests de pedidos/eventos requieren la suite completa de ambos módulos. Revisar Failsafe sin fallos, sin omisiones y sin contextos añadidos; las pruebas exactas de los grupos 2–5 deben figurar ejecutadas.
- [x] 6.2 Ejecutar el pipeline completo de `payments-service` en el homelab; verificar todos sus IT, especialmente compensación, reinicio, DLT y publicación, y los unitarios de limpieza. Mantener guardianes `PaymentAuthorizationIT` y `PaymentRestartIT` intactos.
- [x] 6.3 Ejecutar `graphify update .` tras modificar código y formato con Spotless; revisar `git diff --check` y el diff para confirmar que solo se cambian las rutas previstas. Verifica los tests de los grupos anteriores después de cualquier ajuste; si una firma rompe un guardián, detenerse, sin sobrecargas de compatibilidad ni supresiones.
- [x] 6.4 Ejecutar `bash ./verify-quality.sh --fast` con timeout mínimo de 600 s, dejarlo verde y resumir su salida, incluidos ArchUnit, unitarios y SchemaIT. Verificar además `bash scripts/spec-trace.sh` y `openspec validate close-checkout-spec-trace --strict`; no confundir validación del plan con ejecución de tests.

```bash
bash scripts/remote-run.sh 'bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false "-Dit.test=**/ordering/**/*IT,**/identity/**/*IT,**/inventory/**/*IT" -Dspotbugs.skip -Dpmd.skip'
```

```bash
bash scripts/remote-run.sh 'cd payments-service && bash ./mvnw -B verify'
```

`verify-quality.sh` delega al homelab cuando está configurado. Si no puede hacerlo, usar `bash scripts/remote-run.sh 'bash ./verify-quality.sh --fast'`, sin ejecutar Maven local. Para consultar evidencia, usar `bash scripts/remote-run.sh 'tail -100 <ruta-del-informe>'`; informes de servicios en `<servicio>/target/surefire-reports/` y `<servicio>/target/failsafe-reports/`, los de raíz en `target/`.

## Workflow follow-up

- **PERSONA:** tras revisar el PR, sincronizar/archivar; el agente no ejecuta esa operación ni edita las specs principales.
- Change 6: volver a especificar «Reinicio real con cobro único» y probar al orquestador con cobro observado, no solo al participante de Pagos.
- Change del paso 9: volver a especificar «Fallos compensados restituyen stock y dinero» y medir las invariantes integradas.
