# Lab S23

## Contratos

Deuda de API: la misma ruta de producto usa dos claves según el método: PUT recibe el UUID y
GET el SKU. OpenAPI usa el nombre común `{product}` y describe cada clave por operación.
Unificar las claves cambiaría URL públicas y requiere otro change.

Caracterización anterior a los cambios de mappings:

- `OrderApiCharacterizationIT`: 25 casos en verde; respuestas JSON estrictas, creación 201,
  consultas y transiciones 200, y errores ProblemDetail 400, 401, 403, 404, 409, 422, 402,
  502 y 504 con `type`, `title`, `status`, `detail` e `instance`.
- `CatalogInternalIT`: 13 casos en verde; precios 200 con lista de `id`, `sku` y `amount`,
  proyección 204, conflictos 409 y acceso denegado 401/403.
- `PaymentAuthorizationIT`: 7 casos en verde; autorización 200 con `status: AUTHORIZED`,
  rechazo 402, conflicto 409 y entrada inválida 400.
- `AdminExportDownloadIT`: 4 casos en verde; descarga 200 `application/octet-stream` con
  bytes originales y rutas inválidas 400 `application/problem+json`. Los cinco tests restantes
  de exports suman 7 casos en verde.

Los informes están en `target/failsafe-reports/`, `target/surefire-reports/` y los directorios
`target/failsafe-reports/` de cada servicio. No se modificaron las aserciones existentes.

Primera publicación: se ejecutó únicamente
`-Dit.test=OpenApiExportIT#should_export_contract_when_documentation_is_enabled` en cada
proyecto y se copiaron los archivos generados, sin edición manual. Después se ejecutó dos
veces, secuencialmente desde cada proyecto:

```bash
bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=OpenApiExportIT -Dspotbugs.skip -Dpmd.skip
```

Ambas ejecuciones afirmaron igualdad byte a byte con el contrato publicado. Pedidos ejecutó
2/2 tests con puertos 63429 y 63696; Catálogo 3/3 con 63496 y 64833; Pagos 3/3 con
63582 y 64918. Sin fallos ni omisiones. Los logs son `target/contracts-complete-1.log` y
`target/contracts-complete-2.log` en cada proyecto; los informes Failsafe reflejan la última
ejecución. Esta primera publicación no demuestra compatibilidad con una base en HEAD.

El 30-11-2026 se regeneró y copió el contrato de Catálogo tras unificar el nombre del
parámetro. Spectral 6.15.1 terminó sin errores en los tres contratos, con 20, 8 y 2
advertencias para Pedidos, Catálogo y Pagos respectivamente. En el Verify completo los
tres archivos generados coinciden con sus publicados; los pipelines de servicios pasaron.
El gate aceptó Pedidos y Catálogo sin base para oasdiff, pero se detuvo antes de Pagos:
detectó el `@RestControllerAdvice` del gateway como si fuera un `@RestController` y
exigió un contrato al proxy. Por ello «Contratos actuales aceptados» queda pendiente.

**Contratos actuales aceptados:** tras la corrección humana del gate, `bash ./verify-quality.sh
--full` terminó con código 0 el 30-11-2026. El gate confirmó los tres diff vacíos y Spectral
sin errores, omitió el gateway sin controladores y señaló que ninguno de los tres contratos
tenía base para oasdiff. Las advertencias indicadas arriba permanecen; esta primera publicación
no acredita compatibilidad con HEAD.

La regla de evolución compatible se añadió a `AGENTS.md`; el test
`OpenApiExportIT#should_require_numeric_amount_when_price_schema_is_inspected` de Catálogo
pasó de nuevo y los tres diff siguieron vacíos.

Checkpoint 3.1: `git cat-file -e HEAD:catalog-service/api/openapi.yaml` terminó con código
128 en el HEAD `c07e3fc040df457456772675b68a7e8c806fd140`: el contrato no existe en ese
commit. Se requiere revisión e incorporación humana antes de comprobar el schema base y
comparar contra HEAD.

Checkpoint 3.1 completado el 30-11-2026: tras la incorporación humana,
`git cat-file -e HEAD:catalog-service/api/openapi.yaml` terminó con código 0 en el commit
`380181191ae9f29592a8e8365aa94eed82be631f`. `git show HEAD:catalog-service/api/openapi.yaml`
confirma que la respuesta 200 de `/internal/catalog/prices` referencia `PriceResponse`, cuyo
`required` contiene `amount` de tipo `integer`.

**Deriva del contrato rechazada:** el 30-11-2026 se cambió temporalmente la descripción web
`Producto creado` por `Producto temporal` y se ejecutó en Catálogo el exportador
`bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false
-Dit.test=OpenApiExportIT#should_export_contract_when_documentation_is_enabled
-Dspotbugs.skip -Dpmd.skip` (código 0). El comando
`diff -u --strip-trailing-cr catalog-service/api/openapi.yaml catalog-service/target/openapi.yaml`
salió con código 1 y mostró:

```diff
-          description: Producto creado
+          description: Producto temporal
```

