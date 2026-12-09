# Design

## Context

Motivación y alcance: [proposal.md](proposal.md). Decisiones humanas: Pagos real como proceso hijo para cinco caminos y cien compras; reinicio solo por referencia al drill 6a; reserva real con respuesta retenida; cobro silencioso de 40.00. Este documento diseña tests y el único prerrequisito PERSONA de empaquetado, no cambios de producción.

Puntos comprobados en el repositorio:

- `CheckoutHttpSupport` proporciona HTTP, actor real y precios por WireMock; su `accepted()` presupone stock 10 después del POST. No sirve sin adaptación para un lote que consume stock: reutilizar el patrón HTTP y la comparación estricta, no esa aserción fija.
- `CheckoutSupport.settleCheckout()` publica ambos outboxes y no conoce Pagos real. No usarlo durante la retención de Inventario.
- `CheckoutTimeoutSupport` expone `spiedClock`, lectura del deadline y `CheckoutTimeoutJob`; el perfil común ya retrasa el scheduler y los relays de raíz una hora.
- `PaymentCheckoutITSupport.net()` mide `payments.fake_gateway_operation`. `PaymentCheckoutSilentIT` demuestra CAPTURE sin respuesta por 40.00 y REFUND posterior; `PaymentCheckoutCaptureIT` cubre el rechazo por 20.00.
- `PaymentCheckoutListener` fija `payments-checkout` y `earliest`; no basta cambiar `spring.kafka.consumer.group-id`. Los comandos históricos de los IT con Pagos simulado deben quedar fuera de la nueva sesión.
- `PaymentCheckoutRestartIT` ya ejecuta Pagos con `ProcessBuilder`, el Java de `java.home`, conexiones mapeadas, puerto libre y log en target. Reutilizar ese patrón, no su configuración de Spring ni su clase de otro servicio.
- Los beans existentes de PostgreSQL, Kafka y WireMock proporcionan las conexiones que necesita un proceso en el mismo host. No hacen falta red Docker, listener adicional, imagen JRE ni nuevos beans.
- `verify-quality.sh --full` ejecuta los IT de raíz antes de empaquetar los servicios. CI lo invoca y heredará el empaquetado previo sin modificar `.github`.
- `VolumeDiscount` aplica el 10 % desde diez unidades. Una unidad por compra evita ese umbral sin cambiar precios ni reglas.

## Goals / Non-Goals

**Goals:**

- Medir movimientos generados por el JAR actual de Pagos, sin otro contexto de Spring dentro de la JVM de Failsafe.
- Mantener inalterados los IT antiguos que fabrican respuestas Kafka, la política de consumo productiva y la infraestructura compartida de cada worktree.
- Dejar pruebas deterministas de entradas, esperas asíncronas acotadas y evidencia monetaria independiente del resultado esperado.

**Non-Goals:**

- No levantar Catálogo ni Gateway reales: su frontera HTTP se simula como en los IT existentes. La evidencia lo dirá; no es un stack completo ni dinero bancario.
- No cambiar el reloj del proceso de Pagos, sus migraciones, su grupo de producción ni añadir un endpoint de control.
- No manifiestos, hashes, Python, `psql`, nombres aleatorios de BD/rol, imágenes, subidas nuevas de evidencia a CI o cambios de infraestructura común.
- No modificar C4: se ejecutan relaciones ya existentes en un entorno de pruebas, sin contenedores o dependencias nuevos de producción.

## Decisions

### 1. Artefacto limpio antes de los IT, no un build dentro del test

PERSONA añadirá en la rama `--full` de Verify, inmediatamente antes del Maven de raíz con IT, un empaquetado **incondicional y limpio** de Pagos desde su directorio:

```bash
bash ./mvnw -B clean package -DskipTests
```

Es una preparación del artefacto: no reemplaza ni omite la posterior suite completa de Pagos. Un error aborta antes de los IT de raíz. `--fast` no requiere ni construye el JAR para su `SchemaIT`. CI hereda exactamente este orden llamando al mismo `--full`; no necesita un segundo empaquetado ni descargar un artefacto de otro job. Para IT focalizados, empaquetado y ejecución se harán en una sola llamada `remote-run`, bajo su mismo candado.

