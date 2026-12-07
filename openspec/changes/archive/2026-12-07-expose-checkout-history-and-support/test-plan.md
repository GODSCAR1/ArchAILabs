# Trazabilidad prevista, no resultados

Todos los escenarios del delta se enumeran abajo. Cada celda de la primera columna es el `@DisplayName` **literal** que el test debe llevar al terminar apply. «Existente» no significa ejecutado; «ampliar» exige nuevas aserciones, no solo conservar la anotación. Las tablas describen la verificación prevista; los resultados ejecutados se separan al final.

Rutas de la segunda columna relativas a `src/test/java/com/codeja/master_acdc/`, salvo prefijo `catalog-service/`. Test unitario = sin Spring; IT = base común, sin configuración propia ni mocks de almacenamiento para comprobar consultas.

## authorization

| @DisplayName exacto | Test | Estado y aserción necesaria |
|---|---|---|
| `@DisplayName("ADMIN no puede crear pedidos por su rol")` | `identity/SecurityMatrixIT.java` y `identity/domain/model/RoleTest.java` | Existentes: 403, tipo forbidden y no efectos; no herencia CUSTOMER |
| `@DisplayName("Roles combinados suman permisos sin perder restricciones")` | `identity/SecurityMatrixIT.java` y `identity/domain/model/RoleTest.java` | Existentes: 202/201 y efectos separados |
| `@DisplayName("Solo ADMIN incorpora permiso de relanzar compensación")` | `identity/domain/model/RoleTest.java`; completar `identity/infrastructure/adapters/out/security/RolesAndPermissionsConverterTest.java` y conservar `identity/AuthFlowIT.java` | Nuevo test exacto en person/role-permissions.md; conjuntos exactos y claims exactos. No atribuir la parte de claims al unitario de Role |
| `@DisplayName("Ausencia de permiso de lectura oculta existencia")` | `identity/SecurityMatrixIT.java` | Existente: propio/ajeno/inexistente, 403 antes de consulta |
| `@DisplayName("Lectura global no concede cancelación")` | `identity/SecurityMatrixIT.java` | Existente: 403 sin cambios |
| `@DisplayName("Matriz de soporte y relanzamiento respeta autoridades")` | `identity/SecurityMatrixIT.java` | PERSONA: métodos y auxiliar exactos de person/, dos propietarios, ambos pasos atascados, cinco columnas, snapshots y eventos/comando literales |
| `@DisplayName("Permisos de soporte ocultan existencia al no autorizado")` | `identity/SecurityMatrixIT.java` | PERSONA: propio/ajeno/inexistente, UNKNOWN y CUSTOMER+SUPPORT, 403 sin repositorios de pedido/SAGA ni efectos |

## checkout-orchestration

| @DisplayName exacto | Test | Estado y aserción necesaria |
|---|---|---|
| `@DisplayName("Fallo al encolar reserva revierte el inicio")` | `ordering/CheckoutAtomicityIT.java` | Ampliar: tampoco queda CHECKOUT_STARTED; repetir deja un inicio/reserva |
| `@DisplayName("Fallo local o de mensajes revierte la respuesta")` | `ordering/CheckoutAtomicityIT.java` | Ampliar: reversión de pasos nuevos además de pedido/SAGA/comandos |
| `@DisplayName("Stock insuficiente termina el checkout")` | `ordering/CheckoutInsufficientStockIT.java` | Conservar y comprobar STOCK_REJECTED más rechazo final; no cobro ni liberación |
| `@DisplayName("Producto desconocido termina el checkout")` | `ordering/CheckoutInsufficientStockIT.java` | Conservar y comprobar motivo UNKNOWN_PRODUCT en historia |
| `@DisplayName("Pago rechazado libera antes de rechazar")` | `ordering/CheckoutPaymentDeclinedIT.java` | Conservar secuencia, motivo y stock restituido; añadir pasos de historia |
| `@DisplayName("Compra completada conserva reserva cobro y confirmación")` | `ordering/CheckoutProgressIT.java` | Nuevo: consumo Kafka real del historial, secuencia exacta, eventos terminales únicos, versiones Order 1/2; reserva real de Inventario, respuesta contractual de Pagos. No demuestra dinero real de payments-service |
| `@DisplayName("Fallos y recuperación conservan cada paso y su motivo")` | `ordering/CheckoutProgressRecoveryIT.java` | Nuevo parametrizado: cada fila de la tabla de decisiones, ambos pasos de compensación, finalización con motivos; dominio y outbox, sin afirmar resultados monetarios de otro proceso |
| `@DisplayName("Duplicados y no ops no añaden progreso")` | `ordering/CheckoutProgressIdempotencyIT.java` y `ordering/domain/checkout/CheckoutSagaProgressTest.java` | Nuevos: snapshots/versiones/outbox/comandos exactos antes/después; pullEvents vacía y colección inmutable; restore no emite |
| `@DisplayName("Cobro tardío conserva la anulación sin avance ficticio")` | `ordering/CheckoutProgressIdempotencyIT.java` | Nuevo: RELEASING_STOCK, FAILED, ambos atascos; anulación durable existente sin evento PAYMENT_CAPTURED/progreso nuevo |
| `@DisplayName("Conflicto de progreso no deja historia parcial")` | `ordering/CheckoutProgressAtomicityIT.java` | Nuevo: barrera con dos transacciones/carga de misma versión; ganador único, perdedor rollback y reentrega sin pasos duplicados |

