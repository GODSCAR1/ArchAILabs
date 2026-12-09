# Design

## Context

Motivación y alcance: `proposal.md`. Contrato observable: `specs/payments-checkout/spec.md`.

Estado comprobado:

- payments-service tiene `AuthorizePaymentService`, persistencia en `payments.authorizations`, V1 y API HTTP; no tiene Kafka, outbox ni pasarela de captura.
- Su `IntegrationTest` comparte PostgreSQL y WireMock, pero solo limpia autorizaciones. `IntegrationTestBeans` está vacío. `PaymentRestartIT` arranca dos procesos del jar y todavía no les pasa conexión Kafka.
- Referencias de ordering: `OutboxKafkaRelay`, `OrderEventsRelayConfiguration`, `KafkaConsumerFailurePolicy`, `KafkaConsumerFailureHandling`, `OrderEventsDeadLetters` y `OrderProjectionsConsumerConfiguration`. Son plantillas a adaptar, no dependencias de payments-service.
- Se han leído completos `docs/events.md`, ADR 0021 y enunciado S22, incluidos adaptaciones y lección 2; también ADR 0012, 0013 y 0014, mapa de contextos, glosario y `workspace.dsl`.
- Los cinco contratos v1 se conservan. CapturePayment admite cero y hasta `99999999999999999.99`; no reutilizar `AuthorizationRequest`, que aplica reglas HTTP diferentes.
- No se resuelve ningún hotspot abierto: el participante recibe el importe ya fijado y solo anula el cobro del checkout, no decide precios, cancelaciones de pedidos ni devoluciones de productos.

Decisiones de Oscar en esta propuesta: pasarela local persistente; importes 10/20/30/40 con configuración propia; silencio consumible sin bloquear Kafka; PaymentDeclined tras anulación; `paymentId = sagaId`; claves capture/refund derivadas; conflictos al DLT; V2 propia; preparación protegida por PERSONA antes de sus consumidores.

## Goals / Non-Goals

**Goals:**

- Una transacción PostgreSQL local por comando: estado, efectos del simulador y respuesta pendiente, sin transacciones distribuidas.
- Permitir que el futuro orquestador observe silencio y active su timeout sin retener el comando ni impedir la compensación.
- Dejar explícita la separación entre idempotencia monetaria y entrega al menos una vez de respuestas.

**Non-Goals:**

- No se introduce HTTP para la pasarela, ni se simula una dependencia remota con sleeps o timeouts de red.
- No se extrae una biblioteca común Kafka ni se conecta código de ordering/inventory en memoria.
- No se promete atomicidad con una pasarela externa real: sustituir el simulador requerirá otro diseño de conciliación.

## Decisions

### 1. Agregado y casos de uso separados de la autorización HTTP

Dentro de `payments-service/src/main/java/com/codeja/master_acdc/payments/`:

| Ubicación | Responsabilidad propuesta |
|---|---|
| `domain/model` | `Payment` final, constructor privado, `place(...)` y `restore(...)`; identidad, importe y estado |
| `domain/event` | `PaymentEvent` sellado y records de captura, rechazo y anulación |
| `domain/port` | `PaymentRepository`, `PaymentGateway` y `PublishPaymentEvents`; solo tipos del negocio |
| `application/port` | `CapturePaymentUseCase`, `RefundPaymentUseCase`, comandos y `PaymentDetail`; nunca devolver `Payment` |
| `application` | `CapturePaymentService`, `RefundPaymentService` y rechazo contractual local sin frameworks |
| `infrastructure/adapters/in/messaging` | listener, DTO/sobre, `PaymentCheckoutMessageMapper`, política y manejador local |
| `infrastructure/adapters/out/persistence` | repositorio y mapper de pagos, `PaymentEventsAdapter`, acceso al outbox |
| `infrastructure/adapters/out/gateway` | `FakePaymentGateway` local, persistencia de sus movimientos e idempotencia |
| `infrastructure/adapters/out/messaging` | `PaymentRepliesKafkaRelay` y recoverer del DLT |
| `infrastructure/adapters/in/scheduler` | disparador del relay mediante Runnable, sin conocer el adaptador de salida |
| `infrastructure/config` | beans, productor, topics, factory de consumo, Clock y transacciones |

Leer los `package-info.java` que existan antes de añadir clases; actualmente payments-service no tiene ninguno. DTO y mappers package-private, final y estáticos cuando corresponda. Reutilizar las convenciones del servicio, no sus reglas de autorización para el nuevo comando.

