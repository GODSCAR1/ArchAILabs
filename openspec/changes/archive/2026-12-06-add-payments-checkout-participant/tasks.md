# Tasks

Solo planificación: todas las casillas quedan pendientes. El apply necesita una nueva petición y la revisión humana de estos artefactos. PERSONA significa que el agente se detiene en ese punto; no edita la ruta protegida por su cuenta.

Rutas Java relativas a `payments-service/src/{main,test}/java/com/codeja/master_acdc/`, salvo indicación contraria. Tests con nombres `should_<comportamiento>_when_<condición>` y `@DisplayName` exactos según la matriz al final. No se requiere cambiar escenarios heredados.

## 1. Prerrequisitos PERSONA anteriores a sus consumidores

- [x] 1.1 PERSONA: el párrafo de propiedad de las tres tablas y la relación 5b de design.md §8 P1 ya están aplicados en la rama base lab/s22 y llegan con el rebase; NO editar `docs/domain/context-map.md` en esta rama. Verificación: tras rebasar, el diff coincide con ADR 0013, 0014 y 0021 y `ContextMapTest` queda en verde.
- [x] 1.2 PERSONA: añadir solo starter Kafka y Testcontainers Kafka a `payments-service/pom.xml` con el XML de P2, sin nuevas versiones ni cambios de umbrales. Verificación: `bash ./mvnw -B dependency:tree` desde payments-service; `PaymentCheckoutKafkaConfigurationTest` comprobará el ensamblado en el grupo 3. (Aplicado y verificado en este worktree: XML exacto de P2; `dependency:tree` resuelve spring-kafka 4.1.1 y testcontainers-kafka 2.0.5.)
- [x] 1.3 PERSONA: añadir las propiedades de P3 a `payments-service/src/main/resources/application.properties`, conservando todas las actuales y `payments.max-amount`. Verificación: `PaymentCheckoutConfigurationTest` del grupo 3, con importes propios y propiedades de productor/consumidor esperadas. (Aplicado y verificado en este worktree: bloque de P3 al final, sin quitar propiedades ni tocar `payments.max-amount`.)
- [x] 1.4 PERSONA: añadir Kafka a `payments-service/.../TestcontainersConfiguration.java` exactamente como P4 (apache/kafka:4.2.1, auto-creación falsa, withReuse, sin etiqueta de worktree), manteniendo el bloqueo común. Verificación: `PaymentCheckoutInfrastructureIT` del grupo 4 arranca y usa ese broker real; no lanzar IT nuevos antes. (Aplicado y verificado en este worktree: bean idéntico al de la raíz, sin etiqueta de worktree y con el bloqueo común intacto.)

## 2. Dominio y aplicación con pruebas unitarias

- [x] 2.1 Añadir primero `PaymentTest` y después el agregado, valores, estados y eventos del diseño, con invariantes de importe, pertenencia y marca anticipada. Verificación: `PaymentTest`, incluidos los escenarios de compensación y captura tardía de la matriz; solo el agregado crea eventos.
- [x] 2.2 Añadir puertos de entrada/salida, comandos, resultado de aplicación y servicios Capture/Refund, sin frameworks ni tipos transaccionales. Verificación: `CapturePaymentServiceTest` y `RefundPaymentServiceTest` cubren todos sus métodos públicos, repeticiones con eventId igual/distinto, conflicto y publicación solo de pullEvents no vacío.
- [x] 2.3 Probar la selección configurable pura del fake y su resultado silencioso, con cuatro importes distintos, igualdad numérica sin dependencia de escala y aprobación por defecto. Verificación: `FakePaymentGatewayBehaviorTest`, escenario «Configuración propia selecciona los cuatro comportamientos» y configuración inválida rechazada; sin mocks de consultas.
- [x] 2.4 Ejecutar los unitarios nuevos y las reglas existentes del servicio antes de añadir integración. Verificación: `PaymentTest`, ambos `*ServiceTest`, `FakePaymentGatewayBehaviorTest`, `ArchitectureTest`, `HexagonalArchitectureTest`, `ContextMapTest`, `PersistenceRulesTest`, `IntegrationTestRulesTest` y `ConventionsTest`; no modificar reglas ni firmas guardianas para pasar.

## 3. Contratos, topología y política técnica local

