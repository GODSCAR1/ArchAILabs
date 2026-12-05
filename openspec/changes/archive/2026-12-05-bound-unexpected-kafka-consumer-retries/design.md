# Design

## Context

Motivación y alcance: [proposal.md](proposal.md). Se han revisado los dos manejadores, los listeners, los adaptadores de persistencia y los tests actuales antes de cerrar las decisiones con la persona.

### Estado observado

| Área | Implementación y evidencia |
|---|---|
| Catálogo | `catalog-service/src/main/java/com/codeja/master_acdc/catalog/infrastructure/config/OrderEventsConsumerConfiguration.java:56-78` usa un `DefaultErrorHandler` común para pedidos y stock: `ExponentialBackOff(500, 2)`, tope 30 s y duración ilimitada. Añade `OrderEventRejectedException` y `StockLevelEventRejectedException` a los no reintentables. `StockLevelEventsConsumerConfiguration:27-50` reutiliza ese manejador, no el deserializador ni el grupo de pedidos. |
| Pedidos | `src/main/java/com/codeja/master_acdc/ordering/infrastructure/config/OrderProjectionsConsumerConfiguration.java:34-43` hace lo mismo para resumen, detalle y ventas diarias, con `OrderProjectionRejectedException`. Los tres listeners solo mapean y llaman a su puerto de proyección. |
| Recuperación | Ambos destinos son `<topic>-dlt` en la misma partición. Ordering usa `OrderEventsDeadLetters`, con `acks=all` y espera del resultado; Catálogo crea su recoverer en configuración. En Spring Kafka 4.1.1, `failIfSendResultIsError` es verdadero por defecto. No confundir agotamiento de procesamiento con fallo al conservar la copia en el DLT. |
| Mongo de Catálogo | `ProductSalesViewMongoAdapter` y `CatalogStockMongoAdapter` dejan propagarse las excepciones de `MongoTemplate`. El primero absorbe `DuplicateKeyException` solo durante creación concurrente del documento, no cualquier fallo posterior. |
| Mongo de Pedidos | `OrderSummaryProjector` y `OrderDetailProjector` absorben duplicados solo al crear el esqueleto; el resto se propaga. `DailySalesProjector` deja pasar fallos de Mongo, rechaza importes con `OrderProjectionRejectedException` y puede lanzar `IllegalStateException` si la agregación no devuelve fila. Ese último caso no acredita indisponibilidad. |
| Traducción de Mongo | El traductor de Spring Data MongoDB 5.1.1 convierte sockets/timeouts de selección en `DataAccessResourceFailureException`, duplicados en `DuplicateKeyException`, errores de integridad en `DataIntegrityViolationException` y otros errores en categorías de uso, permisos o `UncategorizedMongoDbException`. No todos son infraestructura reintentable. |
| PostgreSQL | `OrderRepositoryAdapter` delega en Spring Data JPA y `OrderPaymentJdbcAdapter` en `JdbcTemplate`, sin envolver los fallos de persistencia en un genérico de aplicación. JDBC traduce conexión, timeout y bloqueo a subclases de `DataAccessException`, pero también traduce SQL inválido e integridad a otras subclases. `OrderNotConfirmableException` es negocio, no conexión caída. La apertura de transacciones puede fallar con `CannotCreateTransactionException`. |
| Fuera del consumidor | Los tres proyectores Kafka de Pedidos escriben en Mongo, sin JDBC. PostgreSQL se usa en comandos, relay y pasada legada. `OutboxKafkaRelay` envuelve fallos de envío en `IllegalStateException` con causa; este cambio no altera su política. Catálogo no usa PostgreSQL. |
| Tests que necesitan otro estímulo | `OrderEventsConsumerIT` y `StockLevelEventsConsumerIT` simulan indisponibilidad con `IllegalStateException`. `OrderProjectionRunnerIT` y `DailySalesProjectionRunnerIT` fuerzan índices únicos para provocar duplicados. Bajo la decisión nueva, esos fallos son inesperados, no una prueba de caída de Mongo. Cambiar el estímulo, no eliminar las garantías de recuperación. |

Los fuentes locales de Spring Kafka 4.1.1 confirman además que los fatales predeterminados incluyen conversión, resolución de argumentos, `NoSuchMethodException` y `ClassCastException`; y que el contador de `FailedRecordTracker` se reinicia por defecto al cambiar la excepción. Un simple selector de dos backoffs no cumple el presupuesto acumulado acordado.

