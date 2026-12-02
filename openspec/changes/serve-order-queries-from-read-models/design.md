# Design

## Context

Ver `proposal.md` para motivación. Evidencias inspeccionadas:

- `OrderSummaryQueryAdapter` hace una consulta Criteria con joins a clientes/líneas; desempata siempre por id ASC. `OrderListingCriteria` exige estado y lista blanca de sort.
- `GetOrderDetailService` llama a `GetOrderUseCase` (agregado desde JPA) y a `FindProductNames`. `OrderDetailResponse` solo expone id/status/lines/catalogAvailable; no expone versión, cliente ni historial.
- `OrderEventMapper` escribe `type`, `orderId`, `aggregateVersion`, `occurredAt`. Creación añade cliente, nombre, placedAt y líneas con productName nullable; transiciones usan fromStatus/toStatus.
- V12 conserva `outbox_event` con BIGSERIAL, versión, JSONB, occurred_at y created_at por defecto `now()`. No hay consumidores ni unicidad por pedido/versión. `orders` no conserva fecha de creación.
- La propiedad de las dos tablas nuevas y de las colecciones ya figura en `docs/domain/context-map.md` y `TableOwnershipTest`. No se introduce un contexto ni un puerto entre contextos.
- `IntegrationTest` tiene un único contexto compartido, PostgreSQL/Redis/WireMock y spy de `OrderSummaryQuery`; hay fixtures SQL directos y tests transaccionales que no sirven para esperar un consumidor externo a esa transacción.
- Las decisiones de este documento incorporan las respuestas del usuario: puertos de lectura en application, snapshot sin filtro de versión e importación en versión 1 de pedidos sin placed ni imported, incluidos los que ya tienen transiciones posteriores.

## Goals / Non-Goals

**Goals:** consultas desde vistas completas; actualización reintentable sin transacción distribuida; reconstrucción sin volver a cargar agregados ni consultar Catálogo; propiedad aplicada en la consulta; evidencia separada para SQL de Identidad.

**Non-Goals:** proyectar efectos de negocio, recuperar fechas/transiciones históricas no almacenadas, cambiar comandos o convertir el outbox de confirmaciones en este consumidor. Historial y versión son internos: conservar exactamente los cuerpos HTTP actuales.

## Decisions

### 1. Vistas diseñadas desde las consultas

Antes de escribir código, incorporar estas tablas a `docs/lab-s21.md` y al ADR 0018. Usar la base `ordering` en el Mongo de Compose, `spring-boot-starter-data-mongodb`, UUID en representación estándar y documentos package-private en `ordering.infrastructure.adapters.out.readmodel`.

| Vista | Colección | Clave | Consulta | Índice | Eventos |
|---|---|---|---|---|---|
| Resumen | `order_summaries` | `_id` = orderId | status obligatorio + snapshot completo + Own/customerId o Global; sin paginar; id por índice y demás campos ordenados en memoria | Global `{status:1,_id:1}` y Own `{customerId:1,status:1,_id:1}`, ambos parciales con snapshotComplete=true | placed, imported, payment-started, payment-abandoned, confirmed, cancelled, refunded |

| Vista | Colección | Clave | Consulta | Índice | Eventos |
|---|---|---|---|---|---|
| Detalle | `order_details` | `_id` = orderId | `_id`, customerId si Own; comprobar snapshot y versión mínima | `_id_` único; suficiente también para filtrar propietario en un único candidato | Los mismos siete tipos |

Todos los tipos usan el prefijo `order.` y sufijo `.v1` del outbox; imported es nuevo. Resumen: customerId, customerName nullable, lineCount, totalUnits, placedAt, status, version y snapshotComplete. Detalle: customerId, customerName, placedAt, lines[{productId, quantity, productName}], status, version, history[{status, at}] y snapshotComplete. `catalogAvailable` se deriva de que todas las líneas tengan nombre; imported siempre false. No significa que Catálogo esté disponible ahora. El payload actual no distingue lookup exitoso sin productos de lookup fallido: no se inventa esa distinción.