- [x] 3.1 Añadir `PaymentCheckoutMessageMapper` y pruebas desde bytes JSON con los ejemplos v1 canónicos, límites, clave/saga, nulls, campos ausentes, tipo/versión inválidos y campos adicionales. Verificación: `PaymentCheckoutMessageMapperTest` y `PaymentReplyMessageMapperTest`; máximo exacto y 1.2300 sin paso por double ni truncamiento; copiar ejemplos a recursos de test idénticos a api/events, sin modificar contratos.
- [x] 3.2 Declarar commands y DLT y preparar ProducerFactory/factory propios usando KafkaProperties y KafkaConnectionDetails, con deserialización decimal exacta desde los bytes, sin declarar replies en producción. Verificación: `PaymentCheckoutKafkaConfigurationTest` y `PaymentCheckoutConfigurationTest`, incluidos máximo monetario exacto, parámetros de productor, ACK por registro, seis particiones, retención y ausencia del NewTopic de replies.
- [x] 3.3 Adaptar localmente `KafkaConsumerFailurePolicy` con todos los casos de docs/events.md y rechazo propio de Pagos, sin dependencia de ordering ni driver Mongo nuevo. Verificación: `KafkaConsumerFailurePolicyTest` con fatalidad explícita, siete familias admitidas, ciclos, prioridades, excepciones inesperadas, aislamiento del presupuesto y secuencias de esperas exactas.
- [x] 3.4 Adaptar manejador y recoverer DLT con bytes/JSON, espera de ACK, conservación del presupuesto agotado y callbacks de limpieza por registro/asignación/hilo. Verificación: `KafkaConsumerFailureHandlingTest` y `PaymentCheckoutDeadLettersTest`, incluidos DLT fallido, éxito, revocación y fin del hilo; comprobar callbacks conectados, no solo métodos de política aislados.

## 4. Participante durable ensamblado y sus pruebas

- [x] 4.1 Crear únicamente `payments-service/src/main/resources/db/migration/V2__checkout_payment_participant.sql` y checks del diseño, sin cambiar V1 ni migraciones de ordering. Verificación: `PaymentCheckoutMigrationIT` (se ejecuta tras 4.6) migra V1→V2, conserva autorizaciones y comprueba restricciones y consultas de invariantes.
- [x] 4.2 Implementar repositorio y mapper del pago con candidato creado por el agregado, INSERT idempotente seguido de FOR UPDATE, timeout local y validación del estado cargado. Verificación: `PaymentPersistenceMapperTest` y `PaymentCheckoutConcurrencyIT` tras 4.6, sin constructor de compatibilidad ni restore fuera de persistencia. (Repositorio y mapper implementados; la concurrencia se ejecuta tras 4.6.)
- [x] 4.3 Implementar FakePaymentGateway local con movimientos persistidos, claves capture/refund, unicidad e integración en la transacción del comando. Verificación: `FakePaymentGatewayBehaviorTest` y `PaymentCheckoutCaptureIT`/`PaymentCheckoutCompensationIT` tras 4.6; aserciones de llamadas en unitarios y conteos/neto en BD real. (Pasarela implementada; los IT se ejecutan tras 4.6.)
- [x] 4.4 Implementar `PaymentEventsAdapter`, outbox y relay propio con exclusión de pendientes anteriores por saga, lote acotado, SKIP LOCKED, ACK y marcado transaccional. Verificación: `PaymentRepliesKafkaRelayTest`, `PaymentReplyMessageMapperTest` y `PaymentCheckoutPublicationIT` tras 4.6; IDs y fechas estables al reenviar. (Outbox, adaptador y relay implementados; la publicación se ejecuta tras 4.6.)
- [x] 4.5 Conectar casos de uso con TransactionTemplate en config, listener payments-checkout y scheduler vía Runnable, con Clock inyectado y sin envíos directos. Verificación: `PaymentCheckoutListenerTest`, `PaymentCheckoutConfigurationTest` y reglas de arquitectura; `PaymentCheckoutCaptureIT` comprobará después la cadena real.
- [x] 4.6 PERSONA: aplicar la P5 rediseñada de design.md, ahora que existen V2 y los tipos: relay desactivado en tests sin tocar `spring.kafka.listener.auto-startup`, replies solo de test y Clock fijo `@Primary` en `IntegrationTestBeans`, spies comunes, espera `awaitCheckoutCommandsConsumed` antes de truncar (tolerante a topic ausente, sin parar el listener ni mover offsets) y entorno Kafka de los hijos de `PaymentRestartIT` (bootstrap, listener apagado y relay apagado). Verificación: `PaymentCheckoutInfrastructureIT` comprueba aislamiento entre tests, topics reales y Clock; `PaymentRestartIT` e `IntegrationTestRulesTest` conservan su contrato. No ejecutar los IT 4.1–4.5 antes de esta tarea. (Aplicado por PERSONA y verificado: `PaymentCheckoutInfrastructureIT` y la suite completa en verde.)
- [x] 4.7 Completar y ejecutar `PaymentCheckoutCaptureIT`: aprobada, rechazada, cero/máximo, duplicadas aprobada/rechazada y validación del sobre, recorriendo Kafka y relay reales. Verificación: escenarios de captura de la matriz; conteo exacto de cobros y conservación de importe/moneda, sin escribir autorizaciones.
- [x] 4.8 Completar y ejecutar `PaymentCheckoutCompensationIT` con cuatro métodos separados: normal, duplicada, antes de la acción y acción tardía después de compensar. Añadir rechazo compensado y repetición de captura tras anular un cobro. Verificación: seis escenarios de compensación de la matriz, respuestas reales, estado conservado y neto cero.
- [x] 4.9 Completar y ejecutar `PaymentCheckoutSilentIT`: 30 sin cobro, 40 con cobro y duplicados de ambos. Verificación: tres escenarios de silencio; comprobar consumo y comando posterior en la misma partición antes de afirmar que no hay respuesta; RefundPayment siempre responde y solo invoca refund si hubo cobro.
- [x] 4.10 Completar y ejecutar `PaymentCheckoutPublicationIT`, incluidos broker inaccesible para un productor aislado, fallo de marcado tras ACK y relays concurrentes. Verificación: tres escenarios de publicación y rollback de captura/anulación al fallar el outbox; no parar el broker compartido ni mockear consultas.
- [x] 4.11 Añadir en `docs/events.md` solo la subsección `### Participante de Pagos` al final de la sección de checkout, con el texto de design.md §7, sin mover ni reescribir líneas existentes (el change de inventario reorganiza esa sección en la base); en `docs/architecture/workspace.dsl`, añadir solo lo de Pagos (descripción del contenedor, almacenamiento y relación Pagos→Kafka) con evidencia de ficheros. Verificación: `CheckoutMessagingContractDocumentationTest` de la raíz sin cambios, `PaymentReplyMessageMapperTest`, `PaymentCheckoutKafkaConfigurationTest`, revisión contra los cinco contratos y validación Structurizr con el comando documentado en el proyecto; no editar diagramas generados.