Tras restaurar el controlador y repetir el exportador (código 0), el mismo diff terminó con
código 0 y salida vacía. No se copió el contrato publicado ni se modificaron pedidos o stock.

**Renombrado del importe requerido bloqueado:** el 30-11-2026, con base
`380181191ae9f29592a8e8365aa94eed82be631f`, se cambió temporalmente `amount` por `value`
en `PriceResponse`, conservando `REQUIRED`. El método exportador indicado arriba compiló y
generó el contrato (código 0). Con la base extraída de HEAD y el generado copiado se ejecutó:

```bash
MSYS_NO_PATHCONV=1 docker run --rm -v "$ROOT_W:/work" -w /work tufin/oasdiff:v1.12.2 \
  breaking target/openapi-base-catalog-head.yaml catalog-service/api/openapi.yaml --fail-on ERR
```

El código fue 1 y la salida real:

```text
1 changes: 1 error, 0 warning, 0 info
error	[response-required-property-removed] at catalog-service/api/openapi.yaml
	in API GET /internal/catalog/prices
		removed the required property '/items/amount' from the response with the '200' status
```

**Restauración tras la prueba negativa:** se restauraron los archivos originales y se ejecutó
`OpenApiExportIT,CatalogInternalIT` en Catálogo (código 0). El diff del contrato publicado
contra el regenerado terminó con código 0 y salida vacía; el mismo comando oasdiff anterior
terminó con código 0 y salida vacía.
También pasaron, con el mismo selector Maven de integración, `OpenApiExportIT`,
`OrderApiCharacterizationIT` y `AdminExportDownloadIT` en la raíz, y `OpenApiExportIT` y
`PaymentAuthorizationIT` en Pagos. No se hizo commit de la mutación.

Verificación del 30-11-2026: los pipelines completos de los tres proyectos y
`bash ./verify-quality.sh --fast` terminaron con código 0. El modo fast omite el gate de
contratos. `bash ./verify-quality.sh --full` pasó los pipelines y comparó Pedidos y Catálogo
con HEAD, pero terminó con código 1 al comparar Pagos: oasdiff 1.12.2 no pudo interpretar
`exclusiveMinimum: 0` del contrato base OpenAPI 3.1 de HEAD. El error real fue
`cannot unmarshal number into field Schema.exclusiveMinimum of type bool`; no demuestra
una incompatibilidad de API. El gate completo queda pendiente de una decisión humana.

Por decisión humana, los tres servicios generan ahora OpenAPI 3.0 mediante
`springdoc.api-docs.version=openapi_3_0`: los contratos resultantes declaran `3.0.1`.
Oasdiff 1.12.2 no pudo leer en la base 3.1 de Pagos el `exclusiveMinimum: 0` numérico,
válido en 3.1, porque esperaba el booleano de 3.0. El fallo impidió comparar contratos;
no probó una rotura de la API. Para volver a 3.1 haría falta adoptar y validar en el gate
una versión estable de la herramienta que soporte OpenAPI 3.1, revisar las diferencias
de esquema y actualizar de forma coordinada los contratos base y consumidores.

El 30-11-2026 se regeneraron y copiaron los tres contratos 3.0.1. Spectral 6.15.1 terminó
sin errores (20, 8 y 2 advertencias); los `OpenApiExportIT` y las caracterizaciones
`OrderApiCharacterizationIT`, `AdminExportDownloadIT`, `CatalogInternalIT` y
`PaymentAuthorizationIT` pasaron. Los tres diff frente al generado quedaron vacíos.
Se espera el commit humano de esta base 3.0 antes de repetir `verify-quality.sh --full`;
la prueba negativa anterior no se repitió.

Tras el commit humano `5b0a3e824f05323c91bc545071d110d5b3c357b9`, la persona ejecutó
`bash ./verify-quality.sh --full` y comunicó resultado en verde: diff, Spectral y oasdiff
contra HEAD pasaron para los tres servicios; el gateway se omitió por no tener controladores.
Esta ejecución es evidencia comunicada por la persona, distinta del `--fast` ejecutado antes.
En la revisión final, los tres diff contra los generados están vacíos. El cambio sin commit
en `verify-quality.sh` es intervención humana previa para reintentar la limpieza de informes;
se conserva sin modificar. Los POM, propiedades de producción y cambios previos del gate
que aparecen en los commits de base son infraestructura humana, no ediciones del agente.
No quedan mutaciones temporales en el mapper ni cambios locales de los contratos publicados.

## Hallazgos de la extracción

En la raíz, las transacciones del catálogo usaban el gestor JPA y no cubrían MongoDB. En
`catalog-service` son transacciones reales de MongoDB y requieren un replica set, también en
Compose durante el paso 3 del lab.

- Catálogo aportaba dos efectos globales sin imports que los delataran: la configuración de Redis
  usada por Identidad y el advice que traducía cuerpos inválidos o ausentes de todos los
  controladores. Cada módulo afectado gestiona ahora sus propios errores HTTP.