## Goals / Non-Goals

**Goals:**

- Aplicar exactamente la clasificación elegida por la persona, con un único resultado para toda la cadena causal y sin clasificar por texto del mensaje.
- Usar los mecanismos existentes de consumo bloqueante y recuperación; mantener aislados los cinco consumidores y su estado de reintento.
- Probar la política sin esperas reales y comprobar por Kafka real el DLT, el número de intentos, el avance de la misma partición y la recuperación de infraestructura.

**Non-Goals:**

- No mover reglas al dominio ni añadir llamadas entre servicios, librerías comunes, retry topics, tablas o contratos nuevos.
- No garantizar aislamiento entre todas las particiones asignadas a un mismo hilo durante una indisponibilidad: continúa el consumo bloqueante actual. Se elimina el bloqueo indefinido por inesperadas, no se rediseña la concurrencia.
- No modificar la pasada legada ni persistir contadores de reintento a través de reinicios del proceso.

## Decisions

### 1. Contrato común, implementación local

Decisión humana: una tabla normativa en `docs/events.md`, implementada localmente en cada servicio, con casos equivalentes en tests unitarios. No introducir módulo común, dependencia entre servicios ni cambios en sus `pom.xml`.

La política técnica y el estado de reintento vivirán en un adaptador de entrada de mensajería con nombre, en cada `infrastructure/adapters/in/messaging/`, que ensamblará su configuración. No repartir la clasificación entre listeners y proyectores ni añadir interfaces para una sola implementación. El ensamblado protegido solo conecta la política y el recoverer existentes.

Alternativas descartadas: copiar únicamente dos listas en los `@Bean` no controla los cambios de categoría; una biblioteca común añade acoplamiento y cambios de build innecesarios.

### 2. Clasificación exhaustiva de causas

Recorrer `getCause()` completo, incluidos envoltorios de Kafka y de aplicación, con detección por identidad de causas cíclicas. No inspeccionar mensajes ni `suppressed`; no conservar excepciones o payloads en el estado. Aplicar `isInstance` para incluir subclases.

Prioridad global, no «primera coincidencia al recorrer»:

1. Si cualquier causa es veneno/fatal, no reintentar.
2. Si no hay veneno y alguna causa pertenece a la lista de infraestructura, reintentar indefinidamente.
3. En otro caso, inesperada.

| Categoría | Clases admitidas en ambos servicios |
|---|---|
| Veneno común | `org.springframework.kafka.support.serializer.DeserializationException`, `org.springframework.messaging.converter.MessageConversionException`, `org.springframework.kafka.support.converter.ConversionException`, `org.springframework.messaging.handler.invocation.MethodArgumentResolutionException`, `java.lang.NoSuchMethodException`, `java.lang.ClassCastException`: la lista fatal predeterminada de Spring Kafka 4.1.1, conservada expresamente. |
| Veneno de Catálogo | `OrderEventRejectedException`, `StockLevelEventRejectedException`. |
| Veneno de Pedidos | `OrderProjectionRejectedException`, incluidas confirmaciones sin importe o con importe inválido. |
| Infraestructura común | `org.springframework.dao.TransientDataAccessException`, `org.springframework.dao.RecoverableDataAccessException`, `org.springframework.dao.DataAccessResourceFailureException`, `org.springframework.transaction.CannotCreateTransactionException`, `com.mongodb.MongoSocketException`, `com.mongodb.MongoTimeoutException`, `org.apache.kafka.common.errors.RetriableException`. |
| Inesperada | Cualquier otra excepción: entre ellas `NullPointerException`, `IllegalStateException`, `DuplicateKeyException`, `DataIntegrityViolationException`, errores de consultas y las demás `DataAccessException`, salvo que su cadena contenga veneno o infraestructura admitida. |

No admitir en bloque `DataAccessException`, `MongoException`, `SQLException`/`PSQLException`, `KafkaException` ni `TransactionException`. Los bloqueos y timeouts de consulta traducidos heredan de `TransientDataAccessException`; conexión caída traducida hereda de `DataAccessResourceFailureException`. Un wrapper genérico de aplicación con causa de socket sí es infraestructura; un rechazo explícito con esa misma causa sigue siendo veneno.

La decisión conserva los fatales técnicos de Kafka como excepción expresa a «cualquier otra excepción»: por ejemplo, `ClassCastException` no recibe tres reintentos. No ampliar la lista por analogía a fallos de autenticación o configuración del broker. Los fallos sin registro del ciclo de vida del consumidor no se convierten en mensajes DLT mediante esta política.