## 5. Integración cruzada de fallos, concurrencia y reinicio

- [x] 5.1 Ejecutar `PaymentCheckoutConcurrencyIT` sobre la fila inicialmente ausente y existente, con capturas/refunds solapados, duplicados y bloqueo acotado. Verificación: escenario de concurrencia de la matriz y timeout observable; a lo sumo un cobro y una anulación, estado REFUNDED y neto cero.
- [x] 5.2 Completar y ejecutar `PaymentCheckoutDeadLetterIT` con JSON ilegible, clave distinta, tipos/versiones/campos inválidos, conflictos de pedido/importe/moneda y campos adicionales válidos. Verificación: escenarios de rechazo y DLT de la matriz; clave, contenido, cabeceras, partición y offset, sin tocar el pago original.
- [x] 5.3 Verificar el ensamblado real de errores: infraestructura envuelta recuperable sin DLT, inesperadas alternadas agotadas, veneno prioritario y DLT sin confirmar. Usar los spies comunes para fallos dirigidos y recuperar en finally. Verificación: `PaymentCheckoutDeadLetterIT` y `KafkaConsumerFailureHandlingTest`; offset detenido hasta ACK y presupuesto sin reiniciar, sin detener Kafka global. (IT cubre infraestructura envuelta, inesperadas agotadas y veneno prioritario; el DLT sin confirmar queda cubierto por `KafkaConsumerFailureHandlingTest` y `PaymentCheckoutDeadLettersTest`.)
- [x] 5.4 Completar y ejecutar `PaymentCheckoutRestartIT` con dos arranques del jar real, conexiones comunes, listener padre detenido y cobro silencioso persistido antes del reinicio. Verificación: escenario «Reinicio conserva la idempotencia y la compensación», duplicado sin otro cobro y refund con neto cero. Restaurar el listener común y cerrar procesos en finally.
- [x] 5.5 Comprobar compatibilidad de las autorizaciones HTTP sin cambiar sus escenarios ni seguridad. Verificación: `PaymentAuthorizationIT`, `PaymentRestartIT`, `PaymentsSecurityMatrixIT`, `ContractNegotiationIT` y `OpenApiExportIT`; contrato generado idéntico al versionado, sin editar api/openapi.yaml.

## 6. Cierre del encargo de implementación