Una guarda pequeña dentro del soporte de test comprueba, **antes de arrancar el proceso**, que existen y son legibles tanto el JAR ejecutable `payments-service-0.0.1-SNAPSHOT.jar` como su `.jar.original`, que ambos resuelven a una ruta real dentro de `payments-service/target`, y que el mtime del `.jar.original` no es anterior al archivo regular más reciente de `payments-service/src/main/` ni a `payments-service/pom.xml`. Motivo comprobado en la implementación: el repackage de Spring Boot fija el mtime del JAR ejecutable en `1980-02-01` para builds reproducibles, así que la frescura solo se puede medir en el `.original` que escribe el empaquetado. Un error de lectura también falla: no tratarlo como «ningún input». Diagnóstico explícito «payments-service JAR ausente/obsoleto; empaqueta el estado actual antes de los IT», con ruta y comando. No skip, fallback, selección de otro JAR ni build desde el test.

No existe `PaymentsArtifact` separado ni manifiesto/hash. `CheckoutPaymentsParticipantTest` prueba la guarda con archivos temporales: ausencia del JAR o del `.jar.original`, fuente/recurso/POM posterior al `.original` y JAR vigente con el ejecutable en fecha reproducible y el `.original` reciente. El build limpio en cada ejecución remota es la garantía principal; mtime es una comprobación adicional que no promete detectar borrados o contenido con timestamps conservados. Detalle del único cambio protegido en [person/build-and-ci.md](person/build-and-ci.md).

### 2. Proceso hijo, conexiones existentes y cierre obligatorio

`CheckoutPaymentsParticipant` será un helper normal de test, no un bean de Spring. Las nuevas clases reciben por inyección los beans existentes (`PostgreSQLContainer`, `KafkaContainer` y WireMock cualificado) y crean el helper pasándole sus valores públicos: host/puertos, JDBC, credenciales de test, bootstrap y URL HTTP de WireMock. No se requiere modificar `IntegrationTestBeans`, `TestcontainersConfiguration`, propiedades, perfiles o imports.

Abrir la sesión después de la limpieza común. Solo las pruebas nuevas arrancan Pagos: un proceso para las cinco filas y otro para las cien compras, no uno por compra. El bloqueo de worktree y `integration-stores` mantienen las sesiones en serie.

El lanzamiento tiene una **lista fija de tres argumentos**, sin shell:

- Ejecutable `java` del JDK de `System.getProperty("java.home")`, resuelto a ruta absoluta y comprobado como ejecutable.
- Literal `-jar`.
- Ruta absoluta del archivo exacto `payments-service/target/payments-service-0.0.1-SNAPSHOT.jar`.

Resolver y normalizar la base `payments-service/target` desde la raíz conocida del repo; resolver las rutas reales de directorios y JAR y exigir que permanezcan dentro de esa base y de payments-service, también ante symlinks. La ruta no procede de HTTP, de la semilla ni de otra entrada de usuario. Si falta o sale de la base, fallar antes de `ProcessBuilder`. No comandos interpolados, argumentos configurables, `sh -c`, `cmd /c` ni contraseñas en argv.

Toda configuración va por el entorno del proceso: `PAYMENTS_DB_URL`, `PAYMENTS_DB_USER`, `PAYMENTS_DB_PASSWORD`, `SPRING_KAFKA_BOOTSTRAP_SERVERS`, `SHOP_SERVICES_ORDERING`, `SERVER_PORT`, `SERVER_ADDRESS=127.0.0.1` y relay de respuestas activo. Los valores de conexión salen del contexto común, no de otro stack ni de `.env`. Elegir un puerto HTTP libre como en el IT existente; si se ocupa antes del arranque, fallar y cerrar, no conectar con un servicio ajeno.

