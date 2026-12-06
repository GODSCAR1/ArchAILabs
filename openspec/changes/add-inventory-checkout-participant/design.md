# Design

## Context

Motivación y alcance: `proposal.md`. Comportamiento verificable: `specs/inventory/spec.md`.

Referencias leídas: `docs/lab-s22-enunciado.md` (adaptación 1, V18/V19 y lección 2), ADR 0021 completo, `docs/events.md` completo y los esquemas/ejemplos v1 de ReserveStock, ReleaseStock, StockReserved, StockRejected y StockReleased. Los ADR 0013 y 0014 fijan la independencia de Inventario; el ADR 0021 autoriza la nueva integración por comandos.

Hallazgos del código:

- `ReserveStockService.reserve` ordena productos, comprueba primero desconocidos y después descuenta por línea. Puede devolver insuficiencia después de descontar una línea: hoy `InventoryFacade.reserve` revierte la transacción al recibir un resultado distinto de RESERVED. Invocarlo sin esa envoltura no garantiza todo o nada.
- `ReleaseStockService.release` recibe líneas y suma siempre; no es una compensación idempotente. Ambos servicios y sus firmas síncronas se conservan.
- `StockReservationRepository` **no almacena reservas**: bloquea y guarda un `StockBalance` para la reserva HTTP de un producto. No se renombra ni reutiliza para la nueva entidad.
- `StockRepositoryAdapter` implementa los dos puertos actuales. Sus cambios reales de saldo registran `StockLevelChanged` en `inventory_stock_outbox`, junto con el incremento de versión.
- V16 define ese outbox con clave `(product_id, stock_version)`. `InventoryStockKafkaRelay` lo publica por producto, espera ACK bajo bloqueo y excluye versiones inferiores pendientes.
- La política de errores de Pedidos vive en su adaptador de entrada y reconoce `OrderProjectionRejectedException`; importarla desde Inventario viola `ContextMapTest.inventory_depends_on_no_other_context`. Su recoverer también es de Pedidos y está protegido.
- `TableOwnershipTest` exige dueño para cada tabla; `SchemaIT` espera V17. `IntegrationTestInfrastructureIT` exige que la limpieza común enumere exactamente las tablas. La ventana protegida está cerrada.

## Goals / Non-Goals

**Goals:**

- Una transacción local de Inventario por recepción: entidad, saldos, eventos de saldo y respuesta durables; ningún envío al broker dentro del caso de uso.
- Separar identidad de la compra, resultado histórico y estado actual de la reserva.
- Incorporar el participante sin activar productores ni lógica del futuro orquestador.

**Non-Goals:**

- Reutilizar tipos del dominio de checkout de `ordering`, publicar cambios del pedido o consultar tablas de otro contexto.
- Convertir la vía síncrona a la nueva entidad, añadir estados de consumo o resolver hotspots de caducidad, cancelación o rotura tras el cobro.
- Generalizar el outbox de saldos o crear una librería compartida entre servicios.

## Decisions

### 1. Outbox de checkout separado, propiedad de Inventario

**Elegido por la persona:** `inventory_checkout_outbox`, además de `stock_reservation`, en V18. No se cambia el esquema ni la finalidad de `inventory_stock_outbox`.

El outbox actual necesita producto y versión; las respuestas necesitan saga y orden de recepción. Mezclarlos exigiría columnas opcionales, dos estrategias de clave y orden, enrutamiento por tipo y cambios en un relay que ya funciona. Un outbox específico permite probar y operar ambos canales independientemente. No usar `outbox_event`: pertenece a Pedidos (ADR 0014).

### 2. Identidad, estado y resultado histórico

**Elegido por la persona:** `reservationId = sagaId`, mismo UUID; estados ACTIVE, REJECTED y RELEASED. No se añade CONSUMED.