Alternativas descartadas: analizar solo la raíz pierde un rechazo envolvente; analizar solo el wrapper pierde fallos de conexión; declarar toda excepción de datos reintentable deja de nuevo bugs bloqueando el grupo.

### 3. Presupuesto por registro, no por clase de excepción

| Estado observado en un fallo de procesamiento | Siguiente acción |
|---|---|
| Veneno/fatal | Recuperar al DLT sin espera de procesamiento. |
| Infraestructura admitida | Esperas de 500, 1000, 2000, 4000, 8000, 16000 y 30000 ms; continuar a 30000 ms sin agotamiento. No consumir ni borrar el presupuesto de inesperadas. |
| Primera inesperada | Conceder primer reintento tras 100 ms. |
| Segunda inesperada del registro | Conceder segundo reintento tras 200 ms. |
| Tercera inesperada del registro | Conceder tercer reintento tras 400 ms. |
| Cuarta inesperada del registro | Intentar el DLT, sin otra espera ni un presupuesto nuevo. |
| Recuperación al DLT fallida | Mantener pendiente y presupuesto agotado; reintentar su conservación sin límite y sin adelantar el offset. |

La identidad lógica es grupo/consumidor + topic + partición + offset, no clave de negocio ni solo offset. Un handler es compartido por varios listeners: no mezclar contadores entre grupos, topics ni hilos. Mantener estado mínimo solo de registros pendientes, liberándolo al completar, entregar al DLT o dejar de poseer la asignación/hilo; no acumular un mapa histórico ilimitado.

Conservar `DefaultErrorHandler` y su recoverer. La política debe observar **cada** fallo y ofrecer una ejecución de backoff que vuelva a evaluar su categoría actual, por ejemplo mediante `RetryListener.failedDelivery` y un `BackOffExecution` por registro. Desactivar el reinicio automático por cambio de tipo y por fallo de recovery. La clasificación fatal del framework y el selector local deben dar el mismo resultado para toda la cadena; no permitir que un selector invocado únicamente al crear/reiniciar el estado congele infraestructura o inesperada para siempre.

Prueba determinista del manejador ensamblado, sin Kafka real: inesperada, inesperada, cinco fallos de infraestructura, inesperada, inesperada. Las esperas inesperadas son 100/200/400 ms en total; durante infraestructura no hay `STOP`; la cuarta inesperada activa el DLT. Alternar tipos inesperados, envoltorios o fallos de entrega al DLT tampoco abre otro presupuesto.

Se asume el alcance en memoria de la asignación activa, como el handler actual: reiniciar o reasignar puede volver a procesar el evento con presupuesto nuevo. No se introduce progreso durable distinto del offset. Es un límite documentado, no una garantía global de cuatro ejecuciones a través de reinicios.

Alternativas descartadas: `FixedBackOff(0, 2)` pierde eventos durante una caída; dos backoffs estáticos o reiniciar al cambiar de tipo permiten bloqueos indefinidos; un contador durable cambia el alcance y la persistencia.

### 4. Confirmar el DLT antes de avanzar

Reutilizar destinos, seis particiones, serialización dual de bytes/mensajes y cabeceras de origen. Las pruebas de ordering deben distinguir `DLT_ORIGINAL_CONSUMER_GROUP`: otros grupos pueden entregar al mismo DLT el mismo registro.

Hacer explícita y probar la espera del resultado del recoverer (`failIfSendResultIsError=true`), sin depender solo del valor predeterminado. Si falla, propagar la excepción técnica al handler sin confirmar el offset. Reintentar con espera de infraestructura, sin bucle ocupado y sin restablecer el presupuesto inesperado. No prometer exactamente una copia DLT ante un ACK perdido: la entrega continúa siendo al menos una vez.

En ordering, modificar `OrderEventsDeadLetters` solo para esa garantía si hace falta, con intervención humana. En Catálogo mantener los destinos por topic del recoverer actual; no unificar sus factories ni grupos.

Alternativa descartada: dar por recuperado tras `send` sin confirmación pierde el evento si el DLT está caído.

### 5. Tests y trazabilidad