## checkout-support

| @DisplayName exacto | Test | Estado y aserción necesaria |
|---|---|---|
| `@DisplayName("Soporte obtiene historial y progreso proyectados")` | `ordering/CheckoutSupportIT.java` | Nuevo: SUPPORT/ADMIN, ajeno, 200 y JSON completo; hacer discrepar deliberadamente vista y escritura para probar fuente de lectura; cero interacción con spiedOrders/spiedCheckoutSagas y cero HTTP remoto |
| `@DisplayName("Consulta distingue ausencia y detalle incompleto")` | `ordering/CheckoutSupportIT.java` | Nuevo parametrizado: ausencia y no UUID 404/order-not-found; esqueleto 503/order-projection-pending y Retry-After; snapshot completo sin cambios |
| `@DisplayName("Pedido anterior no inventa pasos de compra")` | `ordering/CheckoutSupportIT.java` | Nuevo: 200, saga null, entradas legacy y sin tipo/id/fechas inventadas; incluir mezcla con historia enriquecida y deduplicación de parejas ya representadas |
| `@DisplayName("ADMIN reactiva exclusivamente la compensación atascada")` | `ordering/RetryCheckoutCompensationIT.java` | Nuevo parametrizado: REFUND_PAYMENT y RELEASE_STOCK, 202 vacío/Location, motivo/identidad conservados, CAS+1, contador cero, deadline de Clock, dos hechos y solo el comando correspondiente |
| `@DisplayName("Relanzamiento fuera de atasco no tiene efectos")` | `ordering/RetryCheckoutCompensationIT.java` | Nuevo: los otros seis estados y repetición secuencial, 409/checkout-compensation-not-stuck; mismas filas/documentos antes/después |
| `@DisplayName("Relanzamiento sin compra no crea una")` | `ordering/RetryCheckoutCompensationIT.java` | Nuevo: id inválido, inexistente y pedido sin SAGA; 404/order-not-found y ningún efecto |
| `@DisplayName("Relanzamientos concurrentes confirman un solo efecto")` | `ordering/RetryCheckoutCompensationIT.java` | Nuevo: solicitudes sincronizadas tras carga; 202 y 409/checkout-conflict, un lote de historia y un comando; carrera con respuesta en CheckoutProgressAtomicityIT |
| `@DisplayName("Fallo técnico revierte el relanzamiento completo")` | `ordering/RetryCheckoutCompensationIT.java` | Nuevo: fallos concretos de disponibilidad mediante spies de puertos ya comunes; 503/checkout-unavailable y Retry-After; conservar todo el atasco y no publicar pasos parciales |

## order-event-publication