`StockReservation` será agregado final de dominio, constructor privado, fábricas de negocio y `restore` solo desde persistencia. Guarda `orderId` como dato de correlación, sin FK hacia tablas de Pedidos, líneas inmutables normalizadas por producto y resultado original de reserva. La marca anticipada inicialmente no tiene líneas conocidas; distinguir ese caso de una lista inválida vacía.

| Estado previo | Entrada compatible | Estado posterior | Efecto de saldo | Respuesta |
|---|---|---|---|---|
| No existe | ReserveStock, todos disponibles | ACTIVE | Descontar todas | StockReserved |
| No existe | ReserveStock, alguno desconocido | REJECTED | Ninguno | StockRejected / UNKNOWN_PRODUCT |
| No existe | ReserveStock, alguno insuficiente | REJECTED | Ninguno | StockRejected / INSUFFICIENT_STOCK |
| ACTIVE | ReserveStock repetido | ACTIVE | Ninguno | StockReserved |
| REJECTED | ReserveStock repetido | REJECTED | Ninguno | StockRejected con motivo original |
| ACTIVE | ReleaseStock | RELEASED | Devolver líneas guardadas una vez | StockReleased |
| REJECTED | ReleaseStock | RELEASED | Ninguno | StockReleased |
| No existe | ReleaseStock | RELEASED, cancelledBeforeCreation | Ninguno | StockReleased |
| RELEASED | ReleaseStock | RELEASED | Ninguno | StockReleased |
| RELEASED anticipada | Primer ReserveStock y repeticiones | RELEASED | Ninguno | StockRejected / RESERVATION_CANCELLED |
| RELEASED tras reserva exitosa | ReserveStock repetido | RELEASED | Ninguno | StockReserved histórico |
| RELEASED tras rechazo | ReserveStock repetido | RELEASED | Ninguno | StockRejected con motivo original |

El primer ReserveStock válido tras una marca anticipada fija sus líneas para detectar futuras contradicciones, sin retirar la marca ni tocar saldos. Mantener el resultado original después de liberar evita confundir el estado actual con el resultado de una acción anterior.

**Elegido por la persona:** un rechazo inicial no se reevalúa al reponer stock o dar de alta el producto. La compensación no tiene rechazo de negocio: una indisponibilidad o inconsistencia técnica revierte y se procesa por la política de errores, nunca inventa éxito ni insuficiencia.

### 3. Duplicados y comandos contradictorios

**Elegido por la persona:** cada recepción válida registra una respuesta nueva con nuevo `eventId`, incluso si repite el `eventId` del comando. El relay conserva la identidad de esa fila en sus reintentos. No se necesita una tabla inbox ni un identificador de comando único que impida responder.

La deduplicación de **efectos** se hace por reserva/saga. Comparar `orderId` y el mapa producto/cantidad, ignorando el orden de líneas y campos adicionales. Otro pedido o líneas distintas son veneno, sin respuesta de negocio ni modificación de la entidad. La frontera traduce el conflicto de dominio a un rechazo explícito del comando, reconocible por la política, sin capturar excepciones genéricas.

Alternativa descartada por la persona: deduplicar entregas por eventId y omitir la respuesta repetida. Otra descartada: contestar RESERVATION_CANCELLED tras una liberación normal; el contrato reserva ese motivo para `cancelledBeforeCreation`.

### 4. Puertos y transacción: validar el lote antes de escribir

Añadir casos de uso propios de checkout para reservar y liberar; no cambiar los existentes. Reciben comandos de aplicación y devuelven un resultado de aplicación, nunca el agregado al listener. Dominio y aplicación no conocen Kafka, JSON, JDBC ni transacciones.

Puertos de salida de negocio propuestos:

- `StockReservations`: cargar por saga y guardar `StockReservation`. Su adaptador serializa el acceso a una saga, incluso cuando la fila aún no existe.
- `CheckoutStock`: cargar saldos de todos los productos y guardar el lote cambiado. Implementarlo en el `StockRepositoryAdapter` existente para conservar un único dueño de saldos/versiones/publicación.
- `PublishStockReservationEvents`: registrar las respuestas producidas por el agregado. El adaptador de persistencia las convierte al sobre contractual y las inserta en el outbox nuevo.