El agregado decide transiciones, si necesita captura/anulación y qué evento responde; el servicio obtiene resultados de los puertos, guarda explícitamente y publica `pullEvents()` solo si hay eventos. El adaptador de eventos hace switch exhaustivo sin default. Una repetición válida puede producir un nuevo evento de respuesta sin repetir un efecto monetario.

Alternativa descartada: extender `AuthorizePaymentService` o reutilizar su tabla; mezclaría idempotencia por sujeto JWT con idempotencia por saga y cambiaría la API fuera de alcance.

### 2. Estado del pago y conmutatividad

Estado propuesto: `PENDING`, `CAPTURED`, `DECLINED`, `CAPTURE_UNCERTAIN`, `REFUNDED`. `PENDING` solo es la creación dentro de la transacción, no un trabajo abandonado por un scheduler.

Datos: id igual a sagaId, orderId, total/moneda opcionales hasta la primera captura, estado, marca `cancelledBeforeCapture`, indicador histórico `charged` y fechas con Clock. El simulador local informa si produjo movimiento aunque suprima su respuesta externa; ambos modos silenciosos permanecen `CAPTURE_UNCERTAIN`. `charged` es evidencia local del simulador, no una inferencia basada en un timeout.

| Estado anterior | Comando/resultado | Estado siguiente | Respuesta y efecto |
|---|---|---|---|
| inexistente/PENDING | captura aprobada | CAPTURED | PaymentCaptured; un cobro |
| inexistente/PENDING | captura rechazada | DECLINED | PaymentDeclined; sin cobro |
| inexistente/PENDING | sin respuesta | CAPTURE_UNCERTAIN, charged=false | sin respuesta; sin movimiento |
| inexistente/PENDING | cobra sin respuesta | CAPTURE_UNCERTAIN, charged=true | sin respuesta; un cobro |
| CAPTURED/DECLINED | captura equivalente | sin cambio | repetir resultado; no llamar al gateway |
| CAPTURE_UNCERTAIN | captura equivalente | sin cambio | mantener silencio; no llamar al gateway |
| inexistente/PENDING | anulación | REFUNDED, cancelledBeforeCapture=true | PaymentRefunded; no llamar al gateway |
| DECLINED o incierto sin cobro | anulación | REFUNDED | PaymentRefunded; no llamar al gateway |
| CAPTURED o incierto con cobro | anulación | REFUNDED | anular una vez con refund-{sagaId}; PaymentRefunded |
| REFUNDED | anulación | REFUNDED | PaymentRefunded siempre; sin otra llamada |
| REFUNDED | captura equivalente o primera captura tardía | REFUNDED | PaymentDeclined; sin llamada ni cobro |

Una primera captura posterior a una marca sin importe asocia total/moneda al pago, sin borrar la marca ni cobrar. Las siguientes comparan ese importe por igualdad numérica y la moneda exacta. Otro orderId, total o moneda ya conocidos es veneno, no un nuevo intento de negocio. Una anulación no lleva importe: solo se contrasta el orderId, y el importe a anular sale del pago.

No hay DELETE, expiración de la marca ni ventana de negocio para compensar. RefundPayment válido siempre responde tras commit; un fallo técnico revierte y reintenta, nunca publica éxito antes de completar.

Alternativa descartada: deduplicar solo por eventId o devolver éxito antes de anular; no cubre relanzamientos con identidad nueva ni evita dinero retenido.

### 3. Pasarela local durable y atómica

`FakePaymentGateway` implementa el puerto de negocio con operaciones capture/refund. La selección de comportamiento usa BigDecimal.compareTo y configuración inmutable validada: cuatro importes distintos, no negativos y dentro del rango contractual. Valores iniciales:

| Propiedad | Valor | Efecto |
|---|---|---|
| `payments.fake-gateway.approved-amount` | 10.00 | cobro y resultado aprobado |
| `payments.fake-gateway.declined-amount` | 20.00 | resultado rechazado, sin movimiento |
| `payments.fake-gateway.no-response-amount` | 30.00 | resultado silencioso sin movimiento |
| `payments.fake-gateway.captured-no-response-amount` | 40.00 | movimiento cobrado y resultado silencioso |
| cualquier otro importe | — | aprobado |