| @DisplayName exacto | Test | Estado y aserción necesaria |
|---|---|---|
| `@DisplayName("Eventos del mismo pedido en la misma partición y en orden")` | `ordering/OrderEventsKafkaPublicationIT.java` | Existente: conservar secuencia de versiones normales y clave |
| `@DisplayName("Una versión posterior no adelanta a una anterior pendiente")` | `ordering/OrderEventsKafkaPublicationIT.java` | Existente: no debilitar espera/locks |
| `@DisplayName("Pasos con igual versión no se adelantan entre publicadores")` | `ordering/OutboxKafkaRelayProgressIT.java` | Nuevo: dos relays, primer lock mantenido, dos pasos de versión 1 y terminal v2; otro pedido avanza; comprobar orden recibido y flags de publicación |
| `@DisplayName("Paso confirmado se publica con identidad estable")` | `ordering/OutboxKafkaRelayProgressIT.java` | Nuevo: fallo tras ACK antes de marcar, mismo eventId/fecha/contenido al reenvío y deduplicación en vista |
| `@DisplayName("Fallo de historia revierte avance y comandos")` | `ordering/CheckoutProgressAtomicityIT.java` | Nuevo: error real de inserción del primer o segundo paso revierte SAGA/pedido/comandos; constraint temporal de test sobre event_type, retirada en finally, sin cambiar esquema de producción ni contexto |

## order-events-contract

| @DisplayName exacto | Test | Estado y aserción necesaria |
|---|---|---|
| `@DisplayName("Topic disponible con historial retenido")` | `ordering/infrastructure/config/OrderEventsKafkaIT.java` | Existente: seis particiones y retenciones |
| `@DisplayName("Declaración exclusiva del topic del productor")` | `ordering/infrastructure/config/OrderEventsKafkaConfigurationTest.java` | Existente unitario, no añadir DLT aquí |
| `@DisplayName("Los seis tipos tienen contrato y ejemplo")` | `ordering/infrastructure/adapters/out/events/OrderEventsContractTest.java` | Existente: no retirar verificación previa |
| `@DisplayName("Versión contractual distinta de la versión del pedido")` | `ordering/infrastructure/adapters/out/events/OrderEventsContractTest.java` | Existente: conservar |
| `@DisplayName("Sobre incompleto o incompatible se rechaza")` | `ordering/infrastructure/adapters/out/events/OrderEventsContractTest.java` | Existente: conservar mutaciones inválidas previas |
| `@DisplayName("Rechazo terminal no amplía los orígenes publicados")` | `ordering/infrastructure/adapters/out/events/OrderEventsContractTest.java` y `ordering/infrastructure/adapters/out/events/CheckoutProgressContractTest.java` | Conservar validación de orígenes terminales; ampliar comprobación de bytes previos y único par nuevo, sin tratar progreso como transición Order |
| `@DisplayName("Progreso v1 valida sin infraestructura")` | `ordering/infrastructure/adapters/out/events/CheckoutProgressContractTest.java` | Nuevo unitario: metaschema, ejemplo exacto, serialización real de los 14 pasos, opcionales y adición de campos |
| `@DisplayName("Progreso incompleto o vocabulario desconocido no valida")` | `ordering/infrastructure/adapters/out/events/CheckoutProgressContractTest.java` | Nuevo unitario parametrizado: cada required, null, rangos/fracciones, tipos, UUID, fechas sin zona, vocabulario y condicionales por estado |
| `@DisplayName("Nuevo contrato no reescribe los siete anteriores")` | `ordering/infrastructure/adapters/out/events/CheckoutProgressContractTest.java` | Nuevo unitario: guardar fingerprints de los 14 archivos previos obtenidos de la base del change y comparar bytes; documentación describe las tres versiones |
| `@DisplayName("Inicio y recuperación se distinguen de su confirmación")` | `ordering/domain/checkout/CheckoutSagaProgressTest.java` | Nuevo unitario: todos los pasos, ambos presupuestos y recuperación tardía, índices/orden al publicar y motivo original; no simula efectos económicos |
| `@DisplayName("Cuatro consumidores aceptan el progreso aditivo")` | `ordering/CheckoutProgressConsumersIT.java` y `catalog-service/src/test/java/com/codeja/master_acdc/catalog/infrastructure/adapters/out/mongo/OrderEventsConsumerIT.java` | Nuevos/ampliar: evento real por Kafka, offset confirmado, no DLT; solo detalle cambia. Ejemplo, duplicado y campos adicionales. Test de mapper solo no demuestra DLT ni efectos de vista |

## order-read-models

