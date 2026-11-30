# Lab S23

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