La clave de captura es `capture-{sagaId}` y la de anulación `refund-{sagaId}`. Un movimiento equivalente existente se reproduce sin insertar otro; datos incompatibles no se sobrescriben. La anulación no tiene un modo de rechazo por importe.

Todos los accesos del fake usan el mismo datasource y la transacción local del comando. No usar REQUIRES_NEW ni commits autónomos: al ser un simulador local, un fallo del outbox puede revertir también el movimiento. `CAPTURE_UNCERTAIN` se persiste y confirma como resultado válido, no lanzando una excepción. El modo sin cobro no invoca refund; el que cobró sí, por evidencia durable.

Alternativa descartada: mapa en memoria; perdería el cobro al reiniciar. Una pasarela HTTP real tampoco entra en este change.

### 4. Migración V2, propiedad y concurrencia

Archivo nuevo: `payments-service/src/main/resources/db/migration/V2__checkout_payment_participant.sql`. Solo esquema `payments`, sin tocar V1 ni migraciones de ordering.

| Tabla propuesta | Datos y restricciones |
|---|---|
| `payments.checkout_payment` | `id UUID PRIMARY KEY` (= sagaId), `order_id UUID NOT NULL`, `total NUMERIC(19,2)` y `currency VARCHAR(3)` ambos presentes o ambos ausentes, estado acotado, `charged` y `cancelled_before_capture` no nulos, fechas timestamptz |
| `payments.fake_gateway_operation` | identidad, `payment_id` FK, `idempotency_key` única, operación CAPTURE/REFUND, importe exacto, moneda y fecha; unicidad adicional `(payment_id, operation)` |
| `payments.checkout_reply_outbox` | `id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY`, `event_id UUID UNIQUE NOT NULL`, `saga_id UUID NOT NULL`, `occurred_at TIMESTAMPTZ NOT NULL`, `message JSONB NOT NULL`, `published_at TIMESTAMPTZ` |

`NUMERIC(19,2)` permite los 17 dígitos enteros contractuales; check de total entre cero y el máximo, moneda `^[A-Z]{3}$`. No imponer catálogo ISO más restrictivo. La marca anticipada permite total/moneda ausentes; el resto de invariantes relaciona estados, `charged` y movimientos. No hay backfill ni datos iniciales nuevos. Crear índice parcial de pendientes `(saga_id, id) WHERE published_at IS NULL`. No añadir unicidad por orderId: la identidad aceptada es sagaId.

El servicio crea el candidato con `Payment.place(...)`. El repositorio inserta sus datos con `ON CONFLICT (id) DO NOTHING`, después carga esa misma fila con `FOR UPDATE` y timeout local acotado de 2 s (`SET LOCAL lock_timeout = '2s'`, en text block). Así también se serializa el caso de fila inicialmente ausente; no hay SELECT-ausente seguido de INSERT inseguro. Validar pertenencia y payload en el agregado sobre la fila bloqueada antes de invocar efectos. Cualquier timeout se deja traducir como infraestructura, no se elimina el bloqueo.

La transacción se abre con TransactionTemplate en config. Si se necesita decorador, tiene nombre y vive en infraestructura; nunca un puerto de transacción ni clase anónima en un @Bean. Los repositorios restauran con mapper dedicado. El candidato inicial y el pago final, el fake y los eventos usan la misma conexión transaccional.

Test de migración: base aislada en PostgreSQL común, migrar hasta V1, insertar autorización válida con parámetros, migrar V2 y comprobar conservación y restricciones. Añadir consultas de invariantes en `payments-service/src/main/resources/db/checks/`: importe/moneda inválidos, duplicidad de movimientos, neto de pagos anulados y referencias inconsistentes; cada fichero devuelve solo filas infractoras.

### 5. Respuestas por outbox y relay propio

`PaymentEventsAdapter` serializa los tres eventos en sobres v1 con payload `{}`. Genera eventId una vez al insertar y usa Clock para occurredAt. Cada procesamiento que deba responder crea una fila, incluidas anulaciones repetidas. No se necesita inbox: sagaId y el estado deduplican el efecto; una redelivery puede producir otra respuesta, que el orquestador ya debe tolerar.

El relay adapta `OutboxKafkaRelay` con lote máximo 100, `FOR UPDATE SKIP LOCKED` y exclusión de una fila mientras exista otra pendiente de la misma saga con `id` menor. El bloqueo del pago durante la inserción ordena sus respuestas; los huecos de la secuencia no importan. Reclama como máximo una por saga por pasada. Envía a `ordering.checkout-replies` con clave sagaId, espera ACK y marca published_at dentro de la misma transacción y bloqueo del relay.