| @DisplayName exacto | Test | Estado y aserción necesaria |
|---|---|---|
| `@DisplayName("Rechazo actualiza resumen detalle e historial")` | `ordering/OrderRejectedProjectionIT.java` | Ampliar: conservar las aserciones actuales y comprobar motivo/sagaId de detalle; resumen intacto |
| `@DisplayName("Detalle de un pedido rechazado incluye su motivo")` | `ordering/OrderRejectedQueriesIT.java` | Sustituir el @DisplayName anterior y exigir rejectionReason; conservar campos previos, ausencia de reason/sagaId/version/history, 404 del cliente ajeno, aislamiento de escrituras y cero llamadas a Catálogo; comprobar todos los motivos |
| `@DisplayName("Listado acepta el filtro de rechazados")` | `ordering/OrderRejectedQueriesIT.java` | Existente: seguir sin motivo en listado |
| `@DisplayName("Progreso desordenado completa historia sin retroceder")` | `ordering/infrastructure/adapters/out/readmodel/OrderSupportProjectorIT.java` | Nuevo parametrizado: versiones SAGA 3→1, iguales versiones Order, stepIndex 1→0, duplicados y fecha regresiva; comprobar documento completo |
| `@DisplayName("Progreso anterior al snapshot no entrega esqueletos")` | `ordering/infrastructure/adapters/out/readmodel/OrderSupportProjectorIT.java` y `ordering/CheckoutSupportIT.java` | Nuevos: progreso/rechazo antes de creación, esqueleto no completo, 503 de soporte y convergencia con motivo |
| `@DisplayName("Reconstrucción conserva motivo y pasos de recuperación")` | `ordering/CheckoutProgressRebuildIT.java` | Nuevo: destino vacío con topic y pasada legada, después segundo replay sin vaciar; comparación estricta de documentos normalizando solo orden de conjuntos |
| `@DisplayName("Cliente observa procesamiento confirmación y rechazo")` | `ordering/CheckoutCustomerProgressIT.java` | Nuevo: HTTP 202 previo y GET 200 tras cada proyección, flujo exitoso/fallido; JSON estricto PENDING/PAID, motivo solo REJECTED, stock no cambia por GET |
| `@DisplayName("Detalle ajeno no expone motivo ni progreso")` | `ordering/CheckoutCustomerProgressIT.java` | Nuevo: CUSTOMER ajeno, 404/type literal, pedido/stock intactos. Mantener separado el alcance global existente |

## Casos técnicos sin escenario nuevo de negocio

- Unitarios sin Spring para **cada** método público nuevo en application: GetOrderSupportServiceTest y RetryCheckoutCompensationServiceTest. Fakes/mocks de puertos: ausencia, resultado, precondición, extracción única y propagación de fallo. Transacción no se acredita con mocks.
- Mappers estáticos dedicados: CheckoutEventsOutboxMapperTest, OrderSupportEventMapperTest, OrderSupportMongoMapperTest y OrderSupportWebMapperTest; incluir opcionales, tipos desconocidos, nulls y traducción de errores.
- Slice web de ambos controladores con `@MockitoBean` solo de casos de uso, no tokens o seguridad real. La seguridad la demuestra la matriz IT con bearer real.
- `OrderSupportProjectorIT`: falla entre metadatos y actualización de estado y antes de terminar consumo; reentrega converge sin perder motivo ni duplicar historia. Comparar root version/estado juntos, no solo existencia de un campo.
- `OrderSupportQueryMongoIT`: instanciar adaptador con Mongo real, sin JdbcTemplate, y comprobar el único documento visible, esqueleto y legacy. Arquitectura/constructor prueban aislamiento JDBC; SqlCapture solo ve Hibernate y **no demuestra** ausencia de SQL JDBC.
- Lectura HTTP: comprobar no interacción con los puertos de escritura espiados ya existentes y sin llamadas WireMock. No añadir nuevos spies a la base. Los guardianes verifican estructura; no presentar esas comprobaciones como medición universal de todo SQL.
- Error advice: unitarios/slice de tipos concretos, sin catch genérico ni captura del contenido de tokens.
- Mantener caracterización `OrderApiCharacterizationIT` en verde sin modificarla; cuerpos PENDING/PAID/CANCELLED/REFUNDED y nombres no cambian.