- Unitarios sin Spring en cada servicio: tabla completa de clases/subclases, clases excluidas, wrappers, prioridades mixtas, causas cíclicas, fatales conservados, backoffs y acumulación por registro/grupo/partición. Comprobar que ambos módulos implementan la tabla normativa mediante el mismo inventario de casos, sin infraestructura de tests compartida ni parser documental nuevo.
- Mantener `OrderEventsConsumerConfigurationTest` y añadir el equivalente de ordering; verificar el handler ensamblado, no solo un clasificador aislado. Las pruebas de backoff avanzan `nextBackOff()` sin `Thread.sleep`.
- Catálogo: reutilizar `spiedProductSalesView` y `spiedStock` de su `IntegrationTest`; sustituir los `IllegalStateException` de indisponibilidad por `DataAccessResourceFailureException`. Usar un bug inyectado solo para el evento objetivo, no para el centinela.
- Ordering: una PERSONA ya añadió `spiedSummaryProjection`, `spiedDetailProjection` y `spiedDailySalesProjection` a `src/test/java/com/codeja/master_acdc/IntegrationTest.java` (tarea 1.2 completada). Reutilizarlos sin añadir `@MockitoSpyBean`, propiedades ni contexto distinto en subclases. Se ha comprobado su presencia en el código; la ejecución de los tests de implementación sigue pendiente.
- En `OrderProjectionRunnerIT` y `DailySalesProjectionRunnerIT`, sustituir los índices únicos artificiales por fallos de infraestructura tipados usando esos spies. Conservar nombres y aserciones de recuperación; añadir casos distintos para duplicados/errores de integridad como inesperadas. No relajar los proyectores ni tragarse la excepción.
- Cinco consumidores reales: ventas de Catálogo, disponibilidad de Catálogo, resumen, detalle y ventas diarias. Para cada uno: cuatro fallos inesperados, DLT y centinela procesado en la misma partición explícita; además, más de cuatro fallos de infraestructura, ausencia de DLT y recuperación sin duplicados.
- En los IT de inesperadas de los cinco consumidores, comprobar topic DLT, partición, clave, cabeceras de origen/grupo y contenido recuperable. Para **DLT indisponible**, ejecutar únicamente un IT por servicio: ventas en `OrderEventsConsumerIT` y el existente `"Si el topic de fallos no acepta el mensaje, el offset no avanza y se reprocesa"` de `OrderProjectionRunnerIT`, extendido para comprobar una proyección (resumen), su offset y el centinela de la misma partición. No multiplicar esos IT por consumidor ni por categoría de fallo.
- Las tareas 2.4/2.5 prueban el manejador ensamblado sin Kafka real para los demás consumidores y las ramas veneno/inesperada agotada: DLT sin confirmación, offset inmóvil, centinela pendiente, recuperación y presupuesto no reiniciado. El IT de Catálogo usa una inesperada agotada; el de ordering conserva su estímulo de veneno. Las copias adicionales de esta prueba en stock, detalle o ventas diarias se sustituyen por cobertura del manejador, sin eliminar garantías.
- IDs únicos y fechas de ventas diarias únicas por ejecución, puesto que los topics reutilizados retienen historia. Liberar fallos y restaurar configuración del DLT en `finally`; esperar el drenaje de grupos antes de la limpieza.
- Los tests usan `@DisplayName` con el nombre exacto del escenario, también cuando el test sustituto no es un IT. La distribución acordada es:

| Escenario | Test que lo verifica |
|---|---|
| Los cinco escenarios `"Fallo inesperado … va al DLT tras tres reintentos y continúa la partición"` y los de Mongo caído | IT de cada consumidor; se mantienen los cinco caminos reales. |
| `"Los grupos no comparten el presupuesto de un mismo registro"` | Solo `KafkaConsumerFailurePolicyTest`, sin IT; verificar presupuestos separados y las decisiones de recuperación por grupo con dobles de prueba. Las cabeceras reales siguen cubiertas por los IT individuales de inesperadas. |
| `"Cambiar de fallo inesperado de ventas no reinicia los reintentos"` | Test del manejador ensamblado, sin Kafka real. |
| `"Infraestructura intercalada en ventas conserva el presupuesto de inesperadas"` | Test del manejador ensamblado, sin Kafka real. |
| `"DLT de ventas indisponible conserva el evento y bloquea el avance"` | Único IT de DLT indisponible de Catálogo, en ventas. |
| `"Si el topic de fallos no acepta el mensaje, el offset no avanza y se reprocesa"` | Único IT de DLT indisponible de ordering, sobre resumen; los demás consumidores usan el test del manejador ensamblado. |
| `"DLT de stock indisponible conserva el evento y bloquea el avance"` y `"DLT de ventas diarias indisponible conserva la inesperada agotada"` | Tests de sus manejadores ensamblados, sin IT propios. |