Crear únicamente dos índices de consulta de resúmenes, además del `_id_` obligatorio: `{status:1,_id:1}` para Global y `{customerId:1,status:1,_id:1}` para Own. Ambos son parciales con `snapshotComplete=true` y se crean explícitamente también para el destino configurado v2. La consulta incluye ese predicado y filtra por estado y alcance antes de recuperar los documentos. id ASC/DESC usa recorrido directo/inverso; customerName, lineCount y totalUnits se ordenan en memoria sobre la lista completa filtrada, con id ASC como desempate. No crear índices adicionales por sort ni persistir un indicador auxiliar de nombre ausente.

La caracterización manda: conservar nulos, direcciones y desempates esperados sin cambiar las aserciones para acomodar el adaptador. Elegir collation de Mongo y comparación de nombres en memoria coherentes con los casos del contrato. Si la caracterización pasa, documentar en ADR 0018 las diferencias de collation en casos no cubiertos y continuar; no exigir equivalencia universal con PostgreSQL ni convertir esas diferencias en un punto de parada. La ordenación en memoria debe probarse por separado: la collation de Mongo no ordena automáticamente una lista Java.

`OrderReadModelIndexesIT` verificará con explain que la consulta de cada alcance usa su índice, tanto en la colección original como en v2, con datos representativos. No afirmar uso por mera existencia del índice. La tabla de vistas y ADR 0018 reflejarán expresamente el filtro indexado y la ordenación en memoria.

Alternativas descartadas: colección única genérica (acopla reconstrucciones), consulta SQL de respaldo (viola la separación), índices por cada ordenación (coste innecesario para listas completas sin paginar).

### 2. Proyectores idempotentes y versiones

`OrderSummaryProjector` y `OrderDetailProjector` usan MongoTemplate; no reciben agregado ni eventos de dominio. Reciben records de payload validados, definidos en `application.port`, a través de sendos contratos de proyección del mismo paquete. El mapper de deserialización vive junto al runner en infraestructura; los documentos y mappers Mongo permanecen package-private.

Cada evento se aplica en pasos reintentables:

1. Asegurar un esqueleto por `_id` con `$setOnInsert` (version 0, snapshotComplete false). Un upsert concurrente sobre el mismo `_id` puede dar DuplicateKeyException; continuar con las operaciones pendientes sobre ese id.
2. Para placed/imported, completar atómicamente el snapshot inmutable mediante `$set` y condición de snapshot ausente, **sin comparar la versión del estado**. Fijar líneas, cliente, nombres, placedAt, métricas y snapshotComplete juntos. No `$inc`, `$push`, reemplazo de documento ni `save`. Un snapshot repetido no lo modifica.
3. En detalle, añadir `{status, at}` mediante `$addToSet` aunque el evento sea antiguo. `at` es siempre `occurredAt` del payload, nunca el reloj del proyector. El historial es un conjunto lógico; comparar por estado/fecha al reconstruir, sin asumir orden de llegada como orden cronológico.
4. Actualizar status/version juntos mediante `$set`, con `_id` y `version < aggregateVersion` en **cada actualización del estado**. Un upsert condicionado que choca con `_id_` representa estado ya aplicado o superado; no es fallo de proyección. No se omiten por ello los pasos de snapshot/historial.

Aplicar estado al final evita publicar una versión nueva antes de completar el trabajo del evento. Para placed se proyecta PENDING; imported trae su estado; las transiciones usan toStatus. No recalcular reglas de negocio en runners. Un fallo entre pasos mantiene el checkpoint anterior; la repetición termina los pasos que faltan.

Casos obligatorios en ambos proyectores: duplicado exacto; v3 antes de v2; **Confirmed v3 antes de OrderPlaced v1 deja documento completo PAID/version 3**. Los esqueletos incompletos no aparecen en listados ni como detalle HTTP 200.

La excepción sin filtro de versión se limita al snapshot y al conjunto histórico, según decisión humana. No se elimina la protección de estado para resolver el caso de creación tardía. Alternativa descartada: un único upsert con versión global, porque descartaría el snapshot antiguo.

### 3. V13: progreso, fallos e importación

Nueva migración `src/main/resources/db/migration/V13__order_read_models.sql`; no modificar V12:

- `projection_checkpoint(projection_name PK, last_event_id BIGINT NOT NULL)` con filas `order-summaries` y `order-details`, inicialmente 0.
- `projection_failure(event_id, projection_name, error, failed_at)` con PK compuesta por evento y proyección. Un fallo repetido no crea filas duplicadas.
- Índice por `outbox_event.aggregate_id` para buscar snapshots y el evento v2; la PK existente soporta el recorrido por id.
- INSERT SELECT de un `order.imported.v1` por pedido sin `order.placed.v1` ni `order.imported.v1`, mediante NOT EXISTS por aggregate_id y esos tipos. Las transiciones existentes no excluyen la importación. Lectura de `orders`, `order_lines` y LEFT JOIN a `customers`, todos de ordering. JSONB construido con funciones SQL, líneas agregadas determinísticamente por product_id; evitar duplicar líneas por joins. Respetar incluso pedidos sin líneas de fixtures legados, con array vacío.

Payload imported: type, orderId, aggregateVersion=1 (también aggregate_version del envelope), occurredAt, status, customerId, customerName nullable, placedAt y lines con productName null. Todo pedido anterior a V12 estaba en versión 1 al aplicarla. Si existe evento con aggregate_version=2, status se toma de su fromStatus; si el pedido no tiene eventos, se usa su estado actual. No tomar la versión actual de orders ni su estado final para reconstruir el estado inicial de un pedido que ya transitó. No se emite un evento de dominio ni se publica al relay de stock. No actualizar orders, stock ni versiones.

**Fecha histórica:** no existe placedAt persistido en orders. Para imported, `occurredAt` es el instante de importación y `placedAt` queda null (fecha de creación desconocida), documentado como tal; no presentar la importación como fecha original del pedido. El historial añade el estado inicial recuperado con la fecha de importación, que puede ser posterior a las transiciones ya registradas: no representa su cronología histórica original. El estado vigente lo decide la versión, no la fecha. El proyector conserva esas fechas y nulos sin usar Instant.now().

Añadir invariantes SQL en `src/main/resources/db/checks/` para importación completa, versión 1 y coherencia de envelope/payload, y ausencia de duplicados imported. El test de migración usa una base aislada en el PostgreSQL compartido: migrar hasta V11, insertar pedidos en varios estados y líneas, subir a V12 y cancelar uno de esos pedidos, guardando CANCELLED/version 2 y su evento v2 con fromStatus=PENDING. Añadir también pedidos con placed o imported para verificar su exclusión, migrar V13 y comprobar estado inicial, cliente ausente, líneas y ausencia de duplicados. Segunda ejecución de Flyway no agrega eventos.

El pedido antiguo cancelado recibe imported/version 1 con status PENDING. Al reproducir, su cancelación v2 gana aunque se consuma antes que imported: ambas vistas quedan completas en CANCELLED/version 2. Se elimina el preflight bloqueante para pedidos parcialmente eventados; la importación cubre precisamente ese caso.

### 4. Consumo programado y transacciones

`OrderSummaryProjectionRunner` y `OrderDetailProjectionRunner` viven en `infrastructure/adapters/in/projection`, con `@Scheduled`. Ambos delegan la ejecución transaccional a un contrato de lote configurado mediante una clase con nombre en `infrastructure/config`, con TransactionTemplate; no abrir transacciones desde domain/application ni inyectar config en un adaptador. El código JDBC de progreso/lectura queda en el adaptador de proyección. Config conecta runner, procesamiento y proyectores por interfaces de application.port, no imports entre adaptadores.

Una ejecución reclama exclusivamente su fila con `FOR UPDATE SKIP LOCKED`. Sin fila reclamada retorna. Lee por id ASC un lote acotado de `outbox_event` con `id > last_event_id` y `created_at < now() - interval '2 seconds'`. Para no saltar eventos visibles demasiado recientes, no avanzar más allá del primer id visible aún no elegible. El runner despacha por event_type al método correspondiente del proyector; no calcula estado, nombres ni métricas.

Deserialización/validación inválida (incluido tipo no soportado): registrar fallo saneado, sin payload ni PII, y avanzar por ese evento en la misma transacción PostgreSQL. `failed_at` usa Clock inyectado; no se confunde con la fecha del historial. Error de Mongo o de almacenamiento del fallo: rollback del progreso, reintento posterior; nunca clasificar una indisponibilidad como payload corrupto.