Flujo por comando:

1. El decorador transaccional ensamblado en `inventory.infrastructure.config` abre `TransactionTemplate`.
2. Cargar/serializar la reserva por saga. Si existe, validar compatibilidad y aplicar la transición/repetición sin consultar saldos salvo que haya unidades que devolver.
3. Para una reserva nueva, cargar y bloquear **todos** los saldos existentes del lote por producto ordenado; comprobar desconocidos antes de insuficiencia. El dominio decide el resultado antes de cambiar ningún saldo.
4. Para éxito o liberación ACTIVE, calcular los balances resultantes en dominio y persistirlos por lote. Guardar la reserva y publicar `pullEvents()` mediante el único puerto, solo si contiene eventos.
5. Confirmar todo junto. El listener solo retorna con la transacción confirmada; el offset no se confirma antes de terminar el procesamiento.

No reutilizar ciegamente `ReserveStockService`: su rechazo necesita rollback y no se puede perder también la respuesta StockRejected. Tampoco compensar una reserva parcialmente escrita sumando unidades: produciría versiones y eventos ficticios.

La extensión de stock añade lectura bloqueada por colección y escritura en lote, sin cambiar métodos existentes. Usar consulta tipada estática, `@Lock(PESSIMISTIC_WRITE)` y hint de 2000 ms en cualquier `findForUpdate*` JPA; no quitar los bloqueos existentes. Guardar el lote y registrar sus eventos en batch, sin búsquedas/repositorios dentro de un bucle. Compartir el mapeo contractual de saldo existente, no crear otro productor de StockLevelChanged.

Para la primera creación concurrente, el adaptador de reservas adquiere un bloqueo asesor transaccional PostgreSQL derivado de sagaId antes de leer la fila, con espera acotada a 2 s; después puede bloquear la fila existente. Así no hacen falta estados provisionales ni una tabla extra. Una colisión del hash solo serializa dos sagas, no mezcla sus datos. Traducir timeouts a excepción admitida de infraestructura; no reclasificar DuplicateKeyException ni todas las DataAccessException como transitorias.

Orden de bloqueo: saga, productos ordenados. Liberar usa las líneas persistidas, no datos remotos. El agregado produce eventos sellados de resultado, también para repeticiones sin cambio de estado; solo él los crea. El servicio recoge `pullEvents()` y el mapper de salida usa switch exhaustivo sin default.

### 5. Modelo físico mínimo de V18

`V18__inventory_checkout_participant.sql` añade exclusivamente:

| Tabla | Campos y restricciones |
|---|---|
| `stock_reservation` | `saga_id UUID PRIMARY KEY`, `order_id UUID NOT NULL`, `state`, `lines JSONB` opcional solo mientras no se conocen líneas de una marca anticipada, `reserve_result` opcional mientras no hubo acción, `cancelled_before_creation BOOLEAN NOT NULL`; CHECK de estados, forma y combinaciones válidas |
| `inventory_checkout_outbox` | `id BIGINT GENERATED ... AS IDENTITY PRIMARY KEY`, `saga_id UUID NOT NULL`, `event_id UUID NOT NULL UNIQUE`, `occurred_at TIMESTAMPTZ NOT NULL`, `message JSONB NOT NULL`, `published_at TIMESTAMPTZ`; índice parcial `(saga_id, id)` para pendientes |

Son decisiones técnicas propuestas: líneas como snapshot JSONB evitan una tercera tabla y se validan tanto al entrar como al restaurar; no constituyen una colección creciente de historial. Usar mappers de persistencia dedicados, finales, sin estado, estáticos y con tests. No hay relación JPA ni FK hacia Pedidos o Catálogo.