Redirigir stdout/stderr del hijo a un log propio dentro de `target/`, sin imprimir el entorno o la contraseña ni copiar el log entero al diagnóstico. Esperar con límite, comprobando `isAlive()` y health HTTP 200; después comprobar la asignación de las seis particiones antes del primer POST. El proceso ejecuta su propio Spring de aplicación, pero la JVM de Failsafe conserva **un solo contexto** de tests.

Cerrar siempre en `finally`/`@AfterEach`, incluso ante `AssertionError` o un arranque incompleto:

1. Drenar el trabajo del caso cuando sea posible sin fabricar respuestas. Un error de drenaje no impide terminar el proceso.
2. `destroy()`, `waitFor` con timeout; si sigue vivo, `destroyForcibly()` y otra espera acotada. Comprobar que ya no vive; no basta enviar la señal.
3. Esperar por Admin que `payments-checkout` quede sin miembros; cerrar las conexiones de la sesión. No devolver el control al siguiente IT con proceso o consumidor activo. Mantener visible cualquier fallo de cierre.

No se crea contenedor, red o listener adicional ni se cambia infraestructura de Docker. No tocar `acdc-*`, `pihole` o procesos que no haya creado esta sesión. **Si Semgrep o SpotBugs marcan el ProcessBuilder, detenerse, explicar archivo/línea/regla y esperar decisión humana; nunca añadir supresiones ni cambiar reglas para pasarlo.**

### 3. Base fija de test y consultas solo por su propietario

En el PostgreSQL existente, recrear al abrir cada sesión únicamente la base **`payments_checkout_it`** y el rol **`payments_checkout_it_owner`**, bajo el candado común y con Pagos parado/grupo sin miembros. JDBC administrativo usando las credenciales del bean, autocommit para el DDL de base y sentencias constantes con esos nombres literales; sin SQL concatenado, nombres aleatorios ni `psql`. Si quedan conexiones que impiden recrearla, fallar, no terminarlas indiscriminadamente.

El rol no es superusuario ni recibe privilegios sobre otras bases. Su contraseña se obtiene en runtime de las credenciales de test del contenedor, no de un literal versionado ni de un generador nuevo. Establecerla con la API pública del driver PostgreSQL JDBC (`PGConnection.alterUserPassword`), sin interpolarla en SQL o logs. El JAR y el observador se autentican con ese rol; el JAR ejecuta sus migraciones existentes y crea su esquema `payments`, sin fixtures monetarios manuales.

Las consultas de resultados se hacen con parámetros enlazados y ese usuario propietario, no con el administrador ni con el datasource de ordering. Comprobar `current_user` y propiedad del esquema; no añadir permisos al usuario de la aplicación raíz. No tocar la base/esquema utilizados por los IT independientes de Pagos. La base dedicada se recrea en la siguiente apertura, nunca entre las cien compras.

Lectura monetaria: sumar `amount` de CAPTURE y REFUND en `payments.fake_gateway_operation`, filtrando exclusivamente las sagaId del caso/lote y moneda COP. Medir ambas sumas y recuentos por separado con `BigDecimal`; cero si no hay filas, pero solo después de comprobar conexión, esquema, consumo y quiescencia. No sustituir esta medición por `charged`, estado del pago o número de comandos.

El acceso cruzado es del observador de test, no de Pedidos: ningún repositorio, puerto, datasource ni SQL de producción nuevo. El helper monetario vive únicamente en `src/test`; no importa entidades/clases productivas de Pagos.

### 4. Aislamiento de los comandos históricos sin alterar las compras medidas

Antes de arrancar el consumidor real, drenar los outboxes de raíz y sus consumidores con la lógica común. Comprobar que `payments-checkout` no tiene miembros activos; si tiene alguno, fallar sin detenerlo. Con el participante parado, capturar los end offsets de las seis particiones de `payments.checkout-commands` y establecer para ese grupo **solo la frontera inicial de esta sesión** mediante Admin.