## Ejecución durante apply

Todo Maven que ejecute tests va con `bash scripts/remote-run.sh '<comando>'`. Ejemplos, siempre secuenciales y timeout **2400000 ms**:

```bash
bash scripts/remote-run.sh './mvnw -B test -Dtest=CheckoutSagaProgressTest,CheckoutProgressContractTest,GetOrderSupportServiceTest,RetryCheckoutCompensationServiceTest,RoleTest,RolesAndPermissionsConverterTest -Dsurefire.failIfNoSpecifiedTests=false'
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=CheckoutProgress*IT,CheckoutSupportIT,RetryCheckoutCompensationIT,CheckoutCustomerProgressIT,OrderSupportProjectorIT,OrderSupportQueryMongoIT,OutboxKafkaRelayProgressIT,SecurityMatrixIT -Dspotbugs.skip -Dpmd.skip'
bash scripts/remote-run.sh './mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=com.codeja.master_acdc.ordering.**.*IT,com.codeja.master_acdc.identity.**.*IT -Dspotbugs.skip -Dpmd.skip'
bash scripts/remote-run.sh 'cd catalog-service && ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=OrderEventsConsumerIT,ProductSalesViewIdempotencyIT -Dspotbugs.skip -Dpmd.skip'
```

Confirmar en los informes Failsafe qué clases y cuántos tests se ejecutaron; un patrón sin coincidencias no cuenta como verificación. Consultar los informes remotos con remote-run; no ejecutar otra suite mientras una tenga el lock de contenedores. Si homelab falla, detenerse y avisar, nunca sustituir por tests locales.

Los ejemplos omiten estáticos de SpotBugs/PMD para el ciclo dirigido, **no** los eximen del gate. Aplicar Spotless al código al terminar; Verify --fast tiene timeout mínimo 600000 ms, y --full queda para PERSONA. No atribuir a las suites dirigidas la cobertura del gate completo.

## Resultados de apply hasta la parada PERSONA

- Tarea 1.1, homelab: OrderApiCharacterizationIT **24** (18.95 s), OrderRejectedQueriesIT **2** (3.566 s), OrderRejectedProjectionIT **6** (42.43 s); total **32**, cero fallos/errores/omitidos. Código sin modificar al tomar la referencia. Resúmenes leídos de target/failsafe-reports remoto y conservados aquí y en el registro de esta sesión; Verify --fast limpia después esos informes anteriores.
- Tarea 2.1, homelab: `CheckoutSaga*Test`, HexagonalArchitectureTest, OrderingKafkaArchitectureTest y DomainSignatureRulesTest: **342**, cero fallos/errores/omitidos, incluido CheckoutSagaProgressTest **67**. Informes en target/surefire-reports remoto. Spotless y Checkstyle verdes en esa ejecución.
- La extracción de eventos, no-ops y cobro tardío de 2.2 tienen cobertura de dominio; **2.2 sigue pendiente** porque CheckoutProgressIdempotencyIT exige la publicación aún no conectada. No se ha validado atomicidad de outbox ni consumo nuevo.
- Contrato, permisos, matriz, auxiliar y workspace de PERSONA aplicados: comparación con `person/` coincidente (Java con diferencias solo de formato). `test-compile` verde en homelab, snapshot `a9ac5096c6f7`. Por instrucción humana, 1.2, 1.3 y 6.3 se marcan por aplicación/compilación; sus verificaciones funcionales siguen pendientes, incluida la matriz completa cuando existan los endpoints. Ningún endpoint ni productor nuevo está activo.
- Verify --fast ejecutado mediante delegación automática al homelab: **verde**, salida 0; specs, SAST/secretos, capa 1, unitarios de raíz y servicios y SchemaIT **1** sin fallos/errores/omitidos. No equivale a ejecutar todos los IT de ordering/identity ni al --full. La tarea 8.3 sigue pendiente del cierre integrado del change.
- Grafo de código actualizado con `graphify update .`, sin modelo. Aviso del extractor: SQL parcial porque falta tree_sitter_sql; no se instaló ninguna dependencia ni se atribuye al grafo cobertura de SQL.

## Continuación tras aplicación PERSONA