- [x] 6.1 Ejecutar todos los unitarios e IT de payments-service, no solo --fast: `bash ./mvnw -B verify` desde payments-service. Verificación: todos los IT anteriores constan ejecutados y pasan, más SpotBugs/PMD/ArchUnit y cobertura sin rebajas; guardar salida. (Ejecutado: 136 unitarios y 49 IT en verde; cobertura cumplida.)
- [x] 6.2 Ejecutar `graphify update .` tras modificar código, validar estrictamente este change y ejecutar `bash ./verify-quality.sh --fast` desde la raíz con timeout de al menos 600 s, sin suites paralelas. Verificación: `openspec validate add-payments-checkout-participant --strict`, tests del gate y log de Verify en verde; si falta infraestructura, comunicar el bloqueo sin sustituirla. (Ejecutado: graphify actualizado, validación estricta y `verify-quality.sh --fast` completos; pagos en verde.)
- [x] 6.3 Revisar diff final y correspondencia de escenarios con @DisplayName; confirmar que solo PERSONA tocó protegidos, que no hay cambios de código en otros servicios y que no se implementó orquestador/Inventario/API 202. Verificación: `git diff --check`, matriz siguiente completa y resultados de `PaymentAuthorizationIT`, `PaymentCheckoutCompensationIT` y `PaymentCheckoutDeadLetterIT`; no archivar ni sincronizar specs. (Revisado: `git diff --check` limpio; sin cambios en otros servicios ni en `api/openapi.yaml`; escenarios con su `@DisplayName`.)

## Scenario → @DisplayName

Cada nombre siguiente se usa literalmente como `@DisplayName("...")`; todos caben en una línea y tienen como máximo 80 caracteres. La columna no afirma que el test ya exista.

| Scenario / @DisplayName exacto | Test principal |
|---|---|
| Comandos y respuestas conservan la correlación contractual | PaymentReplyMessageMapperTest / PaymentCheckoutCaptureIT |
| Captura aprobada cobra el total fijado | PaymentCheckoutCaptureIT |
| Captura acepta cero y el máximo contractual | PaymentCheckoutCaptureIT |
| Captura rechazada no cobra | PaymentCheckoutCaptureIT |
| Captura duplicada conserva un solo cobro | PaymentCheckoutCaptureIT |
| Captura rechazada duplicada conserva el rechazo | PaymentCheckoutCaptureIT |
| Compensación normal anula el cobro | PaymentCheckoutCompensationIT |
| Compensación duplicada responde sin otra anulación | PaymentCheckoutCompensationIT |
| Compensación de un rechazo no llama a la pasarela | PaymentCheckoutCompensationIT |
| Compensación antes de la acción deja una marca | PaymentCheckoutCompensationIT |
| Acción tardía después de la compensación no cobra | PaymentCheckoutCompensationIT |
| Captura repetida después de anular un cobro no lo recrea | PaymentCheckoutCompensationIT |
| Configuración propia selecciona los cuatro comportamientos | FakePaymentGatewayBehaviorTest |
| Sin respuesta permite anular sin llamar a la pasarela | PaymentCheckoutSilentIT |
| Cobro sin respuesta puede compensarse | PaymentCheckoutSilentIT |
| Captura incierta duplicada mantiene el silencio | PaymentCheckoutSilentIT |
| Reinicio conserva la idempotencia y la compensación | PaymentCheckoutRestartIT |
| Capturas y anulaciones concurrentes conservan el neto | PaymentCheckoutConcurrencyIT |
| Comando inválido va al DLT sin cambios | PaymentCheckoutDeadLetterIT |
| Saga con datos distintos conserva el pago original | PaymentCheckoutDeadLetterIT |
| Campos adicionales no impiden procesar un comando válido | PaymentCheckoutMessageMapperTest / PaymentCheckoutDeadLetterIT |
| Fallo de persistencia revierte pago y respuesta | PaymentCheckoutPublicationIT |
| Destino caído conserva la respuesta pendiente | PaymentCheckoutPublicationIT |
| Fallo posterior al envío permite reenviar la misma respuesta | PaymentCheckoutPublicationIT |
| Publicadores concurrentes respetan el orden de la saga | PaymentCheckoutPublicationIT |
| Canales declarados respetan su propietario y configuración | PaymentCheckoutKafkaConfigurationTest / PaymentCheckoutInfrastructureIT |
| Veneno prevalece sobre infraestructura envuelta | KafkaConsumerFailurePolicyTest / PaymentCheckoutDeadLetterIT |
| Infraestructura admitida se reintenta sin agotamiento | KafkaConsumerFailurePolicyTest / PaymentCheckoutDeadLetterIT |
| Inesperadas alternadas conservan el presupuesto del registro | KafkaConsumerFailurePolicyTest / KafkaConsumerFailureHandlingTest |
| Fin de procesamiento libera el presupuesto en memoria | KafkaConsumerFailureHandlingTest |
| DLT conserva bytes y metadatos de origen | PaymentCheckoutDeadLetterIT |
| DLT indisponible mantiene el registro y el presupuesto | KafkaConsumerFailureHandlingTest / PaymentCheckoutDeadLetterIT |