Mongo no participa en la transacción PostgreSQL. Se mantiene el lock del checkpoint hasta confirmar el lote; si Mongo escribió y PostgreSQL falla, se repite sin daño. Los comandos no bloquean ese checkpoint y no esperan a Mongo.

Configuración propuesta:

- `shop.projections.enabled` (true en ejecución normal): se comprueba al iniciar cada pasada; false no reclama ni avanza. La reconfiguración de producción puede requerir reinicio; no añadir API administrativa. En tests, usar el control compartido de configuración y esperar a que termine la pasada activa antes de limpiar.
- `shop.projections.poll-delay=1s`, lote inicial 100, timeout Mongo acotado.
- `shop.projections.summaries.name=order-summaries`, `.collection=order_summaries`; equivalentes `.details.name=order-details`, `.collection=order_details`.
- Destinos solo desde configuración confiable, nunca desde una petición. Una nueva instancia de reconstrucción usa nombre y colección propios y checkpoint creado a 0.

**Límite del algoritmo pedido:** BIGSERIAL ordena asignación, no commits; `created_at=now()` data el inicio de transacción. Un escritor retenido más de dos segundos puede confirmar un id inferior al checkpoint ya avanzado. Ni SKIP LOCKED ni la espera de dos segundos lo resuelven. Esta propuesta conserva el algoritmo solicitado y documenta el riesgo: objetivo del laboratorio con transacciones cortas, no garantía de consumo sin pérdidas bajo commits arbitrariamente tardíos. El test de reconstrucción reproduce todo lo ya confirmado; para exigir garantía general haría falta otra decisión (CDC/orden de commit o seguimiento de huecos). No atribuir esa garantía al test de desorden por versión.

### 5. Consultas, autorización y compatibilidad

Mover `OrderSummaryQuery` a `application.port`; añadir `OrderDetailsQuery` ahí. `MongoOrderSummaries` y `MongoOrderDetails` implementan esos puertos. Los servicios de consulta usan resultados de aplicación y los cuatro tipos de valor permitidos. No cargar `Order`, ni siquiera para traducir el resultado.

Separar `OrderController` en `OrderQueryController` y `OrderCommandController`; conservar URLs y los controladores separados de confirmación/reembolso. El controlador de consulta solo conoce los casos de uso de lectura. Mantener decoradores no-final con @PreAuthorize y resolución del alcance desde `CurrentOrderActor`, antes del acceso a Mongo.

Sustituir la cadena GetOrderService/GetOrderDetailService que lee agregado y añade nombres remotos por lectura de la vista. Revisar sus callers (`MethodAuthorizationIT`, `CatalogProductNamesAdapterIT`, config y tests unitarios); conservar casos de uso que tengan consumidores reales, pero todos deben usar vistas. Los mappers de lectura emplean records de línea de aplicación, no OrderLine como escapatoria a la lista blanca.

Eliminar `OrderSummaryQueryAdapter`, `OrderSummaryRow`, `OrderSummaryPersistenceMapper` y tests específicos reemplazados por tests equivalentes Mongo. El guardián de conteo conserva ruta y aserciones de comportamiento; cambia a puerto y presupuesto cero SQL de pedidos. Antes de quitar métodos de `OrderJpaRepository` revisar todos los callers: `findOne`/`findByIdAndCustomerId` pueden seguir sirviendo comandos; no borrarlos solo por contener «find». `FindProductNames` y `CatalogProductNamesAdapter` siguen siendo necesarios en PrepareOrderService para capturar nombres al crear.

`minVersion`: entero positivo hasta Integer.MAX_VALUE (versión actual del agregado). Validación HTTP 400 con type `.../invalid-order-min-version`; no alterar 401/403 ni sus cabeceras. La barrera compara versión, no espera bloqueando el hilo ni relee PostgreSQL. 503 `.../order-projection-pending`, `Retry-After: 1`; sin fallback antiguo. No añadir version/history al JSON; el cliente obtiene la versión del ETag del comando.

Matriz de detalle:

| Caso tras autorizar | Sin minVersion | Con minVersion válido |
|---|---|---|
| Vista completa visible y suficientemente reciente | 200 | 200 |
| Vista visible anterior a N | 200 | 503 pendiente |
| Vista ausente o sin snapshot | 404 | 503 pendiente |
| UUID inválido / scope None | 404 | 404 |
| Propietario conocido ajeno, sin read-any | 404 | 404 |