Los cuatro deltas permanecen sin cambios: el nivel de prueba no forma parte del contrato de comportamiento. Se conservan todos los escenarios y sus nombres; trasladar su verificación no justifica borrarlos ni usar `REMOVED` + `ADDED`.

## Reglas de arquitectura

- Catálogo no depende del código de ordering ni de PostgreSQL; ordering no depende del código de catalog-service. Se conserva el contrato por eventos sin biblioteca compartida: ADR 0013 (shared kernel cerrado) y ADR 0014 (efectos por eventos y sin persistencia ajena).
- Dominio y aplicación no importan Kafka, Spring ni los clasificadores. Los listeners siguen en `adapters.in.messaging` y solo llaman a los puertos de aplicación.
- La política local no usa adaptadores de salida; configuración conecta componentes mediante los puntos actuales. En ordering, `KafkaTemplate` y publicación DLT siguen en `adapters.out.messaging`, no se trasladan a configuración.
- ArchUnit: `ArchitectureTest`, `ContextMapTest`, `OrderingKafkaArchitectureTest` y, en catalog-service, `CatalogKafkaArchitectureTest` y sus reglas de capas. No editar reglas, freezes ni baselines.
- No se añade, retira o mueve contenedor, componente C4 ni relación entre módulos; `docs/architecture/workspace.dsl` no necesita cambio. Si la implementación necesitara una relación nueva, detenerse para decisión humana.

## Risks / Trade-offs

- [Clasificación demasiado amplia] → Probar expresamente que duplicados, integridad y errores de consultas no entran en infraestructura por heredar de `DataAccessException`. La cadena causal completa conserva la prioridad acordada.
- [Pérdida de convergencia tras un bug] → El evento queda en el DLT y la vista puede quedar incompleta, incluso con escrituras parciales ya realizadas. No hay rollback distribuido ni reparación automática; corregir el bug y reprocesar operativamente aprovechando la idempotencia existente. Los tests «sin cambios» inyectan el fallo antes de escribir, no prometen atomicidad nueva.
- [Estado de reintento compartido o filtrado] → Pruebas de grupos, particiones, offsets y limpieza de ciclo de vida; estado acotado a registros pendientes.
- [Rebalanceo/reinicio] → El presupuesto no es durable; reaplicar puede ejecutar más de cuatro veces globalmente. No confundir esto con reiniciar el contador por cambiar la excepción dentro de una asignación.
- [ACK perdido del DLT] → Posibles duplicados, nunca avance sin confirmación; usar origen y grupo para investigar, sin prometer exactamente una entrega.
- [Deriva entre servicios] → Una tabla normativa en `docs/events.md` y el mismo inventario de casos comprobado en ambos módulos; revisión conjunta de cualquier cambio.
- [Tests actuales confundían integridad con caída] → Cambiar el estímulo por indisponibilidad tipada y añadir cobertura de integridad en la categoría inesperada, sin borrar las garantías anteriores.
- [Archivos protegidos] → La planificación no concede permiso de implementación. No editar ni abrir la ventana protegida automáticamente.

## Migration Plan

1. PERSONA revisa estos artefactos y modifica los manejadores protegidos o autoriza sus rutas exactas para esta tarea; revisa cualquier ajuste necesario del recoverer protegido. Los tres spies de proyección de ordering ya están añadidos a la base común; no repetir ese trabajo.
2. Implementar políticas locales y tests sin cambiar datos, contratos, grupos, offsets o configuración de topics. Incorporar la tabla en `docs/events.md` y registrar el cierre técnico del pendiente en `docs/lab-s24.md`; conservar las evidencias históricas.
3. Ejecutar unitarios, IT afectados y todos los IT de ordering e identity; ejecutar el pipeline de Catálogo, actualización del grafo y Verify rápido. No ejecutar suites de contenedores simultáneamente.
4. Desplegar cada servicio independientemente: un registro pendiente se vuelve a clasificar al procesarse. No reiniciar offsets ni recrear topics. Drenar/parar contenedores respetando los tiempos de envío y el backoff.
5. Rollback: volver a la versión previa sin migración; se recupera su política de reintento ilimitado. Los registros ya conservados en el DLT no vuelven automáticamente: cualquier replay es una operación humana separada.
