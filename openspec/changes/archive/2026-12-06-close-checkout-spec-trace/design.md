# Design

## Context

Véase `proposal.md`, sección Why. El árbol estaba limpio al comenzar. Esta entrega solo genera planificación; no se ha ejecutado ni modificado ningún test Java.

Fuentes contrastadas: las seis specs afectadas por los nueve nombres, `scripts/spec-trace.sh`, `scripts/protected-tests.txt`, `docs/events.md`, `docs/lab-s22-enunciado.md` y los tests e implementaciones citados abajo. El grafo se consultó primero y sus indicios se confirmaron en los archivos.

`spec-trace.sh:10-40` lee escenarios de las specs principales y solo exime requirements completos declarados `REMOVED` en changes activos. No construye una vista con deltas `MODIFIED` ni comprueba los escenarios nuevos de deltas. Un nombre presente no demuestra que se hayan ejecutado las aserciones.

## Goals / Non-Goals

**Goals:**
- Resolver individualmente los nueve escenarios sin convertir una prueba parcial en aceptación completa.
- Preservar evidencia existente y añadir únicamente los casos que faltan.
- Demostrar primero en rojo la retención de seguimiento de Pagos y corregir su ciclo de vida como ordering 4a.
- Terminar la implementación futura con trazabilidad y Verify verdes y evidencia remota de los IT pertinentes.

**Non-Goals:**
- No restaurar el checkout HTTP anterior ni simular como realizado un reinicio del orquestador con pruebas de reconstrucción.
- No crear una biblioteca compartida de políticas, dependencias, configuración nueva o abstracciones para deduplicar tests.
- No decidir hotspots abiertos: la cancelación PAID se caracteriza según ADR 0021 y las specs vigentes, sin diseñar la devolución de H7.

## Decisions

### 1. Matriz completa de resolución

Prefijos usados para abreviar rutas:
- `R`: `src/test/java/com/codeja/master_acdc/`.
- `P`: `payments-service/src/test/java/com/codeja/master_acdc/`.
- `C`: `catalog-service/src/test/java/com/codeja/master_acdc/`.

| Capacidad y escenario original | Salida | Evidencia y decisión |
|---|---|---|
| checkout-messaging-contracts — DLT y reintentos quedan definidos sin consumidores nuevos | c | `R/ordering/infrastructure/adapters/out/events/CheckoutMessagingContractDocumentationTest.java:59-78` ya prueba el documento con `@DisplayName("DLT y reintentos quedan definidos con el orquestador activo")`. `docs/events.md:297-309` declara activos los tres consumidores. Retirar «Fallos futuros de checkout con política común» y añadir el requisito vigente; conservar test, aserciones y nombre actual, no volver al nombre falso. |
| checkout-saga — Fallo al aplicar efecto local revierte el avance | b | `R/ordering/CheckoutAtomicityIT.java` prueba por separado fallo de encolado, publicación al confirmar y escritura al rechazar, pero no reentrega tras el fallo con comparación completa de datos. Añadir una prueba parametrizada con el nombre exacto, sin alterar ni renombrar las existentes. |
| checkout-saga — Compensación duplicada o anterior a su acción | b | `R/inventory/InventoryCheckoutCompensationIT.java` y `P/payments/PaymentCheckoutCompensationIT.java` tienen casos separados normal/duplicada/anticipada/tardía con nombres válidos para sus propias capacidades. Ninguno cubre por sí solo el escenario transversal. Añadir en cada participante una matriz de cuatro casos con el nombre exacto; no apropiarse del nombre de un escenario existente. |
| checkout-saga — Reinicio real con cobro único | d | La persona decidió diferirlo: Reason «se vuelve a especificar en el change 6». `PaymentCheckoutRestartIT` es reinicio del participante, no del orquestador; `CheckoutSagaSnapshotTest` reconstruye dominio, no demuestra cobro integrado único. Retirar el requisito de aceptación futura, sin retirar esos tests. |
| checkout-saga — Fallos compensados restituyen stock y dinero | d | La persona decidió diferirlo: Reason «se vuelve a especificar en el change del paso 9». Los IT actuales de ordering inyectan respuestas de Pagos; no observan dinero real del participante. Se retira junto con el escenario anterior, ambos del mismo requisito «Recuperación durable e invariantes de la compra». No se presenta la restitución integrada como probada. |
| order-event-publication — Confirmación HTTP conserva origen PAYING | c | ADR 0021 §9 y change 4b retiraron esa entrada. Retirar «Confirmación conserva importe y origen reales» y reemplazar solo la parte vigente por «Confirmación orquestada conserva importe fijado». Conservar íntegro «Confirmación orquestada conserva origen e importe», cubierto por `R/ordering/application/CheckoutCommandProcessorTest.java` y `R/ordering/domain/model/OrderTest.java`; `R/ordering/CheckoutCompletedIT.java` confirma además el mensaje persistido y stock. Los esquemas históricos PAYING no cambian. |
| order-events-contract — Contrato de rechazo precede a su publicación productiva | c | `R/ordering/infrastructure/adapters/out/events/OrderEventsContractDocumentationTest.java:88-110` ya usa `@DisplayName("Contrato de rechazo y su productor activo")`; `docs/events.md:112-124` documenta el productor y cuatro consumidores. Retirar la prohibición temporal y añadir el contrato vigente sin debilitar compatibilidad aditiva ni secuencia de despliegue. |
| ordering — Pedido PAID no admite cancelación con ni sin SAGA | b | `R/ordering/OrderCancellationIT.java:61-73` solo cubre PAID legado; `R/ordering/CheckoutCancellationIT.java:126-152` cubre compras terminadas pero no PAID sin SAGA. Añadir en esta última clase una prueba parametrizada con/sin SAGA con el nombre exacto y snapshot completo. No renombrar ninguno de los dos tests. |
| payments-checkout — Fin de procesamiento libera el presupuesto en memoria | b + corrección autorizada | `P/payments/infrastructure/adapters/in/messaging/KafkaConsumerFailureHandlingTest.java:90-143` solo comprueba reinicio a 100 ms tras recuperación/revocación/pérdida. El manejador de Pagos elimina el contador de la política al perder asignación, pero conserva `pendingByPartition`, `failedRecoveries` y `recoveryWaitDue`; carece de cierre como el de ordering. Añadir primero una regresión roja y luego la corrección mínima descrita en §4, con el nombre exacto. |