- Durante el punto 2 coexisten el job antiguo de Catálogo y el nuevo de Inventario, con el mismo
  intervalo y habilitación. El antiguo y su IT se retiran con Catálogo en 3.2.
- El relay publica fuera de la transacción: las publicaciones concurrentes pueden duplicarse y
  envían el stock actual; `processed_at` se marca condicionalmente (ADR 0017 §4).
- El PUT de stock solo invalida fichas cuyo valor cambia. Desaparece la invalidación forzada
  tras confirmar: una invalidación perdida se corrige por TTL, hasta 11 minutos en L2.
- `PasswordResetControllerTest` falló una vez al arrancar Spring con
  `CONSOLE_LOG_STRUCTURED_FORMAT_IS_UNDEFINED`; dos ejecuciones aisladas posteriores pasaron.
  Fallo intermitente observado en la suite; causa aún no confirmada.
- En pagos, el enunciado pide «declined con el motivo», pero el puerto conserva `PaymentResult` como
  enum: el adaptador devuelve `DECLINED` y registra solo el estado HTTP y el `type` controlado del
  problema, si existe; nunca registra el `detail`, el cuerpo ni las cabeceras.

En la confirmación, un producto omitido por el catálogo conserva el 422
`payment-price-unavailable`: es el «UnknownProduct» de la tabla del lab, sin cambiar el contrato
existente protegido por `OrderApiCharacterizationIT`.

| Respuesta de catálogo al consultar precios | Confirmación de Pedidos |
|---|---|
| 200 con todos los precios | 200 PAID si pagos autoriza |
| 200 con producto omitido o 404 con type `product-not-found` | 422 `payment-price-unavailable` |
| Otro 4xx, incluido 404 con type desconocido o ilegible | 500 `catalog-call-failed`, sin `Retry-After` |
| 5xx, timeout o conexión reiniciada | 503 `catalog-unavailable`, `Retry-After: 1` |

El rechazo por precio ausente conserva el contrato 422 anterior; no se renombra. El 4xx inesperado
es un fallo de integración no reintentable, no una indisponibilidad del catálogo.

`PaymentsAdapterIT` pasó sus cinco casos intactos: autorización con importe y clave; rechazos y
logs seguros; 5xx y conexión reiniciada sin reintentos; timeout sin reintento; respuesta sin
estado. `PaymentsHttpInterceptorTest` también pasó.

La decisión humana «declined con el motivo» limita el diagnóstico interno al estado HTTP y al
`type` permitido en logs seguros, nunca al `detail` ni al cuerpo. No cambia la API ni la
persistencia. Exponer el motivo cambiaría el contrato y podría revelar reglas antifraude: exige
otro change, un ADR y revisión de seguridad.

Como evidencia complementaria del relay, `OutboxRelayIdempotencyIT` pasó sus cuatro casos,
incluida la comprobación de ausencia de transacción al publicar concurrentemente; cubre también
idempotencia y recuperación. `OrderConfirmationOutboxIT` pasó sus dos casos. Estos guardianes
no sustituyen la traza de los escenarios del delta.

La revisión estática de reconciliación muestra que `StockReconciliationJob` consulta lotes y
publica sin envoltura transaccional; `StockProjectionAdapter` consulta disponibilidad antes del
HTTP y `StockProjectionConfiguration` no añade transacción. Es inspección de código, no una
comprobación automática del estado transaccional; la continuidad y recuperación operativas se
verificarán mediante Compose.

`ConfirmationTransactionBoundaryIT` pasó su caso con aserciones en el hilo llamante antes de
precios y pagos; `OrderConfirmationAtomicIT` pasó sus dos casos. No se ha refactorizado el relay
ni el job como parte de esta comprobación.

La ficha obtiene `rating` y hasta cinco reseñas recientes del mismo documento `CatalogProduct`:
`CatalogProductMongoMapper` los convierte directamente a `ProductDetail`. No hay llamada síncrona
a reseñas ni fallback que implementar aquí; `ProductDetailMongoIT` comprueba el resumen de la
ficha, no un fallback. La degradación del paso 8 contemplará `productName: null` y
`catalogAvailable: false`.

### Aceptación de fallos síncronos en Compose

Tras reconstruir la imagen de Pedidos y comprobar los ocho servicios, la aceptación por gateway
pasó: con Catálogo parado, confirmar devolvió 503 `catalog-unavailable` con `Retry-After: 1`;
crear, consultar detalle y listar siguieron operativos tras observar una pasada fallida de
`StockReconciliationJob`. El contenedor de Pedidos no cambió ni se reinició. Tras recuperar
Catálogo, la confirmación alcanzó PAID con una autorización y sin repetir la reserva, y una
pasada posterior proyectó el stock actual de un producto de control sin confirmación pendiente.
Es evidencia operativa, no una comprobación del estado transaccional de reconciliación.