eventId, occurredAt y message no se reconstruyen al reenviar. Si falla el envío o el marcado, queda pendiente. Un ACK seguido de rollback permite duplicado, no pérdida. Solo relay y recoverer DLT poseen KafkaTemplate; ningún listener, servicio ni agregado envía directamente.

Productor con acks=all, idempotencia, max.in.flight=1 y sin cabeceras de tipos, igual que ordering. El scheduler se conecta con `relay::publishPending`, habilitado por defecto y desactivado en el contexto común de test para invocarlo determinísticamente.

Alternativa descartada: enviar desde el listener y después guardar; abre la ventana de pérdida/duplicación de dinero y respuesta.

### 6. Frontera de consumo y política local completa

Listener con id y grupo `payments-checkout`, container factory propio, concurrencia inicial 1 y ACK por registro después del commit. Deserializar como árbol JSON con ErrorHandlingDeserializer, sin confiar en cabeceras de tipos. El factory construye el JacksonJsonDeserializer con un JsonMapper propio y `DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS`: el decimal debe ser exacto desde los bytes originales, antes de llegar al mapper. La propiedad del tipo por defecto no basta para garantizarlo.

El mapper valida tipo/versión sin truncar números, UUID conforme al formato contractual sin exigir minúsculas, fecha con zona, clave igual a sagaId, payload requerido, decimal exacto y moneda; admite campos adicionales. No aceptar coerción texto→número, ni pasar total por double/float. Probar `99999999999999999.99` a partir de JSON crudo y también `1.2300`, equivalente a 1.23, para no confundir escala con precisión significativa.

El listener solo traduce y llama al caso de uso. Un `PaymentCheckoutCommandRejectedException` local identifica veneno; mapper y conflictos del pago se traducen a ese rechazo sin ocultar fallos de almacenamiento. No necesita JWT transportado por Kafka ni cambia seguridad HTTP.

Adaptar localmente la política y el manejador de ordering, sin imports entre servicios. Mantener los seis venenos comunes explícitos y añadir el rechazo de Pagos. Mantener el inventario de infraestructura completo de docs/events.md; como payments-service no depende de Mongo, sus dos familias pueden reconocerse por el nombre cualificado exacto en la jerarquía de clases, sin añadir driver, Class.forName ni admitir MongoException genérica. Las familias disponibles se comprueban por tipo. El conjunto de nombres se prueba como whitelist; no se clasifica por texto de la excepción.

Obligaciones de la adaptación:

- Recorrer getCause con conjunto por identidad; veneno > infraestructura > inesperada, no suppressed.
- Infraestructura: 500/1000/2000/4000/8000/16000/30000 ms, continuar a 30000 sin agotamiento.
- Inesperadas: 100/200/400 ms y DLT al cuarto fallo; el contador no se reinicia al alternar excepciones o infraestructura.
- Identidad por grupo/consumidor, topic, partición y offset. Liberar al éxito, recuperación, revocación y fin del hilo; conectar callbacks de éxito/rebalance y limpieza del manejador, no limitarse a copiar `forgetConsumer` sin invocarlo. La copia actual de ordering sirve de base, no prueba por sí sola esta conexión.
- DLT con serialización dual byte[]/JSON, clave original, cabeceras y misma partición; `failIfSendResultIsError=true`. Si no confirma, no adelantar offset, no reiniciar presupuesto agotado y esperar como infraestructura antes de volver a conservar.
- No ampliar categorías a DataAccessException, SQLException, KafkaException ni TransactionException genéricas. DuplicateKeyException e integridad siguen siendo inesperadas.

Tests de política y manejador sin Spring, con esperas observadas como valores; pruebas reales Kafka/PostgreSQL para conservación, ACK y recuperación. No detener el broker compartido: provocar errores por registro mediante spies comunes o fallos de productores aislados.

### 7. Topología y documentación

`PaymentCheckoutKafkaConfiguration` declara únicamente en producción:

- `payments.checkout-commands`: 6 particiones, réplica 1, retention.ms=604800000, retention.bytes=-1, cleanup.policy=delete.
- `payments.checkout-commands-dlt`: 6 particiones, réplica 1, cleanup.policy=delete; no se inventa otra política de retención para el DLT.