El resultado persistido distingue RESERVED, INSUFFICIENT_STOCK, UNKNOWN_PRODUCT y RESERVATION_CANCELLED. Las restricciones permiten RELEASED sin acción anterior, pero no ACTIVE sin líneas y resultado RESERVED, ni REJECTED sin su motivo. Los estados RELEASED conservan resultado y líneas cuando existen. Un esquema nuevo y uno actualizado desde V17 deben aceptar los mismos estados válidos.

No se migra ni se infiere historial de reservas síncronas: no tienen sagaId y no pertenecen a esta entidad. V19 sigue libre.

### 6. Transporte y relay

Listener propio en `inventory.infrastructure.adapters.in.messaging`, mapper de entrada dedicado y container factory propio, grupo `inventory-checkout`, inicio `earliest`, sin auto-commit ni confianza en cabeceras de tipos Java. Validar el sobre v1 completo, tipo, versión numérica exacta, UUID, zona de fecha, clave, payload y unicidad de productos; admitir extensiones. JSON ilegible conserva sus bytes mediante el deserializador de errores. Un rechazo de stock es un resultado válido, nunca un error del consumidor.

`InventoryCheckoutKafkaRelay`, en `adapters.out.messaging`, sigue el patrón del relay existente:

- Pendiente = `published_at IS NULL`; `message` es obligatorio.
- Reclamar un lote acotado con `FOR UPDATE SKIP LOCKED`, excluyendo filas con otra respuesta anterior pendiente de la misma saga (`id` menor).
- Enviar a `ordering.checkout-replies` con clave sagaId, esperar ACK y marcar la fila en la misma transacción que mantiene el bloqueo. No borrar filas.
- Productor con `acks=all`, idempotencia, una petición en vuelo, serialización JSON sin cabeceras de tipo. `config` declara el ProducerFactory y el relay crea su KafkaTemplate; ningún caso de uso ni listener envía respuestas directamente.
- Clock inyectado para occurredAt de respuestas; generar eventId una vez al registrar cada fila. Un fallo después del ACK puede repetir el mensaje, no su efecto.

No hay orden global entre el canal de saldos y respuestas: ambos quedan durables en el mismo commit, pero sus relays son independientes.

Inventario declara comandos con seis particiones, `retention.ms=604800000`, `retention.bytes=-1`, `cleanup.policy=delete`, y su DLT con seis particiones sin compactación según `docs/events.md`. El topic compartido de respuestas solo se declara en `IntegrationTestBeans` para esta entrega; el futuro orquestador lo declarará en producción. No depender de autocreación de topics en tests.

### 7. Política de fallos adaptada localmente

**Elegido por la persona:** portar el patrón de `KafkaConsumerFailurePolicy`, `KafkaConsumerFailureHandling` y `OrderEventsDeadLetters` a los adaptadores de Inventario, con tipos locales y pruebas equivalentes. No importarlos, moverlos ni modificar los manejadores protegidos de ordering. No añadir módulo compartido ni dependencia.

Mantener **todo** el inventario de `docs/events.md`, no una versión simplificada:

- Recorrido de causas con conjunto por identidad, detección de ciclos y prioridad veneno > infraestructura > inesperada; no analizar mensajes ni suppressed.
- Los seis fatales comunes y el rechazo explícito de comandos de Inventario son veneno.
- Las siete familias admitidas de infraestructura se reconocen incluso envueltas. SQL genérico, errores de integridad, duplicados y consultas no se admiten en bloque.
- Infraestructura: 500/1000/2000/4000/8000/16000/30000 ms, luego 30000 sin límite.
- Inesperadas: tres reintentos adicionales de 100/200/400 ms, acumulados por grupo/topic/partición/offset, sin reiniciar por cambios de excepción ni consumir durante indisponibilidad.
- DLT confirmado, misma partición y cabeceras de origen; serialización dual bytes/mensaje. Si falla, no avanzar ni reiniciar presupuesto; esperar como infraestructura y volver a conservar.
- Liberar estado al completar, recuperar o perder asignación/hilo. Implementar la limpieza de rebalance/cierre explícitamente en el consumidor local; no asumir que el patrón observado ya cubre ese caso.