- Registro PERSONA: 1.2, 1.3 y 6.3 marcadas por indicación humana tras cotejo con `person/` y `test-compile` verde. Sus pruebas funcionales NO quedan acreditadas por esas casillas.
- Corregidos los esperados normales de ADMIN/conversor, inventario `ALL_CONTRACTS` y documentación aprobada, sin editar guardianes ni archivos protegidos.
- Homelab, snapshot `4de2e2e8e20b`: **190 tests**, cero fallos/errores/omitidos. RoleTest 7, conversor 16, contratos anteriores 26, documentación 3, transporte 4, mapper anterior 14, mapper de soporte 62 y contrato de progreso 58. Este último cubre esquema/ejemplo, mutaciones y fingerprints de los blobs anteriores (normalizando únicamente CRLF del checkout a LF); NO cubre todavía serializaciones reales del productor.
- 3.1 está parcialmente implementada y sigue sin marcar: fixtures aprobadas copiadas, payload JsonNode y mapper de soporte sin conectar al listener. No se ha activado el productor ni añadido endpoints.
- **Bloqueo de diseño:** homelab, snapshot `722f47bc5b6f`, **53 tests, 1 fallo**. El nuevo test `OrderProjectionEventMapperTest.should_preserve_all_decimal_digits_when_deserializing_confirmation_payload` demuestra que JsonNode con el deserializador actual transforma `99999999999999999.99` en `100000000000000000`. La versión anterior tipada como BigDecimal no perdía esos dígitos. El diseño §4 prohíbe cambiar deserializadores/configuración: hace falta decisión humana antes de corregir esta incompatibilidad.
- En esa ejecución pasaron los 38 tests guardianes: TableOwnershipTest 2, AuthorizationArchitectureTest 10, OrderingReadModelArchitectureTest 4, ModuleBoundariesTest 2, OrderingKafkaArchitectureTest 3, ContextMapTest 7 y HexagonalArchitectureTest 10. No se editaron.
- Pendientes: todos los IT nuevos, claims exactos de AuthFlowIT en esta continuación, matriz funcional, serialización real del progreso, OpenAPI y cierre integrado.
- Verify --fast en homelab, snapshot `347b0ad5d9c4`: specs, contratos/copia de ejemplos, SAST/secretos y capa 1 pasan; unitarios de raíz **1132, 1 fallo**, exclusivamente el test nuevo de precisión decimal anterior. El gate se detuvo ahí: no acredita las etapas posteriores ni IT. No se debilitó ni desactivó ese test.
- Grafo actualizado sin modelo tras estas ediciones; SQL sigue parcial por ausencia de tree_sitter_sql y 37 archivos no produjeron nodos. El grafo no acredita compatibilidad monetaria ni cobertura de SQL.

## Revisión autorizada de precisión decimal

- Hallazgo confirmado: JacksonJsonDeserializer crea el JsonNode con double antes del mapper; convertir después a BigDecimal no recupera las cifras. La persona autorizó exclusivamente una solución local al sobre. No se cambiaron application*, propiedades/clase del consumidor, mappers globales ni beans compartidos.
- Decisión revisada en design.md §4: anotación sobre payload con reader privado exacto; lectura local integral de las dos versiones del sobre para no truncar fracciones. El reader del subárbol deja la comprobación de fin de documento al reader exterior; un test con otro documento posterior demuestra que sigue rechazándose. Sin reflexión, unchecked o supresiones. El test original de precisión permanece intacto.
- Homelab, snapshot `80f4f5b86817`: **196 tests**, cero fallos/errores/omitidos. Incluye 19 de OrderEventMessageDeserializerTest con las propiedades reales de tipo y cabeceras de application.properties, el importe máximo exacto hasta OrderProjectionEvent, enteros máximos, fracciones ordinarias y casi enteras, y documento posterior inválido. Incluye los 38 tests guardianes anteriores, transporte 4, mapper anterior 15, mapper soporte 62 y contrato 58.
- Homelab, snapshot `77ea18eec4bf`: contratos/mappers actuales de catalog-service **17 tests**, cero fallos/errores/omitidos. Tarea 3.1 completa; la serialización real del productor de progreso sigue pendiente de 4.1 y sus IT de compatibilidad de 3.3 aún no se ejecutaron.