`ordering.checkout-replies` no tiene NewTopic productivo en Pagos y su creación automática está desactivada. El orquestador lo declarará en su change; las pruebas lo crean según §8. No declarar su DLT en este servicio.

En `docs/events.md`, no mover ni reescribir líneas existentes: el change de inventario reorganiza la sección de checkout en la rama base. Añadir solo una subsección `### Participante de Pagos` al final de la sección de checkout, con este texto:

> Pagos consume CapturePayment y RefundPayment con el grupo payments-checkout y publica sus respuestas desde payments.checkout_reply_outbox, con clave sagaId. PaymentDeclined también significa «no se cobró porque ya estaba anulado» cuando CapturePayment llega tras una anulación; no introduce un motivo nuevo. Un resultado sin respuesta conserva el estado incierto, confirma el consumo y no publica respuesta de captura. RefundPayment responde siempre, también sin cobro o al repetirse; si no hubo cobro no llama a la pasarela. Los reenvíos del relay conservan eventId y occurredAt; una nueva respuesta encolada puede tener otra identidad.

El resto de la sección y sus tablas contractuales quedan como están; Inventario y el orquestador no se presentan como implementados. `CheckoutMessagingContractDocumentationTest` de la raíz conserva su comprobación histórica sin cambios; `PaymentCheckoutKafkaConfigurationTest` y los IT nuevos comprueban la activación real del participante.

Actualizar `docs/architecture/workspace.dsl` mínimamente y solo en lo relativo a Pagos, con evidencia en los nuevos ficheros: descripción del contenedor pagos, su almacenamiento y relación nueva Pagos→Kafka (consumo de comandos, publicación de respuestas y DLT). Mantener la relación HTTP, vistas y claves existentes; no tocar diagramas generados. Esta documentación raíz acompaña al cambio con autorización expresa del encargo; no se modifica código de otros servicios.

### 8. Preparación PERSONA exacta y orden de desbloqueo

Estos cambios se documentan aquí, NO se ejecutan en la propuesta ni los hará el apply del agente sin nueva autorización. La persona los aplica por fases antes del primer test que los necesite. No abrir ventanas amplias ni modificar guardianes.

#### P1. Mapa de contextos, antes de crear persistencia o integración

En `docs/domain/context-map.md`, después del párrafo de datos de payments-service, añadir:

> **Participante de Pagos del checkout (lab S22, ADR 0021):** payments-service es dueño de payments.checkout_payment, payments.fake_gateway_operation y payments.checkout_reply_outbox. El pago tiene id igual a sagaId y conserva su marca de anulación; los movimientos simulados y las respuestas se guardan en su esquema payments. Ningún otro servicio accede a estas tablas. Las autorizaciones HTTP de payments.authorizations y el intento OrderPayments de ordering no cambian.

Añadir a la tabla de relaciones, sin reemplazar la fila 5:

| # | Upstream → Downstream | Patrón | Se integra por | Desde (código) | Estado |
|---|---|---|---|---|---|
| 5b | Pedidos ⇄ participante de Pagos | Comandos y respuestas con lenguaje publicado, SAGA orquestada | payments.checkout-commands / ordering.checkout-replies, clave sagaId; respuestas por outbox propio | ordering.infrastructure.adapters.out.messaging (futuro) → payments.infrastructure.adapters.in.messaging; payments.infrastructure.adapters.out.messaging → ordering.infrastructure.adapters.in.messaging (futuro) | Pagos en este change; orquestador pendiente (ADR 0021) |

No crear contexto undécimo, puerto Java compartido ni acceso a tablas ajenas: ADR 0013 mantiene los contextos y ADR 0021 especializa la integración del checkout respecto de ADR 0014.

#### P2. Dependencias, antes de compilar cualquier clase Kafka

En `payments-service/pom.xml`, dentro de dependencies, añadir exactamente estos artefactos sin versión, gestionados por el parent Boot 4.1.1, como en el POM raíz:

```xml
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-kafka</artifactId>
</dependency>
<dependency>
  <groupId>org.testcontainers</groupId>
  <artifactId>testcontainers-kafka</artifactId>
  <scope>test</scope>
</dependency>
```

No añadir Mongo, librería compartida ni validador JSON Schema nuevo. Los tests de mapper comparan fixtures contractuales y límites; el gate contractual existente sigue validando los esquemas y ejemplos de `api/events/`.

#### P3. Configuración principal, antes de arrancar el participante