No hay caso a: los candidatos observados tienen otro alcance o ya tienen nombres verdaderos que deben conservarse. Un renombre solo para satisfacer el grep perdería trazabilidad o fingiría cobertura.

### 2. Retiradas y reemplazos explícitos, no supresiones

La persona autorizó `REMOVED` con reemplazos porque `MODIFIED` solo eliminaría el bloqueo después de una sincronización humana. Los cuatro deltas son:

| Capacidad | Requirement retirado | Garantía que queda |
|---|---|---|
| checkout-messaging-contracts | Fallos futuros de checkout con política común | Nuevo «Fallos de checkout con consumidores activos»: mismos DLT y política, sin prohibición vencida. |
| checkout-saga | Recuperación durable e invariantes de la compra | Se difiere su aceptación integrada completa, explícitamente. Los otros 19 requisitos, así como persistencia y entrega de las capacidades de orquestador y participantes, no cambian. |
| order-event-publication | Confirmación conserva importe y origen reales | Nuevo «Confirmación orquestada conserva importe fijado», con el escenario vigente intacto y compatibilidad histórica. |
| order-events-contract | Consumidores de rechazo preparados antes del productor | Nuevo «Rechazo compatible con consumidores y productor activos», con aceptación de los cuatro consumidores, evolución aditiva y precedencia de despliegue. |

Cada retirada lleva Reason y Migration en su delta. No se añade un `REMOVED` para atomicidad, participantes, cancelación ni limpieza de Pagos. No se modifica `scripts/spec-trace.sh`, ni las specs principales, ni los archives.

El gate de nombres no examina los nuevos deltas: revisar expresamente todos sus escenarios y ejecutarlos antes de cerrar apply. No aprovechar esa limitación para dejar requisitos de reemplazo sin evidencia.

### 3. Tests faltantes al nivel más bajo útil

**Atomicidad:** ampliar `CheckoutAtomicityIT` con `should_rollback_and_reapply_reply_when_local_effect_fails`, parametrizado para fallo de publicación al confirmar, escritura de rechazo y encolado de un comando remoto. Usar los spies comunes ya disponibles; no alterar `IntegrationTest`. Conservar una instantánea de pedido/líneas/versiones, SAGA/versiones, historial, mensajes y stock antes de la respuesta. Afirmar excepción concreta y ausencia de cambios confirmados. Retirar solo el fallo inyectado, reprocesar la misma respuesta y comprobar avance y efecto durable exactamente una vez; volver a entregarla no duplica nada. No enviar la respuesta fallida por un listener con reintento concurrente para esta prueba de transacción.

**Participantes:** añadir `should_preserve_compensated_effect_when_compensation_is_normal_duplicated_or_early` en las dos clases de compensación existentes, parametrizado para normal, duplicada, previa y acción tardía. Ambas llevan `@DisplayName("Compensación duplicada o anterior a su acción")`: juntas prueban «cada participante». Cada caso usa una saga aislada, comprueba respuesta por procesamiento y estado durable, reserva liberada sin stock extra en Inventario y cobro neto cero sin segunda anulación en Pagos. Reutilizar fixtures, probes y puertos existentes, sin acceder desde un servicio a las tablas del otro. Los tests originales y sus nombres permanecen.