## Consumidores antes del productor

- Tras revisión humana del falso positivo del log local, se relanzó la misma suite con redirección a `/tmp/checkout-step3-root.log`. No se modificó scripts/ ni se desactivó ninguna protección.
- Homelab, snapshot `af16c534ea72`: **22 unitarios/guardianes y 12 IT**, cero fallos/errores/omitidos. Unitarios: listener 4, mapper Mongo 4, CQRS 4 y hexágono 10. IT: OrderSupportProjectorIT 5, OrderRejectedProjectionIT 6 y CheckoutProgressConsumersIT 1.
- 3.2 completa: se preserva snapshot/estado/version, progreso monótono por sagaVersion/stepIndex, desorden y duplicados, campos opcionales retirados al reemplazar únicamente el subdocumento checkout, rechazo versionado y recuperación tras fallo real delegado de Mongo entre historia y progreso.
- Listener de detalle conectado: valida ambas traducciones antes de escribir; metadatos antes de estado/version. El IT de ordering acepta ejemplo exacto, duplicado y campos adicionales sin efectos en resumen/ventas/escrituras; se espera el offset de sus tres grupos. 3.3 sigue pendiente de ejecutar la compatibilidad Kafka de catalog-service.
- Homelab, snapshot `44796e44195a`: frontera entera **36 unitarios y 5 IT**, cero fallos. `7.0` se acepta como 7 en contrato, pedido, SAGA y paso; payload nulo conserva `missing-event-payload`; fracciones ordinarias y casi enteras de las dos versiones del sobre llegan íntegras al DLT sin truncarse.
- Homelab, snapshot `643315e42fb1`: Catálogo **18 unitarios y 13 IT**, cero fallos. La primera versión del IT de compatibilidad detectó mensajes previos del DLT con la misma clave; se corrigió el aislamiento posicionando el consumidor en el fin de partición al comenzar, sin borrar el topic ni relajar la comprobación. Los cuatro consumidores reciben ejemplo/extra/duplicado; solo detalle cambia, y los offsets de Catálogo quedan confirmados.
- Homelab, snapshot `de89672d543c`: **8 unitarios y 6 IT**, cero fallos. CheckoutProgressRebuildIT 2 (doble reconstrucción y fallo real entre metadatos y estado con offset pendiente), CheckoutProgressConsumersIT 1, LegacyOrderProjectionPassIT 3. Tareas 3.3 y 3.4 completas. No se documentó en docs/events.md ningún resultado nuevo ni se atribuyó atomicidad entre PostgreSQL y Mongo.

## Motivo, soporte y relanzamiento

- Homelab, snapshot `80b21eca1ff4`: **38 unitarios y 34 IT**, cero fallos. `OrderRejectedQueriesIT` 2 y `OrderRejectedProjectionIT` 6 con motivo versionado; caracterización de la API 24 intacta (PENDING/PAID sin `rejectionReason`); mapper de detalle y web con motivo solo en REJECTED y versión coincidente. Creación, listado y comandos sin cambios.
- Homelab, snapshot `80f4f5…` previo y `19c3e9f3265e`: `CheckoutCustomerProgressIT` 2, cero fallos. PENDING/PAID exponen exactamente id, status, lines y catalogAvailable; REJECTED añade `rejectionReason`; el cliente ajeno recibe 404 sin motivo; GET no modifica pedido ni stock.
- Homelab, snapshot `19c3e9f3265e`+`85`: `GetOrderSupportServiceTest` 3, `OrderSupportViewMongoMapperTest` 3, `OrderSupportWebMapperTest` 1, `OrderSupportControllerTest` 2, `OrderSupportQueryMongoIT` 3 y `CheckoutSupportIT` 3, cero fallos. Lectura SUPPORT/ADMIN de un pedido ajeno, discrepancia deliberada entre vista y escritura (la respuesta sigue la vista), cero interacción con `spiedOrders`/`spiedCheckoutSagas`, cero llamadas HTTP remotas, 404/503 con tipos y `Retry-After`, legado con `saga:null` y sin inventar tipo/eventId. El slice no demuestra autorización: la matriz PERSONA la cubre.
- Homelab, snapshot `6b`/`7d`: `RetryCheckoutCompensationServiceTest` 4 y `RetryCheckoutCompensationIT` 6, cero fallos. Ambos pasos atascados, 202 vacío con Location de soporte, motivo/identidad conservados, CAS a versión 2, contador cero y deadline del reloj; fuera de atasco 409 y filas intactas (también repetido); sin compra 404; dos solicitudes sincronizadas tras carga → un 202 y un 409 `checkout-conflict` con un solo lote de historia; fallo de comandos → 503 `checkout-unavailable` con `Retry-After` y rollback completo.