Añadir a `payments-service/src/main/resources/application.properties`, sin cambiar las propiedades actuales:

```properties
# Checkout S22: bootstrap lo proporcionan SPRING_KAFKA_BOOTSTRAP_SERVERS o ServiceConnection.
spring.kafka.producer.acks=all
spring.kafka.producer.key-serializer=org.apache.kafka.common.serialization.StringSerializer
spring.kafka.producer.value-serializer=org.springframework.kafka.support.serializer.JacksonJsonSerializer
spring.kafka.producer.properties[spring.json.add.type.headers]=false
spring.kafka.producer.properties[enable.idempotence]=true
spring.kafka.producer.properties[max.in.flight.requests.per.connection]=1
spring.kafka.producer.properties[delivery.timeout.ms]=5000
spring.kafka.producer.properties[request.timeout.ms]=2000
spring.kafka.producer.properties[max.block.ms]=5000
spring.kafka.consumer.group-id=payments-checkout
spring.kafka.consumer.auto-offset-reset=earliest
spring.kafka.consumer.enable-auto-commit=false
spring.kafka.consumer.key-deserializer=org.apache.kafka.common.serialization.StringDeserializer
spring.kafka.consumer.value-deserializer=org.springframework.kafka.support.serializer.ErrorHandlingDeserializer
spring.kafka.consumer.properties.spring.deserializer.value.delegate.class=org.springframework.kafka.support.serializer.JacksonJsonDeserializer
spring.kafka.consumer.properties.spring.json.value.default.type=tools.jackson.databind.JsonNode
spring.kafka.consumer.properties.spring.json.use.type.headers=false
spring.kafka.consumer.properties.allow.auto.create.topics=false
spring.kafka.listener.ack-mode=record
payments.checkout.relay.enabled=${PAYMENTS_CHECKOUT_RELAY_ENABLED:true}
payments.checkout.relay.fixed-delay-ms=${PAYMENTS_CHECKOUT_RELAY_FIXED_DELAY_MS:1000}
payments.fake-gateway.approved-amount=${PAYMENTS_FAKE_GATEWAY_APPROVED_AMOUNT:10.00}
payments.fake-gateway.declined-amount=${PAYMENTS_FAKE_GATEWAY_DECLINED_AMOUNT:20.00}
payments.fake-gateway.no-response-amount=${PAYMENTS_FAKE_GATEWAY_NO_RESPONSE_AMOUNT:30.00}
payments.fake-gateway.captured-no-response-amount=${PAYMENTS_FAKE_GATEWAY_CAPTURED_NO_RESPONSE_AMOUNT:40.00}
```

El factory y ProducerFactory propios consumen KafkaProperties y KafkaConnectionDetails, como ordering; respetan ServiceConnection. `@KafkaListener` fija también explícitamente su grupo/id para no depender del nombre de la aplicación.

#### P4. Contenedor común, antes de cualquier IT Kafka

En `payments-service/src/test/java/com/codeja/master_acdc/TestcontainersConfiguration.java` añadir el import `org.testcontainers.kafka.KafkaContainer` y este bean, idéntico al de la raíz:

```java
@Bean
@ServiceConnection
KafkaContainer kafka() {
  return new KafkaContainer(DockerImageName.parse("apache/kafka:4.2.1"))
      .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false")
      .withReuse(true);
}
```

Mantener el bloqueo de archivo, PostgreSQL por worktree y el resto de contenedores. No añadir etiquetas específicas a Kafka ni Slf4jLogConsumer: se debe compartir la instancia reutilizada con la raíz.

#### P5. Preparación y limpieza comunes, antes del primer IT nuevo

Sigue el patrón de la raíz (`src/test/java/com/codeja/master_acdc/IntegrationTest.java`, `awaitProjectionConsumers`): el listener `payments-checkout` arranca siempre y cada test espera a que su grupo haya consumido lo publicado antes de vaciar la base. No se detiene el listener ni se mueven offsets.

1. Añadir a `payments-service/src/test/resources/application-default.properties` solo esta línea, manteniendo las existentes:

   ```properties
   payments.checkout.relay.enabled=false
   ```

   No añadir `spring.kafka.listener.auto-startup=false`: el listener común arranca y consume como en producción. El relay es lo único desactivado, y los tests lo invocan de forma determinista (`relay::publishPending`).