Esto excluye los comandos fabricados por los IT anteriores, que no pertenecen a las nuevas compras. Registrar la frontera, arrancar Pagos y esperar asignaciones antes del primer POST. Una vez creada la primera compra, **prohibido mover offsets**, borrar mensajes o saltar errores para terminar. Al cierre normal, exigir consumo hasta los end offsets actuales y outboxes sin pendientes; después terminar el proceso y esperar grupo sin miembros. Ante un fallo, terminarlo igualmente sin mover offsets. Un test repetido abre otra sesión con su frontera previa a los fixtures.

Esta preparación no cambia grupo, `earliest` ni errores productivos. Los tests del soporte demostrarán que un comando posterior a la frontera sí se procesa y que las compras medidas jamás se saltan. Frente a un grupo ocupado o un fallo de preparación se aborta, no se continúa con un neto inventado de cero.

### 5. Cinco casos, una unidad y totales sin descuentos

La tabla nueva usa cinco productos/casos independientes: stock inicial 10 salvo insuficiente (0); cantidad 1. Precios COP: 100 para éxito, insuficiente e Inventario; 20 para rechazo; 40 para cobro sin respuesta. El subtotal fijado se comprueba antes de provocar el fallo, incluyendo moneda, y nunca se obtiene del ledger para construir el esperado.

Reutilizar MockMvc, actor y mappers reales del contexto. Un helper HTTP de test acepta producto/cantidad, comprueba HTTP 202, Location, ETag y cuerpo estricto; no reutiliza la aserción fija `available == 10` del helper anterior. Catálogo solo aporta precios/nombres simulados; el cálculo de precios real sigue ejecutándose.

**Inventario sin respuesta:** publicar la reserva y esperar que Inventario la consuma, reduzca stock y deje StockReserved durable sin publicar. Como solo hay una compra en vuelo, no invocar ninguna pasada de su relay en ese intervalo; no hace falta filtrar por sagaId ni modificar el relay productivo. Comprobar RESERVING_STOCK/PENDING, leer el deadline, adelantar `spiedClock` hasta él y ejecutar `CheckoutTimeoutJob.runOnce()`. Publicar y consumir ReleaseStock; después permitir las pasadas del relay, que entregarán en orden la reserva tardía y la liberación. Drenar hasta FAILED/REJECTED con stock restituido y sin captura.

**Pagos que sí cobró:** completar la reserva y esperar CAPTURING_PAYMENT, consumo confirmado del comando, estado CAPTURE_UNCERTAIN y un CAPTURE real de 40.00 sin respuesta de captura en el outbox. Solo entonces adelantar el reloj al deadline y ejecutar el job. Comprobar REFUND real antes de dar por buena la devolución; drenar RefundPayment/PaymentRefunded y la liberación hasta FAILED/REJECTED, CAPTURE 40.00, REFUND 40.00, neto cero.

Reloj de raíz fijado inicialmente en un instante de test y monotónico entre compras. Los clientes HTTP de la tanda se autentican antes de los saltos y, si es necesario, se reemite el bearer real mediante el emisor existente para cada POST: veinte timeouts de pago más veinte de inventario adelantan 800 s, por debajo de 15 min, pero no se debe depender de ese margen para la validez del token. No volver atrás el reloj mientras haya mensajes en vuelo. Las compensaciones tienen sus plazos intactos y no se disparan por el mero paso de tiempo real.

### 6. Cien compras reproducibles y oráculos independientes

`CheckoutWorkload` es un helper puro de test: crear veinte casos de cada uno de los cinco caminos y barajar con `java.util.Random` y semilla **2209** por defecto. Solo determina la carga, nunca tokens, secretos o nonces. Propiedad de repetición: `-Dcheckout.failure.seed=<long>`; si no es un entero válido, fallo antes del primer POST. Loguear la semilla efectiva antes de comenzar y en el diagnóstico de fallo.

Ejecutar secuencialmente el plan barajado dentro de **un solo método** de `CheckoutFailurePathsIT`, manteniendo registros y saldos de las cien compras hasta la aserción final. No cien métodos con limpieza entre ellos. Esta secuencia permite retener el relay de Inventario sin interferir con otras compras. No añade variantes nuevas de respuestas/cobros tardíos; la entrega de la reserva retenida es parte del timeout aprobado.