Para distinguir propietario conocido ajeno de ausencia tras una consulta Own vacía, admitir una segunda consulta Mongo **solo de metadatos de propiedad**, sin devolver datos del pedido. La consulta que recupera el detalle siempre lleva customerId; la segunda solo decide 404 frente a espera. Para documento aún inexistente no se puede conocer propietario: responder 503 indistinguible para cualquier UUID válido con scope Own/Global. Añadir estos casos a la matriz bajo revisión humana. Los rechazos no modifican pedido ni stock.

Las specs vigentes de nombres actuales se eliminan expresamente y se sustituyen por snapshots. La caracterización conserva JSON exacto: preparar los nombres antes de crear/proyectar en vez de cambiar expectativas. Los tests específicos de nombres actuales sí cambian por la semántica aprobada. Listado conserva sort, métricas y nulls; `customerName` deja de refrescarse al renombrar customers.

### 6. Reglas de arquitectura

Decisión aprobada: no mover los tipos de valor ni permitir todo domain. Añadir reglas estrictas en `OrderingReadModelArchitectureTest`:

- readmodel solo puede usar de domain.model `OrderStatus`, `OrderReadScope` (incluidos sus tipos anidados), `OrderListingCriteria`, `OrderSummary`; nunca `Order`, domain.port, domain.event ni clientes HTTP.
- application nunca depende de readmodel ni de frameworks.
- OrderQueryController nunca depende de puertos de comando ni del agregado.
- DTOs/documentos/mappers readmodel son package-private; solo implementaciones instanciadas por config son públicas.
- Runners y proyectores se conectan por contratos application.port, conservando `adapters_do_not_know_each_other`; no relajar la regla para llamar directamente a un proyector concreto.

Conservar las reglas entre módulos de los ADR 0013 y 0014: Mongo y tablas de proyección son exclusivos de ordering; ningún otro contexto las consulta; identidad se resuelve por `ordering.api.CurrentOrderActor`, inventario por su API existente y precios por el shared kernel permitido. El nuevo flujo no añade dependencias entre contextos. Actualizar solo la descripción de la relación con Catálogo en el mapa: precios al confirmar y nombres al crear, no nombres al leer.

ADR 0018 documentará la excepción local de puertos de lectura en application.port respecto a la ubicación general del ADR 0012; los puertos de comandos no se trasladan. Añadir las reglas de proyectores a AGENTS.md. Actualizar workspace.dsl con relación ordering→Mongo y fuentes concretas de clases nuevas, sin cambiar claves/reordenar vistas; regenerar diagramas mediante export.

### 7. Pruebas y medida

Orden de trabajo: caracterización actual verde; infraestructura común; **tests de proyectores contra MongoDB real antes de los proyectores**; runners; consultas. Todos los IT heredan IntegrationTest, sin configuración propia. Añadir MongoDBContainer común siguiendo catalog-service; limpieza coordinada de Mongo, outbox, fallos y checkpoints, reinsertando checkpoints a 0 y pausando runners durante el reset.

Los fixtures SQL existentes no crean historia: generar eventos explícitos realistas en los fixtures de lectura o usar comandos. Quitar transacciones de test que impidan al runner ver sus inserts; confirmar preparación y usar Awaitility, sin sleeps ni aserciones laxas. Añadir pruebas de duplicado, desorden, snapshot tardío, abandono, fallo corrupto, fallo Mongo/progreso, concurrencia SKIP LOCKED, pausa de cinco comandos y las dos reconstrucciones. Usar Clock fijo en eventos y mantener real la frontera Mongo.

Medición después de esperar convergencia y calentar, antes de capturar: `OrderApiBaselineIT` exige cero SQL de orders/order_lines/customers por GET, cero entidades y cero HTTP de Catálogo. `user_account` sigue aportando una consulta de seguridad cuando corresponde. Capturar tanto JDBC como Hibernate y solo el hilo de petición, separando el SQL del runner. `OrderAuthorizationQueryCountIT` conserva 120 filas y propiedad, ahora presupuesto de datos 0 y seguridad 1; denegados conservan cero consultas. Profiling con 7/500 pedidos registra tiempo y comandos Mongo; un listado sin paginar puede necesitar getMore al crecer, no confundir viajes de cursor con N+1 por pedido.