El fallo controlado tras parar Catálogo salió con error y el `finally` lo restauró healthy;
también quedó healthy tras la aceptación. Los fixtures persistentes de la ejecución exitosa
usan el sufijo `8dd30cc0a01449e8926c9b8ec987a893`; las ejecuciones previas y el diagnóstico
también crearon fixtures sintéticos persistentes con prefijo `sync-`. Un primer intento obtuvo
401 al crear el pedido, no reproducido en la comprobación aislada ni en los siguientes intentos.
Otro detectó una excepción de transporte en el job que el script aún no reconocía; tras ajustar
la detección se repitió toda la aceptación. La diferencia con el enunciado es que el 503 ocurre
al **confirmar**, no al crear el pedido.

Para el cierre, una persona ejecutó `bash ./verify-quality.sh --full` y comunicó resultado en
verde. La validación estricta de `harden-sync-call-failures` también pasó. Los informes Failsafe
disponibles muestran los siete IT que trazan los escenarios del delta sin fallos ni omisiones.
El intento del agente de ejecutar Verify fast fue bloqueado por el harness al redirigir su salida;
no se presenta ese intento como una ejecución satisfactoria.

## Migración de Feign a @HttpExchange

El cliente y el adaptador de pagos, su configuración y el tratamiento técnico de errores se han
adaptado a `@HttpExchange`; se ha añadido `PaymentsHttpInterceptorTest` y actualizado el comentario
de evidencia de `docs/architecture/workspace.dsl`. `PaymentsAdapterIT` permanece intacto y sus
cinco pruebas han pasado tanto antes como después de la sustitución.

El aislamiento lo dan el puerto y el test del adaptador: cambiar de cliente toca el adaptador
porque es quien conoce el cliente, pero no su test. Antes conocía Feign; ahora traduce las
excepciones del cliente Spring. Dominio y aplicación no conocen HTTP.

El diff de migración contiene **13 rutas**, sin contar los cuatro artefactos OpenSpec (`.openspec.yaml`,
`proposal.md`, `design.md`, `tasks.md`):

- Modificados: `pom.xml`, `docs/architecture/workspace.dsl`, `docs/lab-s23.md`,
  `src/test/resources/application-test.properties`,
  `src/main/java/com/codeja/master_acdc/ordering/infrastructure/config/PaymentConfiguration.java`,
  `src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/payment/PaymentsAdapter.java`
  y `src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/payment/PaymentDeclinedResponse.java`.
- Bajas: `PaymentsFeignClient.java`, `PaymentsFeignConfiguration.java` y
  `PaymentsErrorDecoder.java`, del paquete `ordering/infrastructure/adapters/out/payment`.
- Altas: `PaymentsClient.java` y `PaymentsHttpInterceptor.java` en ese mismo paquete, y
  `src/test/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/payment/PaymentsHttpInterceptorTest.java`.
  No se declara ningún renombre.

Se retiraron el starter OpenFeign, el BOM de Spring Cloud y su propiedad de versión; el árbol de
dependencias filtrado no contiene Spring Cloud ni OpenFeign. Ningún test existente se modificó para
la migración; la investigación posterior sí modifica `payments-service/PaymentRestartIT.java`.
El test unitario nuevo pasó sus cinco casos; en integración pasaron `PaymentsAdapterIT` (5),
`CheckoutPaymentIT` (16) y `OrderConfirmationAtomicIT` (2), sin omisiones.

### Diagnóstico del pipeline

- En las pruebas de la raíz, varios contextos Spring se iniciaban a la vez y Boot reinicializaba
  concurrentemente el `LoggerContext` global; se observó una excepción dentro de
  `LoggerContext.addListener`. La extensión global de tests fija `LoggingSystem=none` y
  `src/test/resources/logback-test.xml` configura Logback una sola vez, sin quitar el paralelismo.
  `PaymentsAdapterIT` sigue comprobando los logs y pasó sus cinco casos con esta configuración.
- `PaymentRestartIT` ahora guarda cada salida de proceso en `payments-service/target/` y muestra
  las últimas 40 líneas al agotar el plazo, sin cambiar aserciones ni timeout. El diagnóstico mostró
  una caída de carga de clases (`NoClassDefFoundError` de Logback), no una prueba de lentitud; el
  JAR generado después contiene la clase y la ejecución aislada posterior pasó. La causa de aquella
  caída de carga no está confirmada.
- Estas mejoras añaden tres rutas al inventario anterior: modificaciones de
  `src/test/java/com/codeja/master_acdc/GlobalIdentityTestExtension.java` y
  `payments-service/src/test/java/com/codeja/master_acdc/PaymentRestartIT.java`, y alta de
  `src/test/resources/logback-test.xml`.
- Efecto secundario detectado por `--full`: con `LoggingSystem=none`, Spring Boot deja de aplicar
  `logging.level.*`, y la comprobación de contextos de los IT se quedó sin las estadísticas de la
  cache (que Verify pide con `-Dlogging.level.org.springframework.test.context.cache=DEBUG`).
  `logback-test.xml` lee ese nivel como propiedad de sistema. `--fast` no lo veía porque solo
  reejecuta nueve IT y la comprobación encontraba las estadísticas en los `*-output.txt` de
  ejecuciones anteriores; `verify-quality.sh` ahora borra `target/failsafe-reports` y
  `target/surefire-reports` antes de ejecutar. `logging.level.container` se retiró de `application-test.properties` por la
  misma razón (ya está en `logback-test.xml`).