Fixtures compartidos del lote:

- Producto de 100.00, stock inicial 100, para éxito y timeout de Inventario.
- Producto de 20.00, stock inicial 100, para rechazo de pago.
- Producto de 40.00, stock inicial 100, para timeout de pago cobrado.
- Producto de 100.00, stock inicial 0, para insuficiente.

No reinicializar stock ni borrar pedidos/movimientos entre las cien. Con veinte éxitos, el esperado adicional es stock agregado 300 − 20 = 280 y neto 2000.00 COP, pero las aserciones principales se calculan desde las compras observadas COMPLETED y sus importes fijados. Comprobar también veinte resultados de cada camino, cada estado/motivo esperado, cada neto por compra y cada saldo por producto: una compra fallida no puede quedar oculta por el exceso de cobro o stock de otra.

La quiescencia combina outboxes de comandos, Inventario y Pagos vacíos y lag cero de inventario-checkout, checkout-orchestrator y payments-checkout, más las proyecciones cuando se compruebe su estado. Se usa Admin y consultas agrupadas, no un consumidor nuevo que recorra todo el topic por cada sagaId. Esperas con Awaitility y límites diagnósticos; sin `Thread.sleep`, reflexión privada, mocks de bases de datos o silenciamiento de errores.

### 7. Evidencia, duración y reinicio ya medido

`CheckoutFailurePathsIT` tiene dos aceptaciones: `@DisplayName("Cinco caminos de checkout conservan los saldos medidos")` para la tabla y `@DisplayName("Fallos compensados restituyen stock y dinero")` para el lote. `CheckoutWorkloadTest` traza `@DisplayName("Una semilla reproduce el plan de cien compras")`.

Emitir por SLF4J en los informes de tests existentes: semilla, revisión/foto remota disponible, filas medidas, CAPTURE/REFUND/neto, distribución, ids de correlación y tiempos. El log del proceso hijo queda en `target/` para diagnóstico local/remoto; no hay informe paralelo ni nueva subida de evidencia a CI. Nunca tokens, contraseñas, emails, entornos completos, cuerpos HTTP ni logs remotos indiscriminados.

Medir con `System.nanoTime()` (duración de ejecución, no reloj de negocio): `participant_startup_ms` desde validación/preparación de sesión hasta health y asignaciones; `hundred_purchases_ms` desde primer POST hasta comprobación final tras drenaje; `startup_plus_hundred_ms` para el intervalo completo de esa sesión. Indicar si la infraestructura común/contexto ya estaba disponible y tiempo Maven remoto aparte. No llamar «arranque en frío del stack» al arranque del proceso de Pagos sobre contenedores reutilizados. Emitir tiempos también si falla, marcados como fallo, no como medida aceptada.

Presupuesto revisado sobre infraestructura común disponible: 20–60 s de preparación/arranque del proceso y 3–8 min de lote; conjunto 3 min 20 s–9 min. Empaquetado limpio aparte: 1–3 min estimados. No son mediciones ni garantías; registrar después los valores reales y diagnosticar conexiones, relays y carga del homelab si se superan. No reducir las cien compras, desactivar aserciones o convertir la estimación en SLA/umbral frágil de CI.

Al implementar, `docs/lab-s22.md` incorporará la tabla de valores **observados**, el límite «pasarela simulada, no bancaria», semilla/comando, tiempos y estado de gates. En «Reinicio a mitad» referenciar «Reinicio del orquestador (change 6a) / Evidencia manual», 2026-12-07, saga `4f327f66-c228-42c5-a007-afaa708f5644`: COMPLETED/PAID, stock 10→8, CAPTURE 200.00, REFUND 0, neto 200.00 COP. Identificarla como evidencia previa en `2486266` más scripts de entonces/foto `c7c1c5a2664e`, no como misma ejecución ni nuevo escenario.

## Reglas de arquitectura