**Cancelación PAID:** añadir `should_preserve_paid_order_when_cancellation_has_or_has_no_saga` en `CheckoutCancellationIT` con booleano con/sin SAGA. Preparar PAID propio por flujo orquestado o fixture legado, comprobar primero su estado y presencia/ausencia de SAGA. Cancelar con bearer real devuelve 409 y type `https://api.master-acdc.dev/problems/order-not-cancellable`. Comparar `purchaseSnapshot()` antes/después; comprobar ninguna liberación, devolución ni autorización HTTP. No fingir medición de dinero en `payments-service`: no emitir ningún comando monetario demuestra que cancelar no solicita ese efecto.

**Reemplazos:** reutilizar sin renombre los tests documentales vigentes y la prueba de origen/importe. Para «Consumidores activos aceptan rechazo con campos adicionales», añadir un caso en `R/ordering/OrderRejectedProjectionIT.java` con ese `@DisplayName`, sobre y payload ampliados, para resumen, detalle y ventas diarias reales. Afirmar REJECTED e historial en las dos primeras y ausencia de contribución monetaria en la tercera, sin alterar pedidos ni stock ni producir DLT. Se combina con `C/catalog/infrastructure/adapters/in/messaging/OrderEventMessageContractTest.should_map_release_when_canonical_rejection_example_arrives`, que ya acepta el ejemplo con campos de saga/motivo ajenos al DTO y `traceId` extra y comprueba RELEASE y cantidades. No editar Catálogo; ejecutar esa prueba existente y sus IT de rechazo. La evidencia del conjunto, no un test documental, sostiene los cuatro consumidores.

### 4. Pagos: primero reproducir la retención, después copiar el ciclo de vida de ordering

Archivos productivos candidatos, exclusivamente:
- `payments-service/src/main/java/com/codeja/master_acdc/payments/infrastructure/adapters/in/messaging/KafkaConsumerFailureHandling.java`.
- `payments-service/src/main/java/com/codeja/master_acdc/payments/infrastructure/adapters/in/messaging/KafkaConsumerFailurePolicy.java`.

Referencias de 4a: las clases homónimas de `ordering`, en particular `forgetConsumer`, `release`, `close` y `forgetAll`. El cambio es local: no importar el manejador de otro módulo ni extraer una dependencia compartida.

1. **Regresión roja antes de producción:** en el test existente de Pagos, acumular inesperadas y llamar a `recoveryFailed` para dejar recuperación pendiente; revocar o perder la partición con las APIs actuales y volver a procesar el mismo registro en nueva asignación. El código actual conserva `recoveryWaitDue`: concede 500 ms en vez de los 100 ms de un presupuesto nuevo. Añadir aserciones de que el seguimiento de la asignación retirada está vacío; inspección de estado solo desde el test, sin crear API pública de diagnóstico ni supresiones. Guardar el fallo esperado en el informe remoto; un fallo de compilación o de entorno no cuenta como rojo.
2. **Corrección mínima posterior:** liberar conjuntamente contadores y mapas auxiliares al recuperar, al avanzar al siguiente registro que acredita finalización del anterior y al revocar/perder la asignación. Añadir `AutoCloseable.close` y la limpieza total de la política como ordering; limpiar también la espera del hilo que se cierra. Mantener la sincronización del estado compartido y el aislamiento de grupos.
3. **Cierre y wiring:** `PaymentCheckoutKafkaConfiguration` ya crea el manejador como `@Bean` propio y lo conecta como rebalance listener; comprobar el cierre inferido del bean `AutoCloseable`, sin modificar la configuración si es suficiente. Añadir un test unitario del ciclo de vida Spring mínimo en `PaymentCheckoutKafkaConfigurationTest` que demuestre cierre del bean y limpieza, sin arrancar bases ni duplicar contextos de integración. Una pérdida de partición y el cierre no son sinónimos; probar ambas rutas.
4. **Matriz verde completa:** recuperación confirmada al DLT, finalización detectada por siguiente offset, revocación, pérdida y cierre. Mantener el `@DisplayName("Fin de procesamiento libera el presupuesto en memoria")` en la prueba parametrizada de ciclo de vida y nombres adicionales para casos específicos si hicieran falta. Comprobar seguimiento eliminado, nuevo presupuesto de 100 ms y que otro grupo no pierde su estado por revocar este.
5. **Controles negativos:** un DLT no confirmado no libera seguimiento ni reinicia el presupuesto; seguir agotado después de 100/200/400 ms, y conservar la espera de infraestructura 500…30000 ms. No cambiar clasificación causal ni constantes de reintento.