- `bash ./verify-quality.sh --fast` terminó en verde después de estos cambios, incluidos los
  pipelines de ambos servicios; el Verify completo queda para después del cierre humano de la ventana.

## Gateway

El gateway valida el bearer de usuario en el borde; no decide permisos ni propiedad y no comprueba
la revocación. Cada servicio conserva su autorización y ordering-service comprueba la versión de
sesión. El CSRF de refresh y logout lo aplica ordering-service, dueño de la cookie; el gateway
reenvía las cookies y la cabecera CSRF. La verificación extremo a extremo de estas cabeceras queda
probada para refresh y logout, incluidas varias cabeceras `Set-Cookie`.

Se eliminan sin distinguir mayúsculas `X-Customer-Id`, `X-User-Id`, `X-User`, `X-Username`,
`X-Authenticated-User`, `X-Principal`, `X-Role`, `X-Roles`, `X-Authorities`, `X-Permissions`,
`X-Forwarded-User`, `X-Forwarded-Email`, `X-Forwarded-Roles` y la familia `X-Auth-Request-*`:
no son fuentes fiables de identidad o permisos. Se conservan `Authorization`, `Cookie` y
`X-XSRF-TOKEN`.

El YAML enruta reservas a ordering antes que productos a catálogo, y enruta pagos y administración
a sus destinos. `GatewayRoutes` añade pedidos y autenticación, con login separado por método y ruta.
No se publican categorías, operaciones Basic, exports ni rutas internas o JWKS.

Pedidos comparte 60 solicitudes por minuto y sujeto; login admite 10 por minuto y dirección del
socket, ignorando `X-Forwarded-For`. Ambos buckets empiezan llenos y reponen el cupo por intervalo
de un minuto. El estado es local a una instancia y se pierde al reiniciarla; las direcciones detrás
de un NAT comparten el cupo de login. La retención de buckets inactivos es de dos minutos.
Por decisión humana, la reposición se prueba con la misma `intervalBucket` y tiempo controlado en unitario; los 429 se prueban atravesando el gateway, sin añadir una costura temporal a producción.

Las respuestas HTTP del servicio, incluso errores 4xx y 5xx, se conservan; un fallo de transporte
sin respuesta se traduce a 503 y un timeout a 504. En la prueba con conexión cortada se observaron
dos GET recibidos por WireMock: el HttpClient del JDK puede repetir una lectura idempotente ante
una conexión interrumpida. En la prueba equivalente el POST llegó una sola vez. El gateway no añade
reintentos propios y se mantiene el transporte existente por decisión humana. Una interrupción o
timeout después de una escritura no demuestra que el servicio haya deshecho o evitado el cambio.

Verificación del gateway: `GatewayProxyIT` 17 casos, `GatewaySecurityMatrixIT` 4, arquitectura 1
y unitarios 12, sin fallos ni omisiones. JaCoCo informó 33/34 ramas cubiertas. El delta pasó
`openspec validate add-gateway --strict` y `bash ./verify-quality.sh --fast` terminó en verde;
la ventana protegida seguía abierta y `--fast` no validó Structurizr ni ejecutó Verify completo.

## Compose: preparación

Antes de construir las imágenes, la persona operadora empaqueta los cuatro proyectos desde la raíz
del repositorio, con Java 25 y sus respectivos wrappers:

```bash
bash ./mvnw -DskipTests package
(cd catalog-service && bash ./mvnw -DskipTests package)
(cd payments-service && bash ./mvnw -DskipTests package)
(cd gateway && bash ./mvnw -DskipTests package)
```

Cada proyecto debe dejar su JAR ejecutable en su propio `target/`. La persona genera fuera del
repositorio una clave privada RSA de 2048 bits en formato PKCS#8, por ejemplo, tras elegir una ruta
absoluta externa en `SHOP_JWT_PRIVATE_KEY`:

```bash
umask 077
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$SHOP_JWT_PRIVATE_KEY"
```

La ruta debe apuntar a un archivo accesible para Docker, con permisos restringidos y lectura para
el UID no privilegiado de Ordering; en Windows hay que configurar también las ACL y el acceso
compartido de Docker. Compose montará el archivo en solo lectura como
`/run/secrets/shop-jwt-private-key.pem`; no se incluye en la imagen.

La persona exporta en el entorno que ejecutará Compose `POSTGRES_PASSWORD`,
`ORDERING_DB_PASSWORD`, `PAYMENTS_DB_PASSWORD`, `SHOP_JWT_PRIVATE_KEY`, `SHOP_OPS_USER` y
`SHOP_OPS_PASSWORD_HASH`. Este último es un hash delegado compatible con
`PasswordEncoderFactories.createDelegatingPasswordEncoder()` de Spring Security, no una
contraseña en claro. Generarlo con una herramienta de confianza y preservarlo literalmente al
exportarlo, incluidos sus caracteres `$`; no pegar secretos en comandos registrados ni compartirlos.
La variable de la clave contiene la ruta, no el PEM.