- ADR 0013 mantiene los bounded contexts y el shared kernel; ADR 0014 y su actualización por ADR 0021 mantienen efectos de checkout por Kafka. No puertos nuevos entre contextos.
- `domain` y `application` de Pedidos, Inventario y Pagos no reciben dependencias de tests, Spring, JDBC, Kafka o clientes HTTP: `domain_is_free_of_frameworks`, `application_is_free_of_frameworks`, `application_only_depends_on_java_domain_and_application`, `core_does_not_depend_on_http_clients`.
- Persistencia de Pagos permanece exclusivamente en payments-service; `modules_only_use_the_published_api_of_other_modules`, `no_module_touches_another_modules_persistence` y `TableOwnershipTest` siguen intactos. El observador JDBC de test no se convierte en dependencia de producción.
- Los nuevos IT heredan la base común sin `@Import`, perfiles, properties, mocks/spies nuevos, `@DirtiesContext`, `@Container` o `@Testcontainers` propios. Las reglas `IntegrationTestRulesTest` y el gate de un contexto no se relajan.
- Los datos de conexión se obtienen de beans existentes; no se editan `IntegrationTest*`, `TestcontainersConfiguration`, POM, `application-test.properties` o `.github`.
- No se modifican consumidores, políticas de DLT, contratos, reglas Kafka/ArchUnit ni `workspace.dsl`: su frontera productiva no cambia.

## Risks / Trade-offs

- [Pagos consume durante los IT antiguos o reejecuta su historia] → soporte inactivo por defecto, frontera inicial explícita antes de cualquier compra y cierre completo; regresión de IT antiguos antes y después.
- [El proceso o consumidor sigue vivo al terminar] → destroy, espera, escalado forzoso y comprobación de muerte/grupo vacío antes de devolver el control, incluso si falla el cuerpo.
- [El puerto HTTP libre se ocupa antes del arranque] → comprobar salud junto con vida del proceso; fallo explícito y cierre, sin asumir que un health ajeno es Pagos.
- [Una reserva retenida sale antes de vencer] → secuencia de una compra en vuelo, sin llamadas al relay ni helpers que lo disparen durante la retención.
- [Neto cero oculta ausencia de procesamiento o errores opuestos] → comprobar consumo, CAPTURE previo para 40.00, REFUND real, oráculos por compra, producto y moneda, además del agregado.
- [mtime no detecta borrados o contenido con timestamps conservados] → el empaquetado limpio incondicional en el mismo payload/Verify es la garantía principal; la guarda no se presenta como verificación de contenido.
- [Semgrep/SpotBugs marcan ProcessBuilder] → detenerse e informar; sin supresiones, excepciones ni ampliación de reglas.
- [Credenciales de test llegan al log] → valores del bean solo por entorno/API JDBC, nunca argv o SQL interpolado; sin volcados de entorno, errores o cuerpos completos.
- [Se descubre un fallo productivo] → detener implementación, presentar evidencia y esperar decisión humana; no corregirlo bajo este change de medición.

## Migration Plan

1. Revisar este change; PERSONA aplica y verifica únicamente el empaquetado previo de `person/build-and-ci.md` en Verify. Una petición de apply no autoriza editarlo.
2. Implementar helpers y tests de raíz, empezando por sus comprobaciones pequeñas. `CheckoutPaymentsParticipantIT` se limita a arranque sano/migraciones, CAPTURE real posterior a la frontera, exclusión de históricos y cierre sin proceso/consumidor, también ante fallo del cuerpo. Sin migraciones nuevas de datos/contratos.
3. Ejecutar focalizados y regresiones por `scripts/remote-run.sh`, registrar evidencia real y actualizar solo la sección nueva de `docs/lab-s22.md`.
4. Ejecutar todos los IT de ordering e identity, regresiones de Inventario y Pagos, y Verify rápido. PERSONA ejecuta `--full`/CI con ventana cerrada.
5. Si se retira el soporte, quitar únicamente sus hooks y recursos de test; no borrar histórico productivo, reescribir migraciones ni cambiar las reglas de la SAGA. El archivo y sincronización de specs quedan en manos de PERSONA.