PIT: ejecución separada `pit-order-projections`, solo los dos proyectores y tests que ejercitan Mongo real, sin Spring adicional ni otro contenedor por mutante. Una JVM de mutación a la vez para respetar el bloqueo común. Incluir mutador capaz de eliminar la adición del criterio de versión (p. ej. NON_VOID_METHOD_CALLS sobre `Query.addCriteria`, cuyo resultado no se usa), comprobar en el informe XML el mutante concreto y su estado KILLED por el caso v3→v2. Si PIT no genera esa mutación, el gate falla: no presentar ausencia del mutante como éxito. Añadir verificación del informe mediante `scripts/check-order-projection-mutations.py`; `--full` ejecuta esa ejecución y su gate, además de todos los IT (Failsafe ya incluye *IT). No tocar el umbral STRONGER 93% de pricing.

## Protected paths for apply

Lista exacta para la ventana humana; no autoriza modificaciones durante propose. Todas las rutas son relativas a la raíz. Las rutas nuevas también deben figurar cuando están bajo una zona protegida.

| Ruta exacta | Cambio mínimo previsto |
|---|---|
| `pom.xml` | Starter Mongo, Testcontainers Mongo y ejecución PIT separada; sin bajar gates existentes |
| `src/main/resources/application.properties` | Mongo ordering y propiedades de proyección |
| `src/test/resources/application-test.properties` | Configuración común de proyecciones/pruebas |
| `src/test/java/com/codeja/master_acdc/TestcontainersConfiguration.java` | Mongo compartido y propiedades de conexión |
| `src/test/java/com/codeja/master_acdc/IntegrationTest.java` | Spy del puerto movido, limpieza Mongo/outbox/checkpoints, coordinación de runners |
| `src/test/java/com/codeja/master_acdc/IntegrationTestBeans.java` | Soporte común de medida/control de proyecciones, solo si no basta producción |
| `src/test/java/com/codeja/master_acdc/IntegrationTestInfrastructureIT.java` | Verificar limpieza de los nuevos almacenes y checkpoints |
| `src/test/java/com/codeja/master_acdc/SchemaIT.java` | Versión final 13 conservando validación completa |
| `src/test/java/com/codeja/master_acdc/ordering/OrderApiCharacterizationIT.java` | Fixtures con eventos y Awaitility, mismo JSON estricto |
| `src/test/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/persistence/OrderSummaryQueryAdapterQueryCountIT.java` | Conservar guardián/ruta, consultar puerto y exigir cero SQL de pedidos |
| `src/test/java/com/codeja/master_acdc/identity/SecurityMatrixIT.java` | Casos de minVersion y espera de vistas, conservando todos los roles y rechazos |
| `src/test/java/com/codeja/master_acdc/identity/SecurityMatrixSupport.java` | Fixtures con snapshots y espera común |
| `src/test/java/com/codeja/master_acdc/architecture/OrderingReadModelArchitectureTest.java` | Nuevo guardián CQRS con la lista blanca acordada |
| `docs/adr/0018-cqrs-en-ordering.md` | Nuevo ADR: consistencia, snapshots/importación, tabla de vistas y reconstrucción |
| `docs/domain/context-map.md` | Corregir únicamente descripción de nombres al crear frente a nombres al consultar |
| `verify-quality.sh` | PIT de proyectores y gate del mutante en --full; conservar todas las capas |
| `scripts/check-order-projection-mutations.py` | Nuevo comprobador del mutante de versión y su test autocontenido |

No se prevé editar reglas generales existentes ni baselines ArchUnit: las dependencias nuevas cumplen las reglas actuales. Si durante apply una firma protegida adicional necesita cambiar, detenerse y ampliar la ventana con permiso; no crear sobrecargas de compatibilidad.

Otros archivos previstos (no requieren ampliar zonas protegidas según las reglas actuales): `compose.yaml`, `AGENTS.md`, `docs/lab-s21.md`, `docs/architecture/workspace.dsl`, README de arquitectura/índice de ADR si procede, migración V13 y checks nuevos, código y tests de ordering mencionados. `api/openapi.yaml` se actualiza **solo copiando el generado** por OpenApiExportIT. La persona edita `.acdc/protected-window.txt` y la cierra antes de --full.