## OpenAPI y cierre

- Homelab, snapshot posterior a `RetryCheckoutCompensationIT`: el método de exportación de `OpenApiExportIT` (`should_export_contract_when_documentation_is_enabled`) pasó, **1 test, cero fallos**. `target/openapi.yaml` generado en el homelab. NO se copió a `api/openapi.yaml` (zona protegida): lo hace la persona. Por eso 7.2 sigue pendiente hasta que la comparación completa de `OpenApiExportIT` quede verde tras la copia.
- 7.1 sigue pendiente: workspace aplicado por la persona, pero la regeneración de diagramas por export y la nota en `docs/lab-s22.md` no se ejecutaron en esta sesión (Structurizr CLI no disponible en local). No se editó ningún diagrama a mano.
- 8.1–8.3 pendientes: no se ejecutó la suite completa de ordering e identity ni la revisión de los 49 escenarios después de estos últimos cambios; el Verify --fast final lo ejecuta el harness cuando el change esté cerrado.

## Revisión de la persona: Location y relanzamiento

- Documentado el header `Location` del 202 en `CheckoutCompensationController` (descripción y ejemplo `/api/orders/{id}/support`), igual que POST /api/orders. Regenerado `target/openapi.yaml` en homelab con el método de exportación de `OpenApiExportIT`: **1 test, cero fallos**. No se copió a `api/openapi.yaml`.
- `RetryCheckoutCompensationIT` ampliado: **11 tests**, cero fallos. Los seis estados distintos de COMPENSATION_STUCK se rechazan con 409 `checkout-compensation-not-stuck`, comprobando también el type en la petición repetida y el snapshot de pedidos/líneas/eventos/SAGA/comandos/stock antes y después. Sin compra cubre no UUID, inexistente y pedido existente sin SAGA con snapshot antes y después en los tres casos. No se debilitó ninguna aserción previa ni se tocó un guardián.
- Decisión de precisión decimal: se mantiene la solución local del sobre. La lectura de motivos de rechazo usa una variable local en el mapper para que SpotBugs no vea un segundo acceso anulable; sin supresiones.

## Cierre 8.x

- 7.2 completo tras la copia humana: `OpenApiExportIT` **2 métodos verdes**. 7.1: guardianes ContextMapTest 7, ModuleBoundariesTest 2, TableOwnershipTest 2, OrderingReadModelArchitectureTest 4, OrderingKafkaArchitectureTest 3 y AuthorizationArchitectureTest 10, todos verdes; no se editaron workspace ni diagramas.
- 8.1: ordering **406 IT**, identity **380 IT** y Catálogo (OrderEventsConsumerIT + ProductSalesViewIdempotencyIT) **13 IT**, secuencialmente en homelab, cero fallos/errores/omitidos. La primera pasada de ordering detectó 12 fallos en tests normales cuyas expectativas aún no incluían CHECKOUT_STARTED ni el esqueleto de soporte; se ajustaron conservando su intención (historia de ciclo de vida separada de los pasos, creación con dos filas de outbox, esqueleto incompleto con eventHistory). Ningún guardián falló ni se editó.
- 8.2: los 49 `@DisplayName` del plan existen literalmente en los tests; 321 unitarios/mappers verdes; sin supresiones en el diff; `graphify update .` ejecutado (aviso conocido de SQL y de archivos sin nodos). `api/openapi.yaml`, workspace/diagramas, `docs/lab-s22.md`, `Role`, matriz y contratos fueron aplicados por la persona, no por el agente.
- 8.3: `verify-quality.sh --fast` verde (specs, capa 2, capa 1, unitarios de raíz, servicios, SchemaIT y gate de contexts en modo fast); --full queda para la persona.