2. En `payments-service/src/test/java/com/codeja/master_acdc/IntegrationTestBeans.java` añadir un bean `NewTopic checkoutRepliesTopic()` con `TopicBuilder.name("ordering.checkout-replies").partitions(6).replicas(1).config("retention.ms", "604800000").config("retention.bytes", "-1").config("cleanup.policy", "delete").build()`. Imports: NewTopic y TopicBuilder de Kafka, Bean de Spring. Solo test; no declarar checkout-replies-dlt.

3. Añadir en esa misma configuración un `@Bean @Primary Clock checkoutTestClock()` que devuelva `Clock.fixed(Instant.parse("2031-04-01T10:00:00Z"), ZoneOffset.UTC)`, con imports `java.time.*` explícitos y `Primary`. El bean productivo de Clock se denomina `paymentsClock`; no sobrescribirlo.

4. En la base `payments-service/src/test/java/com/codeja/master_acdc/IntegrationTest.java`, inyectar KafkaAdmin y añadir el método común `awaitCheckoutCommandsConsumed()`, modelado en `awaitProjectionConsumers` de la raíz: con `Admin.create(kafkaAdmin.getConfigurationProperties())`, Awaitility a 60 s y sondeo de 100 ms hasta que el grupo `payments-checkout` no tenga lag en `payments.checkout-commands`. Si el topic aún no existe, el lag es cero; en las particiones sin offset confirmado se cuenta desde `earliest`. No parar el listener ni mover offsets. Añadir spies comunes `@MockitoSpyBean protected CapturePaymentUseCase spiedCapturePayment`, `RefundPaymentUseCase spiedRefundPayment` y `PublishPaymentEvents spiedPaymentEvents`, con sus imports. Son para fallos dirigidos del caso de uso/publicación, no para sustituir la BD ni el fake en los escenarios monetarios. Los consumidores de prueba de replies/DLT usan grupos únicos y offsets iniciales capturados antes de enviar para no leer datos de otros IT.

5. Sustituir la limpieza SQL actual por este text block, solo cuando V2 y los beans nuevos ya existan:

   ```sql
   TRUNCATE TABLE payments.checkout_reply_outbox,
     payments.fake_gateway_operation, payments.checkout_payment,
     payments.authorizations RESTART IDENTITY
   ```

6. Orden común de `@BeforeEach`: esperar con `awaitCheckoutCommandsConsumed()` a que el grupo haya consumido todo lo publicado; después truncar las cuatro tablas y restablecer WireMock y JWKS igual que ahora. No hay `@AfterEach` de drenaje: el siguiente `@BeforeEach` aísla el histórico del test anterior sin reprocesarlo contra una BD vacía y, si hay lag, el test falla mostrando topic/partición/offset desde Awaitility. Usar Awaitility, no Thread.sleep.

7. Actualizar `PaymentRestartIT.startService(...)` antes de ejecutar el IT existente: inyectar KafkaContainer y pasar al proceso hijo `SPRING_KAFKA_BOOTSTRAP_SERVERS=kafka.getBootstrapServers()`, `SPRING_KAFKA_LISTENER_AUTO_STARTUP=false` y `PAYMENTS_CHECKOUT_RELAY_ENABLED=false`. Así el test de autorizaciones conserva su comportamiento y no compite con el participante del contexto común. Este ajuste del test no cambia la API ni requiere otro contexto Spring.

Los puntos 1–4 pueden prepararse una vez existan los tipos; 5–7 se aplican antes de ejecutar IT con V2. No modificar la base raíz. Ninguna subclase añade @Import, properties, mocks, perfiles o contenedores propios.

### 9. Verificación y trazabilidad