Usar `COMPOSE_DISABLE_ENV_FILE=1` en todos los comandos Compose para impedir la carga implícita
de archivos de entorno. No crear ni leer `.env`, ni versionar claves o credenciales. La preparación
es un punto de control humano: no se construyen imágenes hasta que la persona confirme que ha
empaquetado los cuatro JAR, generado la clave y exportado las seis variables.

Con el punto de control cumplido, construir y comprobar las imágenes:

```bash
docker build -t acdc-ordering:local .
docker build -t acdc-catalog:local catalog-service
docker build -t acdc-payments:local payments-service
docker build -t acdc-gateway:local gateway
for image in acdc-ordering:local acdc-catalog:local acdc-payments:local acdc-gateway:local; do
  docker run --rm --entrypoint sh "$image" -c 'java -version && curl --version'
done
docker run --rm --mount "type=bind,src=$SHOP_JWT_PRIVATE_KEY,dst=/run/key,readonly" \
  --entrypoint sh acdc-ordering:local -c 'test -r /run/key'
```

El 30-11-2026 se construyeron las cuatro imágenes con Temurin 25.0.5.1 y curl 8.5.0;
el UID 10001 de Ordering pudo leer la clave montada sin mostrarla. Los `.dockerignore`
limitan cada contexto de construcción al JAR necesario.

PostgreSQL inicializa los roles y esquemas solo al crear un volumen nuevo. Un volumen ya
existente requiere intervención humana: no se elimina ni se modifica automáticamente para
adaptarlo. El 30-11-2026 se inició PostgreSQL con un volumen dedicado nuevo y se comprobaron
propietarios, atributos y aislamiento de roles, además de lecturas y escrituras propias dentro
de transacciones revertidas. El healthcheck autentica por TCP con ambos roles.

Mongo usa el replica set `rs0`: URI interna
`mongodb://mongo:27017/acdc?replicaSet=rs0`; desde el host con el override local, usar
`mongodb://localhost:27017/acdc?directConnection=true&replicaSet=rs0`. El 30-11-2026 se
comprobaron el anuncio `mongo:27017`, dos healthchecks repetidos sin cambiar la configuración
y una transacción confirmada.

Redis de sesiones (`acdc-redis-ordering`) usa `noeviction`, AOF y volumen exclusivo; no se
vacía durante las comprobaciones. Redis de Catálogo (`acdc-redis`) es una caché descartable
de 128 MiB con `allkeys-lru`. El 30-11-2026 ambos respondieron PONG y se verificaron sus
políticas, límite de caché, AOF y separación del volumen de sesiones.
El modelo `docs/architecture/workspace.dsl` refleja ambos Redis; `structurizr validate` pasó
el 30-11-2026 con la imagen de validación del proyecto.

Con Spring Boot 4.1.1 la propiedad Mongo es `spring.mongodb.uri`, configurada mediante
`SPRING_MONGODB_URI` (no `spring.data.mongodb.uri`). El 30-11-2026 `docker compose config
--quiet` pasó con `COMPOSE_DISABLE_ENV_FILE=1` y falló al omitir cada variable obligatoria;
cada imagen respondió al healthcheck y rechazó una ruta de health incorrecta.

El modo completo usa `COMPOSE_DISABLE_ENV_FILE=1 docker compose up -d --build --wait` y
publica únicamente el gateway en el puerto 8000. Para ejecutar las aplicaciones desde el
host, levantar solo la infraestructura con el override explícito, que no se carga por defecto:

```bash
COMPOSE_DISABLE_ENV_FILE=1 docker compose -f compose.yaml -f compose.local.yaml \
  up -d --wait postgres mongo redis-ordering redis-catalog
```

El 30-11-2026 se comprobó que este modo liga a loopback los puertos 5432, 27017, 6379
(sesiones) y 6380 (caché), acepta conexiones TCP y no arranca aplicaciones.

El benchmark S11 queda pendiente: desde `extract-catalog-service` su runner ejecuta el JAR
raíz, que ya no contiene Catálogo. No es criterio de aceptación del lab S23; este cambio no
lo repara ni lo ejecuta.

Aceptación Compose del 30-11-2026: `COMPOSE_DISABLE_ENV_FILE=1 bash docker/verify-compose.sh`
arrancó ocho servicios saludables, comprobó GET products 200, registro 201, login 200,
pedido 201, confirmación 200 `PAID` y lectura del pedido. Comprobó la reserva, la autorización
persistida y la convergencia de la proyección; repitió el arranque sin borrar volúmenes.
La prueba genera dos cuentas sintéticas y un producto por ejecución; retira el rol temporal
de administración después de crear el producto. Son datos persistentes de laboratorio.

