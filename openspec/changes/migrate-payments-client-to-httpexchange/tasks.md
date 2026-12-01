# Tasks

## 1. Caracterización previa

- [x] 1.1 Con la versión Feign aún intacta, ejecutar `bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=PaymentsAdapterIT -Dspotbugs.skip -Dpmd.skip` y conservar el resultado de sus cinco tests como línea base. No editar el guardián; si falla, distinguir un fallo de entorno de una incompatibilidad antes de migrar. Verificación: `PaymentsAdapterIT` verde y diff vacío de ese fichero.

## 2. Sustitución del cliente y traducción de errores

- [x] 2.1 Sustituir `PaymentsFeignClient` por `PaymentsClient` con `@HttpExchange` y registrar el grupo `payments` en `PaymentConfiguration`; configurar URL, connect/read timeout y reenvío del JWT exclusivamente para ese grupo, leyendo las propiedades actuales. Verificación: compilación y `PaymentsAdapterIT`, especialmente `@DisplayName("La autorización envía importe, moneda y clave del intento")` y `@DisplayName("Un timeout se traduce sin reintentar")`.
- [x] 2.2 Sustituir `PaymentsFeignConfiguration` y `PaymentsErrorDecoder` por el interceptor del grupo según `design.md`; simplificar `PaymentDeclinedResponse` y sustituir Feign en `PaymentsAdapter` por la captura de `ResourceAccessException` y `RestClientException`. Conservar 402/409 → `DECLINED`, 5xx/conexión reiniciada → indisponibilidad, timeout → timeout, fallo de decodificación o estado ausente → indisponibilidad, lista cerrada de types, cierre de respuestas consumidas y cero reintentos. Añadir tests unitarios sin Spring del interceptor y del adaptador para JWT ausente/no autenticado, timeout de conexión/lectura y causas envueltas, fallo de conexión y decodificación, types desconocidos/cuerpos ilegibles y cierre de recursos. Verificación: tests unitarios nuevos y los cinco tests de `PaymentsAdapterIT` sin cambios; nombres nuevos `should_<comportamiento>_when_<condición>` y `@DisplayName` descriptivo.
- [x] 2.3 Corregir solo el comentario de evidencia del cliente en `docs/architecture/workspace.dsl` y añadir la sección «Migración de Feign a @HttpExchange» en `docs/lab-s23.md` con ficheros afectados hasta este punto y la separación entre puerto aislado y acoplamiento técnico previo del adaptador; no afirmar resultados aún no ejecutados. Verificación: `PaymentsAdapterIT` verde y revisión del diff C4 sin cambios de relaciones ni vistas.

## 3. Retirada de Feign y cierre de evidencia

- [x] 3.1 Dentro de la ventana vigente de `pom.xml`, retirar `spring-cloud-starter-openfeign` y, confirmada la ausencia de otros consumidores en la raíz, `spring-cloud-dependencies` y `spring-cloud.version`; quitar los comentarios obsoletos asociados. Eliminar `spring.cloud.openfeign.*` de `src/test/resources/application-test.properties` sin alterar el timeout compartido. Verificación: `bash ./mvnw -B dependency:tree -Dincludes=org.springframework.cloud:*,io.github.openfeign:*`, compilación y nueva ejecución de `PaymentsAdapterIT` sin Feign; ninguna dependencia nueva ni test existente modificado.
- [x] 3.2 Ejecutar secuencialmente a las demás suites de integración `bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=PaymentsAdapterIT,CheckoutPaymentIT,OrderConfirmationAtomicIT -Dspotbugs.skip -Dpmd.skip`. Verificación: informes Failsafe verdes, una petición por intento en el guardián y escenarios existentes con sus `@DisplayName` exactos, incluidos «Pago rechazado conserva reserva», «Error de pasarela conserva reserva», «Reintento tras error conserva importe y clave» y «Fallo al registrar confirmación revierte ambos cambios». Si exige cambiar el guardián, detenerse y explicar la fuga de aislamiento.
- [x] 3.3 Completar la sección del lab con número y lista reales de ficheros del diff (indicando altas, bajas y renombres, separando artefactos OpenSpec), dependencias retiradas, tests existentes modificados —debería ser ninguno—, tests unitarios añadidos y resultados de ejecución. Concluir que el puerto y el test del adaptador dan aislamiento; cambiar de cliente toca el adaptador que lo conoce, pero no su test. Ejecutar `graphify update .`. Verificación: contrastar la evidencia con el diff y los informes de `PaymentsAdapterIT`, `CheckoutPaymentIT`, `OrderConfirmationAtomicIT` y los unitarios nuevos.

## 4. Verificación global

- [x] 4.1 Ejecutar `bash ./mvnw spotless:apply`, `openspec validate migrate-payments-client-to-httpexchange --strict --no-interactive` y `bash ./verify-quality.sh --fast` con timeout mínimo de 600 s; revisar que no cambien guardianes, puerto ni zonas protegidas fuera de la retirada autorizada del POM y el diagnóstico autorizado de `PaymentRestartIT`, sin cambiar sus aserciones. Verificación: validación y Verify verdes, incluidos unitarios y ArchUnit, además de los IT específicos ya ejecutados en 3.2; resumir resultados y limitaciones sin bajar umbrales.

## Workflow follow-up

- La persona revisa las retiradas de `pom.xml` y cierra `.acdc/protected-window.txt` antes del Verify completo del PR.
- La persona decide sobre el PR y cualquier archivado o sincronización posterior; este encargo no los ejecuta.