El envío al DLT es conservación técnica, no una respuesta de negocio; vive en el adaptador de salida, como en el patrón existente. Los fallos se registran sin cuerpos, líneas ni datos personales.

### 8. Reglas de arquitectura

| Dependencia/regla que se conserva | Comprobación |
|---|---|
| Inventario no importa ordering, catalog, pricing, identity ni exports; mensajes con DTO propios | `ContextMapTest.inventory_depends_on_no_other_context`, `ModuleBoundariesTest` (ADR 0013) |
| Nadie accede a persistencia de otro contexto ni hay puertos en memoria nuevos entre ellos | `ContextMapTest`, `TableOwnershipTest` (ADR 0014; integración Kafka autorizada por ADR 0021) |
| Dominio y aplicación sin frameworks/clientes HTTP; aplicación apunta a dominio | `ArchitectureTest`, `ModuleBoundariesTest` y regla de clientes HTTP |
| Puertos solo interfaces/records, aggregate factory/restore/eventos en su frontera | Reglas de puertos, agregados y eventos de `ArchitectureTest` |
| Listener conoce casos de uso, no puertos de salida ni agregados; adaptadores no se conocen entre sí | Reglas de capas/adaptadores de `ArchitectureTest`; wiring en config |
| Transacciones en config, bloqueo/hint en consultas de persistencia | `PersistenceRulesTest` |
| KafkaTemplate y publicación solo en salida de mensajería de Inventario | Verificación de dependencias de los adaptadores y revisión; no se afirma que la regla existente de Kafka de ordering cubra inventory |
| Tests de infraestructura extienden la base común, sin configuraciones por subclase | Reglas de integración y `IntegrationTestInfrastructureIT` |

Si aparece una nueva violación o una firma protegida incompatible, detener el apply y preguntar. No añadir compatibilidad artificial ni regenerar congelaciones.

### 9. Pruebas y permisos humanos

Antes de ampliar persistencia común, fijar caracterización de la API síncrona con comparaciones estrictas de los resultados completos y snapshots de saldos/versiones/eventos. No cambiar ni renombrar sus escenarios existentes. Los tests nuevos usan `should_<comportamiento>_when_<condición>` y `@DisplayName` idéntico al escenario.

Unitarios sin Spring: matriz del agregado, invariantes, restauración, comandos, ambos casos de uso, mappers, clasificación, presupuesto y limpieza de asignaciones. Tests reales con PostgreSQL/Kafka: ocho casos mínimos del encargo y los escenarios adicionales de atomicidad, persistencia, concurrencia, entrega y DLT. Los cuatro tests de compensación son independientes: normal, duplicada, antes de acción y acción tardía tras la compensación anticipada. Añadir además la secuencia reservada → liberada → reserva tardía con éxito histórico.

Los IT extienden `IntegrationTest`; no añaden imports, perfiles, mocks, propiedades ni contenedores. Clock fijo y Awaitility, sin sleeps. Inyectar fallos de persistencia con el patrón SQL reversible de `StockEventAtomicityIT`; usar spies comunes solo donde sea preciso y autorizado por la persona. No afirmar caídas reales cuando solo se inyectó una excepción traducida: nombrar la evidencia exacta.

**Prerrequisitos PERSONA, acordados antes de redactar este diseño:**

| Ruta protegida | Cambio mínimo que prepara la persona | Evidencia |
|---|---|---|
| `docs/domain/context-map.md` | Dueño inventory de ambas tablas, agregado y relación de comandos/respuestas Kafka; conservar vías síncronas durante transición | Revisión humana contra ADR 0013/0014/0021 y tabla de dependencias |
| `src/test/java/com/codeja/master_acdc/architecture/TableOwnershipTest.java` | Añadir ambas tablas a OWNER, sin excepciones ni cambiar aserciones | Sus dos tests |
| `src/test/java/com/codeja/master_acdc/SchemaIT.java` | Esperar V18 cuando se incorpore la migración, sin debilitar validación | `SchemaIT` |
| `src/test/java/com/codeja/master_acdc/IntegrationTest.java` | Limpiar ambas tablas, coordinar/drainar consumidor inventory-checkout antes de truncar y añadir spies comunes imprescindibles | `IntegrationTestInfrastructureIT`, IT de comandos y fallos |
| `src/test/java/com/codeja/master_acdc/IntegrationTestBeans.java` | Declarar ordering.checkout-replies solo en tests; soporte común de pruebas de fallos si hace falta | Tests de topología y DLT |