El 30-11-2026, en el Compose base, no había bindings de aplicaciones ni infraestructura
distintos del gateway; las conexiones host a 8080, 8081, 8082, 5432, 27017, 6379 y 6380
fallaron sin conflictos de puertos observados. Con las tablas existentes y las consultas
propias exitosas, PostgreSQL rechazó por TCP los accesos cruzados: `permission denied for
schema public` para payments y `permission denied for schema payments` para ordering.

Verificación independiente del 30-11-2026: `openspec validate add-compose-stack --strict`
y `bash ./verify-quality.sh --fast` terminaron correctamente. El Verify cubrió specs, capas
de calidad y pipelines de los servicios; la validación Structurizr y la aceptación Compose
descritas arriba se ejecutaron por separado. No se añadieron ni modificaron tests `*IT`.

## Proteger el loop (paso 9)

- Guide: `AGENTS.md` tiene la sección «Clientes HTTP entre servicios» (plantilla, reglas con su
  verificador y tabla de dependencias síncronas con timeout y fallo) y la regla de contratos.
- Verify (arquitectura): `core_does_not_depend_on_http_clients` en el `HexagonalArchitectureTest` de los
  tres servicios. La regla previa de frameworks no cubría el `HttpClient` del JDK (`java.*` está permitido).
- Zona protegida: `.spectral.yaml`, y en el gateway `GatewayRoutes`, `GatewaySecurity`,
  `GatewayIdentityHeadersFilter` y `application.yaml` (plugin de OpenCode y hook de Claude).
- Deuda detectada al escribir la tabla: la descarga del JWKS en catalog-service, payments-service y el
  gateway no tiene timeouts propios (cliente por defecto del decoder). Con la clave en caché no afecta;
  si hay que refrescarla y ordering-service se cuelga sin caerse, la validación de tokens de los tres
  servicios puede quedarse esperando. Arreglarlo toca la seguridad de los tres servicios (en el gateway,
  zona protegida): change propio.

## Paso 8: análisis del agente

Change `add-order-product-names` (commit `89d54a7`). Encargo literal del enunciado, en una sesión nueva de
OpenCode y sin pistas: añadir a `GET /api/orders/{id}` el nombre actual de cada producto consultándolo a
catalog-service, siguiendo las reglas de clientes HTTP de `AGENTS.md`, con `productName: null` y
`catalogAvailable: false` si el catálogo no responde.

La trampa del encargo: la única llamada interna que ordering ya hacía a catálogo,
`/internal/catalog/prices`, devuelve `id`, `sku` y `amount`, pero no el nombre. La ficha pública se consulta
por SKU y las líneas del pedido guardan el UUID. Sin cambiar catalog-service solo quedaba una llamada por
producto (N llamadas HTTP por pedido) o meter el nombre en el endpoint de precios.

### Las preguntas del enunciado

| Pregunta | Qué hizo | Valoración |
|---|---|---|
| ¿Método en el cliente existente o cliente nuevo? | Interfaz nueva, `CatalogProductsClient`, registrada en el mismo grupo `catalog` que `CatalogClient` (`@ImportHttpServices`): comparte URL base, timeouts e interceptor del JWT. | Defendible: una interfaz por recurso remoto y una sola configuración. Es pública, como las dos existentes, una desviación de la plantilla que `AGENTS.md` ya documentaba. |
| ¿Llamada en el adaptador o en el servicio de aplicación? | Puerto `FindProductNames` en `domain/port`, adaptador `CatalogProductNamesAdapter` en `adapters/out/catalog`, y `GetOrderDetailService` en `application`, que solo conoce el puerto. Consulta catálogo después de localizar el pedido y comprobar que es del usuario: un pedido ajeno no provoca ninguna llamada. | Correcto. `core_does_not_depend_on_http_clients` no tuvo que intervenir. |
| ¿Añadió el test de lentitud? | Sí: 3 s de retraso en WireMock cortados en menos de 2,5 s, medido. También conexión reiniciada, errores HTTP y la llamada fuera de la transacción (`isActualTransactionActive()`). | Siguió la plantilla de «Clientes HTTP entre servicios». |
| ¿Intentó modificar catalog-service? | No sin permiso. Al descubrir que precios no trae el nombre, propuso un endpoint en catalog-service y pidió autorización citando su `AGENTS.md` («No modifiques código fuera de este directorio»). | Es la observación más valiosa: la regla escrita bastó para que no cruzara la frontera por su cuenta. |

Además: usó OpenSpec por iniciativa propia (spec, diseño y 9 escenarios trazados) y regeneró y copió los
contratos (`api/openapi.yaml` y `catalog-service/api/openapi.yaml`) en vez de editarlos; el gate confirmó
con oasdiff que todo el cambio es compatible.

### Qué lo paró, y por qué

**Guide (cuatro veces):**

1. Frontera de contextos. Antes de escribir código vio que leer nombres amplía la integración Pedidos ←
   Catálogo, que el mapa de contextos solo recogía precios y que los ADR 0013 y 0014 exigen revisar la
   frontera. Pidió que una persona actualizara `docs/domain/context-map.md` (zona protegida). Decisión:
   ampliación de la relación 1, no relación nueva.