## Risks / Trade-offs

- [Consistencia eventual] → Objetivo de puesta al día en operación sana: 2 s de elegibilidad + intervalo 1 s + procesamiento; objetivo operativo 5 s en carga del lab, no SLA durante caída. Listado y detalle pueden ir a versiones distintas. minVersion protege solo detalle.
- [Commit tardío detrás del checkpoint] → Limitación explícita del algoritmo prescrito en §4; medir transacciones y conservar historial para reconstrucción. No prometer ausencia universal de pérdida.
- [Snapshot importado posterior a transiciones existentes] → Recuperar estado inicial desde fromStatus de v2 y fijar versión 1; probar cancelación v2 antes de imported sin regresión.
- [503 de ausencia frente a privacidad] → No exponer metadatos; 404 para propietario conocido ajeno, None e id inválido. Ausencia total con N es espera indistinguible.
- [Dos bases sin atomicidad conjunta] → Checkpoint posterior a escrituras, idempotencia por campo y prueba de caída entre Mongo/commit.
- [Historial embebido creciente] → El límite de documento Mongo sigue existiendo; no truncar silenciosamente. Esta propuesta cumple el historial pedido; si se alcanza el límite, detener progreso y registrar fallo operativo, no perderlo como payload corrupto. Escalar a colección histórica separada requiere otra decisión.
- [Ordenación en memoria de listados completos] → Dos índices parciales acotan el conjunto por estado/alcance; ordenar los demás campos cuesta O(n log n) y memoria O(n). Medir con explain el filtro y con profiling la lista completa; mantener la caracterización y documentar diferencias de collation fuera del contrato.
- [Cambio semántico no visible para oasdiff] → Revisar manualmente snapshots/catalogAvailable/consistencia, reflejados en el delta y ADR, aunque el esquema JSON sea compatible.

## Migration Plan

1. Revisión humana de propuesta/specs/design y apertura de ventana exacta. Registrar tablas en lab y ADR antes del código.
2. Implementar y verificar con V13 expansiva, sin tocar migraciones publicadas. Añadir Mongo al servicio y dependencia saludable en Compose (`SPRING_MONGODB_URI=mongodb://mongo:27017/ordering?replicaSet=rs0`).
3. Corte coordinado: detener comandos durante importación y despliegue; importar los pedidos sin placed ni imported, incluidos los que tienen transiciones posteriores a V12.
4. Migrar V13, crear índices, proyectar desde 0. Comparar número y contenido de documentos completos con los snapshots; revisar fallos y esperar checkpoints al último evento elegible antes de habilitar lecturas y reabrir comandos.
5. **Paso 8 del lab — origen de eventos antiguos:** los snapshots iniciales ausentes salen de los imported versión 1 insertados por V13; las transiciones posteriores ya almacenadas ganan por versión. Reconstrucciones posteriores leen esos mismos eventos, no las tablas de pedidos ni Catálogo. Mantener outbox íntegro.
6. **Reconstrucción v2:** iniciar consumidor summaries con name `order-summaries-v2`, collection `order_summaries_v2` y checkpoint 0; crear mismos índices. Mantener original activa. Para comparación reproducible, pausar comandos y alcanzar el mismo último id en ambas; comparar documentos ordenados por `_id`. Cambiar destino de lectura mediante configuración tras verificar, sin renombrar ni borrar original; reabrir comandos.
7. **Reconstrucción por reinicio:** parar y drenar detail, guardar contenido lógico/checkpoint, vaciar exclusivamente `order_details`, poner su last_event_id=0, reactivar y alcanzar el mismo horizonte; comparar documentos e historial como conjuntos. Durante reconstrucción los GET mantienen 404/503 según el contrato, sin fallback.
8. Rollback operativo: parar proyecciones, conservar V13 y outbox, volver al binario anterior si es necesario y comunicar reversión de semántica de lectura. No borrar imported ni columnas/tablas. Volver a vistas exige reproducir historia y repetir validación.
9. Ejecutar IT afectados, contrato generado, checks arquitectónicos y Verify --fast. La persona revisa diffs protegidos, cierra ventana y se ejecuta --full con PIT y reconstrucciones. No sincronizar ni archivar specs desde el agente.