Estos cambios se coordinan con V18 en el mismo conjunto revisado: anticipar la lista de limpieza contra V17 o cambiar SchemaIT antes de migrar rompería guardianes. Se documentan como tareas PERSONA bloqueantes; esta propuesta no abre ventanas ni edita rutas protegidas. Un agente solo las tocaría tras una ventana humana de rutas exactas.

Actualizar en la implementación `docs/events.md` distinguiendo lo activo de lo futuro, las respuestas repetidas y el éxito histórico tras liberación; conservar la traducción de RESERVATION_CANCELLED y no presentar al orquestador como implementado. Actualizar glosario y package-info de los paquetes extendidos. Añadir a `workspace.dsl` solo relaciones y textos de este participante, citando los archivos nuevos como evidencia; conservar claves/vistas y relaciones síncronas vigentes. Regenerar diagramas por export, nunca editarlos a mano.

## Risks / Trade-offs

- [StockReserved histórico con estado RELEASED] → Decisión explícita de la persona: el futuro orquestador debe ignorar respuestas fuera de estado; el test tardío prueba que no se reactiva la reserva.
- [Más de una respuesta por reentrega] → Efectos idempotentes por saga y outbox ordenado; es el coste elegido para responder siempre. No añadir purgas ni deduplicación que cambien este contrato.
- [Dos canales observables sin orden cruzado] → La atomicidad durable no implica llegada simultánea a Kafka; ningún consumidor decide stock usando una respuesta o la disponibilidad de Catálogo.
- [Extender persistencia usada por reservas síncronas] → Métodos nuevos por lote, caracterización antes del cambio y toda regresión de Inventario; no modificar los servicios síncronos.
- [Procesamiento concurrente o rebalance] → Bloqueo transaccional de saga y productos, stock no negativo, respuesta solo con commit y tests de carreras. El presupuesto de inesperadas sigue limitado a la asignación activa, no es durable.
- [Retención de comandos de siete días] → No prometer replay ni reconstrucción de checkout; entidad y respuestas permanecen durables. Recuperación administrativa pertenece al orquestador.
- [Archivos protegidos pendientes] → Bloquear apply en tareas PERSONA; no esquivar guardianes ni usar configuración de test alternativa.

## Migration Plan

1. Revisar esta propuesta y completar/autorizar las tareas PERSONA para el conjunto de implementación. Mantener `handle-stock-shortage-after-payment` intacto.
2. Añadir V18 de forma aditiva, sin modificar migraciones publicadas ni tablas anteriores. Probar desde V17 y desde cero, restricciones e invariantes SQL. Reservar V19 al orquestador.
3. Desplegar consumidor, declaraciones de comandos/DLT y relay de Inventario sin productores de checkout. Las vías HTTP y síncronas siguen funcionando como antes.
4. El futuro orquestador declara `ordering.checkout-replies` en producción antes de generar comandos. En este change, solo la configuración común de test crea ese topic.
5. Ante rollback de aplicación, detener el participante y conservar tablas, marcas y pendientes. No borrar datos, no deshacer V18 con DROP ni habilitar productores hasta recuperar el consumidor.
6. Ejecutar los IT añadidos/modificados, regresión de Inventario y suites completas de ordering e identity en un único proceso secuencial, porque se amplían stock y fixtures comunes. Ejecutar Spotless, actualizar graphify tras código y terminar con Verify fast en verde; el full añade contratos/arquitectura completos cuando corresponda y la ventana debe estar cerrada.