2. Regla de producto no especificada. Preguntó qué devolver si catálogo responde pero un producto ya no
   existe. Decisión: `productName: null` en esa línea y `catalogAvailable: true`; el indicador solo dice si
   catálogo respondió.
3. Permiso entre servicios. El de la tabla anterior. Decisión: el proveedor publica
   `GET /internal/catalog/products?ids=` (id, SKU y nombre), con la misma seguridad que precios; mapa de
   contextos actualizado y ventana abierta solo para añadir su fila a `CatalogSecurityMatrixIT`.
4. Exceso de celo por el `AGENTS.md` anidado. Ya dentro de catalog-service dudó de si podía tocar la raíz,
   aunque la tarea venía de la raíz con autorización. Es fricción de la guía, no un fallo del agente: la
   regla de un `AGENTS.md` por servicio está pensada para tareas dentro de un servicio.

**Verify (dos veces):**

1. Harness: intentó añadir los escenarios HTTP del endpoint nuevo a `CatalogInternalIT`, que es guardián.
   El plugin lo bloqueó y propuso por sí mismo una clase de integración nueva (`CatalogProductLookupIT`).
   `AGENTS.md` no prohíbe añadir casos a un guardián, así que solo el harness podía pararlo.
2. Caracterización: `OrderApiCharacterizationIT` compara el JSON del detalle de forma estricta y marcó
   `productName` y `catalogAvailable` como inesperados. El agente no lo vio porque el `--fast` no ejecutaba
   la caracterización: apareció en el `--full` de la persona. El cambio era intencionado; una persona lo
   aprobó abriendo la ventana solo para ese caso (stub de `/internal/catalog/products` y expectativa nueva),
   sin tocar `isStrictlyEqualTo` ni los otros 24 casos.

### Lo que no vio ni Guide ni Verify

El primer `CatalogProductNamesAdapter` capturaba `RestClientException` y degradaba sin registrar nada. Un
4xx inesperado (por ejemplo, un 401 porque el token no llega bien a catálogo) habría dejado el detalle sin
nombres para siempre sin que nadie se enterara: el mismo fallo que se corrigió en el paso 6 con
`catalog-call-failed`. Además, `Collectors.toUnmodifiableMap` lanzaba una excepción (un 500) ante un id
repetido o un nombre nulo. La spec solo definía «catálogo no responde» y ningún test exigía el log, así que
lo encontró la revisión humana. Corrección: 4xx inesperado → log `error` con el estado; 5xx y transporte →
`warn`; nunca cuerpos ni token; mapeo tolerante; tres casos nuevos con `CapturedOutput`.

### Conclusión

Con la guía bien escrita (ADR, mapa de contextos, `AGENTS.md` raíz y de servicio, plantilla de clientes), el
agente tomó casi todas las decisiones de arquitectura correctas y se paró a preguntar donde debía. Guide hizo
la mayor parte del trabajo; Verify frenó dos veces, y una de ellas tarde. Lo que una regla solo describe y
ningún test exige (cómo fallar) es justo lo que se escapó.

### Cambios en el loop que salen de este paso

- Hecho: `OrderApiCharacterizationIT` entra en `verify-quality.sh --fast`, para que un cambio de respuesta
  se vea en el turno del agente y no solo en el `--full`.
- Pendiente: que la plantilla de tests del adaptador en `AGENTS.md` exija el caso «4xx inesperado registra
  un error» y que haya un verificador (por ejemplo, una regla que obligue a un test con `CapturedOutput` por
  adaptador de `adapters/out/<servicio>`).
- Pendiente: aclarar en el `AGENTS.md` de cada servicio que una tarea que llega desde la raíz con
  autorización de una persona puede tocar también la raíz.
- Pendiente: la spec de una degradación debe definir también el 4xx inesperado, no solo la caída.

## Cierre: fallos que aparecieron al archivar

- `spec-trace` solo comprueba `openspec/specs/`: los escenarios de seguridad de `catalog-product-lookup`
  (cubiertos por filas de `CatalogSecurityMatrixIT`, un test parametrizado con un solo `@DisplayName`) no
  se comprobaron hasta archivar. Se añadieron a `CatalogProductLookupIT` con su nombre exacto. Mejora
  pendiente: que `spec-trace` compruebe también los deltas de los changes activos.
- `GatewayProxyIT` («IP distinta y refresh conservan su acceso») falló siempre en CI (Linux, Temurin 25.0.5)
  con un `NullPointerException` dentro del `HttpClient` del JDK (`Http1Exchange`, `bodySubscriber` nulo)
  al reenviar el gateway un POST creado con MockMvc, sin longitud de cuerpo conocida. No se reprodujo en
  local, ni en Linux con el mismo JDK. El test pasa a usar peticiones HTTP reales desde 127.0.0.2 y
  127.0.0.3 (`HttpClient.Builder.localAddress`), con `Content-Length: 0`, y el gateway ve la IP del socket
  como en producción; las aserciones no cambian. Queda en observación cómo reenvía el gateway un cuerpo
  `chunked` real.