Alternativa descartada: renombrar «El éxito libera el presupuesto del registro». Solo llama a `recovered`, no demuestra éxito normal, revocación con recuperación pendiente ni cierre; dejaría el defecto oculto.

### 5. Guardianes y tareas PERSONA

Las clases que se propone editar no aparecen en `scripts/protected-tests.txt`. Los candidatos consultados `OrderCancellationIT` y `CheckoutCancellationIT` tampoco son guardianes; no es necesario modificar la caracterización ni la matriz de seguridad.

No hay autorización implícita para tocar guardianes o configuración protegida. La ventana `.acdc/protected-window.txt` está cerrada. El único ajuste productivo previsto es el manejador y su política de Pagos; la autorización expresa de planificación de la persona incluye este servicio.

Si la prueba de cierre demuestra que el bean inferido no basta y exige editar configuración protegida, detener esa parte y asignar **PERSONA** con ruta exacta `payments-service/src/main/java/com/codeja/master_acdc/payments/infrastructure/config/PaymentCheckoutKafkaConfiguration.java`: conectar únicamente el callback de limpieza de ciclo de vida del mismo manejador, sin cambiar topics, grupos, ACK, recoverer, esperas ni presupuestos. Cualquier otra ruta protegida requiere otra decisión humana; no se abrirá la ventana desde apply. Esta contingencia tiene una tarea explícita y no autoriza editar ahora esa configuración.

### 6. Reglas de arquitectura

- ADR 0013 y ADR 0014: ninguna dependencia Java nueva entre `ordering`, `inventory`, `payments` o `catalog`; solo APIs publicadas para las consultas existentes y mensajes para efectos, según la adaptación de ADR 0021.
- `domain` y `application` permanecen sin Kafka, Spring ni clientes HTTP. La corrección queda en `payments.infrastructure.adapters.in.messaging`; ensamblado y ciclo de vida del bean siguen en `infrastructure/config`.
- `ContextMapTest`, `ModuleBoundariesTest`, `TableOwnershipTest`, `ArchitectureTest` y `HexagonalArchitectureTest` mantienen sus reglas. Las de mensajería (`OrderingKafkaArchitectureTest` y las correspondientes de Pagos) siguen evitando Kafka en el core.
- No cruzar persistencia entre servicios para probar dinero; cada participante verifica sus propios datos. Los IT siguen las bases comunes, sin nuevas anotaciones de contexto, contenedores ni mocks de base de datos.
- No cambia ningún contenedor, componente ni relación del mapa C4; no se necesita editar `workspace.dsl`.

## Risks / Trade-offs

- [El gate omite requirements retirados completos] → Solo retirar los cuatro identificados; conservar las garantías vigentes mediante reemplazos probados y revisar su trazabilidad separadamente.
- [La planificación no corrige cuatro escenarios todavía vigentes] → Verify puede seguir rojo durante propose; no implementar para maquillarlo. El cierre verde es criterio de apply.
- [Prueba roja de Pagos confundida con error de entorno] → Ejecutarla antes del parche y exigir fallo de aserción de estado/espera; después, pasar la misma prueba sin debilitarla.
- [Callback de cierre no conectado] → Probar el bean real mínimo y su destrucción; escalar a PERSONA si requiere configuración protegida.
- [Nuevas pruebas transaccionales interfieren con listeners] → Reutilizar preparación común y control de consumo existentes; no crear otro contexto ni añadir `DirtiesContext`.
- [Diferir recuperación parece eliminar la garantía objetivo] → La Migration registra los dos destinos futuros y preserva todos los tests parciales, sin declarar cumplida la aceptación integrada.

## Migration Plan

1. Revisión humana de esta propuesta y de las decisiones d/c; apply solo tras una petición nueva y explícita.
2. Implementar tests faltantes y secuencia rojo/verde de Pagos, sin editar specs principales ni archives.
3. Ejecutar secuencialmente en el homelab unitarios de raíz, Pagos y contratos existentes de Catálogo; después IT nuevos/tocados y todos los IT de ordering e identity por afectar eventos y fixtures de pedidos. Ejecutar también los IT de Inventario y Pagos y los existentes de rechazo de Catálogo. Comandos concretos en `tasks.md`; nunca suites en paralelo.
4. Ejecutar `graphify update .` tras código y `bash ./verify-quality.sh --fast` con timeout mínimo de 600 s; resumir resultados y conservar informes del homelab. Si no responde, detenerse, no usar Docker local ni mocks.
5. Tras PR revisado, **PERSONA** sincroniza/archiva. No automatizar ese paso desde este change.

No hay migración de datos ni despliegue contractual nuevo. Un rollback del parche de limpieza devuelve el defecto y su prueba roja; no rebajar aserciones ni retirar la prueba para ocultarlo. Cualquier reversión será un diff explícito revisado, nunca descarte de trabajo ajeno.