- Unitarios sin Spring: agregado, todos los métodos públicos de casos de uso, fake por sus reglas puras, mappers, productor contractual y política/manejador.
- IT con PostgreSQL y Kafka reales, heredando IntegrationTest: `PaymentCheckoutCaptureIT`, `PaymentCheckoutCompensationIT` (cuatro métodos distintos obligatorios), `PaymentCheckoutSilentIT`, `PaymentCheckoutConcurrencyIT`, `PaymentCheckoutPublicationIT`, `PaymentCheckoutDeadLetterIT`, `PaymentCheckoutMigrationIT` y `PaymentCheckoutRestartIT`.
- El test de reinicio arranca/detiene el jar real como `PaymentRestartIT`, detiene primero el listener padre, pasa Kafka/PostgreSQL/JWKS del contexto común, persiste captura silenciosa de 40, reinicia el proceso y prueba captura duplicada seguida de anulación. No cuenta como reinicio recrear un objeto o consultar la misma instancia.
- Comprobar el silencio tras confirmar el offset del comando y una captura posterior de control en la misma partición; entonces inspeccionar ausencia de respuesta y movimientos. No basarse en «no apareció durante N segundos».
- Las cuatro compensaciones y las capturas recorren comando real → listener → transacción → outbox → relay → respuesta real; aserciones de estado, conteo y neto. Los tests no leen tablas de ordering ni inventory.
- Validar los tres mensajes producidos contra sus ejemplos canónicos, tipos/campos y límites sin infraestructura; conservar ejemplos copiados byte a byte desde `api/events/`. Ejecutar además el gate de contratos raíz.
- Cada Scenario se traza a `@DisplayName` exacto en tasks.md. Rechazos comprueban efectos locales; la ausencia de cambios en pedido/stock se garantiza además por aislamiento y las reglas de arquitectura, no accediendo a sus tablas desde Pagos.

### Reglas de arquitectura

- `domain` solo depende de Java y dominio; `application` solo de Java, dominio y aplicación. Ni Spring, Jackson, JDBC, HTTP ni Kafka en el núcleo.
- `adapters/in` depende de casos de uso, no de puertos de salida ni del agregado. Mappers y DTO no contienen negocio.
- Adaptadores no se llaman entre sí: config conecta puertos y usa Runnable para el scheduler. KafkaTemplate queda en adapters/out/messaging, también para DLT.
- Cero imports a ordering, inventory, identity, catalog o pricing y cero accesos a su persistencia. Sin shared kernel nuevo: ADR 0013; integración por contratos y esquema propio: ADR 0014, especializado por ADR 0021.
- Sin cambios de dependencias o reglas congeladas para eludir guardianes; ejecutar `ArchitectureTest`, `HexagonalArchitectureTest`, `ContextMapTest`, `PersistenceRulesTest`, `IntegrationTestRulesTest` y `ConventionsTest` existentes de payments-service.
- Si se necesita ampliar un guardián para Kafka, será tarea PERSONA separada, sin debilitar reglas; este plan no modifica ArchUnit ni sus stores.

## Risks / Trade-offs

- [El fake comparte transacción local] → es suficiente para el lab y conserva el cobro silencioso al commit; no afirmar garantías sobre una pasarela remota.
- [Se puede reenviar una respuesta y crear nuevas respuestas a duplicados] → efectos monetarios por saga/clave y estado; consumidor debe tolerar entrega al menos una vez.
- [Sin ordering.checkout-replies en un despliegue aislado] → respuestas quedan pendientes; lo declara el orquestador, solo test lo prepara aquí.
- [Kafka reutilizado conserva histórico] → bloqueo entre suites, offsets y limpieza comunes; no modificar el broker global ni ejecutar suites en paralelo.
- [La copia de la política puede divergir] → mismo inventario de casos y esperas, más pruebas de callbacks de limpieza y DLT fallido.
- [Primer CapturePayment tras anulación no tenía importe previo] → fijarlo solo como referencia para detectar conflictos futuros; no activar un cobro.
- [El contador de inesperadas es volátil] → documentar el límite de asignación/reinicio de docs/events.md, sin prometer cuatro ejecuciones globales.
- [Dependencias protegidas bloquean el apply] → PERSONA realiza P1–P5 antes de compilar/ejecutar sus consumidores; no improvisar mocks ni saltar Verify.

## Migration Plan

1. Revisar y aprobar esta propuesta; no comenzar implementación en este workflow.
2. PERSONA actualiza el mapa y dependencias P1–P2; implementar V2 aditiva, dominio y adaptadores sin tocar autorizaciones.
3. PERSONA aplica P3 y P4; después P5 al existir tipos y V2, antes del primer IT dependiente.
4. Ejecutar unitarios e IT de payments-service, incluida regresión HTTP, restart y migración; actualizar docs/events.md y C4 en el mismo PR.
5. Desplegar Pagos antes de habilitar comandos del orquestador. commands y DLT se crean aquí; hasta que exista replies, el outbox espera y no pierde respuestas.
6. Rollback operativo: detener consumo/relay del participante y deshabilitar su activación en el despliegue; conservar las tablas V2 y pendientes. El binario HTTP anterior puede seguir usando V1 sin contraer ni borrar datos. No editar migraciones publicadas ni marcar artificialmente respuestas como enviadas.
