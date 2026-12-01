# Design

## Context

Ver `proposal.md` para la motivación. La raíz usa Spring Boot 4.1.1 y ya incluye `spring-boot-starter-restclient`. `OrderingConfiguration.catalogBearerConfigurer()` configura un grupo con `filterByName("catalog")`, `forEachClient` e interceptor de JWT: ese es el patrón a seguir, sin modificar Catálogo.

Actualmente `PaymentConfiguration` registra `PaymentsFeignClient`; `PaymentsFeignConfiguration` fija connect/read timeout, prohíbe reintentos y reenvía el JWT. `PaymentsErrorDecoder` reconoce 402/409 y filtra dos tipos conocidos. `PaymentsAdapter` construye la clave y el cuerpo, valida el estado, pero también captura `FeignException` y registra status HTTP: hay acoplamiento técnico dentro del adaptador, no en su puerto.

`PaymentsAdapterIT` inyecta solo `PaymentGateway` y usa WireMock real en la frontera. Sus cinco pruebas caracterizan petición y JWT, rechazos y logs seguros, 500 y conexión reiniciada sin reintentos, timeout y respuesta sin estado. `CheckoutPaymentIT` protege además el efecto sobre pedido, stock, importe y contador.

La ventana actual autoriza exclusivamente la retirada de dependencias de `pom.xml`. No autoriza editar configuración principal, guardianes ni reglas. El timeout compartido de tests es `PT0.5S`; el normal es `PT2S`.

## Goals / Non-Goals

**Goals:**
- Sustituir el transporte sin modificar puerto ni resultados observables.
- Confinar JWT y lectura segura de errores al grupo `payments`, y la clasificación de fallos del cliente al adaptador de infraestructura.
- Demostrar equivalencia con los mismos tests, no adaptando las expectativas al nuevo cliente.

**Non-Goals:**
- Crear una biblioteca común de clientes o una nueva API entre módulos.
- Cambiar reglas del pago, excepciones públicas, contratos OpenAPI o configuración de seguridad.
- Prometer aislamiento completo del adaptador actual: el puerto y el guardián están desacoplados, pero el código actual del adaptador conoce Feign y HTTP.

## Decisions

### 1. Registro y configuración por grupo

Crear `PaymentsClient` en el paquete saliente de pagos, con `@HttpExchange` y `@PostExchange("/authorizations")`, conservando los records de petición/respuesta y la cabecera `Idempotency-Key`. `PaymentConfiguration` lo registra con `@ImportHttpServices(group = "payments", types = PaymentsClient.class)` y ensambla `PaymentGateway`.

Un `RestClientHttpServiceGroupConfigurer` limitado por `filterByName("payments")` aplica la base URL desde `shop.payments.base-url` y ambos timeouts desde `shop.payments.timeout`, usando una factoría de peticiones con límites explícitos. Se leen al crear el contexto, respetando las propiedades dinámicas de Testcontainers. No se duplica `/api/payments`: la propiedad ya lo incluye en producción y los tests usan una base sin ese prefijo.

Se descarta añadir `spring.http.serviceclient.payments.*` a `src/main/resources/application.properties`: sería duplicación de configuración y requeriría ampliar la ventana protegida. Tampoco se crea el proxy manualmente; se conserva el patrón de registro de Catálogo.

### 2. Traducción técnica en infraestructura

Usar un colaborador concreto de infraestructura, `PaymentsHttpInterceptor`, registrado solo en ese grupo. Reenvía el JWT del usuario, exige `JwtAuthenticationToken` autenticado y conserva el error inmediato si no lo hay. No firma tokens de servicio ni guarda tokens entre llamadas.

El interceptor maneja respuestas de error; el adaptador traduce las excepciones del cliente Spring, incluidas las de decodificación:

| Entrada | Salida conservada |
|---|---|
| 200 con `AUTHORIZED` o `DECLINED` | El mismo `PaymentResult` |
| 402 o 409 | Señal interna de rechazo; `PaymentsAdapter` devuelve `DECLINED` |
| 5xx y otros errores HTTP antes tratados por el fallback de Feign | `PaymentUnavailableException` |
| Conexión reiniciada u otro fallo de conexión no temporal | `PaymentUnavailableException` |
| Timeout de conexión o lectura | `PaymentTimeoutException` |
| Respuesta nula o sin estado | `PaymentUnavailableException`, como hoy |

Conservar `PaymentDeclinedResponse` como señal interna sin status ni type: esos datos y su log quedan en el colaborador HTTP. `PaymentsAdapter` construye `order-<uuid>-<intento>` y el cuerpo con `COP`, invoca el cliente, valida el resultado, transforma esa señal en `DECLINED` y traduce las excepciones del cliente Spring. No importa Feign ni clasifica códigos HTTP.

El interceptor cierra las respuestas que consume al rechazar y deja intactas las respuestas válidas para la deserialización del cliente declarativo. El adaptador captura `ResourceAccessException`, clasifica causas concretas de timeout, incluidas causas anidadas, antes del fallo general de conexión, y traduce `RestClientException`, incluidos fallos de lectura o decodificación, a indisponibilidad. No captura `Exception`, `RuntimeException` ni `Throwable`.

No hay reintentos automáticos en la configuración ni en el transporte elegido: el guardián exige una única solicitud incluso con conexión reiniciada. El adaptador saliente conoce el cliente Spring; el puerto mantiene HTTP fuera de dominio y aplicación.

### 3. Logs limitados y controlados

Para 402/409 registrar solo `HTTP <status>` y, si está permitido, `type`. La lista cerrada se conserva:

- `https://api.master-acdc.dev/problems/payment-declined`
- `https://api.master-acdc.dev/problems/idempotency-conflict`

Un cuerpo ausente, ilegible o sin type reconocido no impide devolver `DECLINED`; produce un log solo con status. No se registran `detail`, cuerpo, cabeceras, JWT ni la excepción HTTP completa. El resultado 200 `DECLINED` sigue sin necesitar un log de error HTTP.

### 4. Retirada de dependencias y evidencia

La búsqueda actual no encuentra consumidores de Spring Cloud en la raíz fuera del cliente de pagos. Retirar `spring-cloud-starter-openfeign`, la importación de `spring-cloud-dependencies`, `spring-cloud.version` y sus comentarios obsoletos; no tocar los POM de otros desplegables. Confirmarlo con compilación y árbol de dependencias.

Quitar `spring.cloud.openfeign.lazy-attributes-resolution` de `src/test/resources/application-test.properties` y cualquier otra propiedad de ese prefijo si aparece antes de aplicar. Mantener `shop.payments.timeout=PT0.5S` y la configuración común de integración.

Actualizar solo la referencia a `PaymentsFeignClient.java` en `workspace.dsl`, sin cambiar la relación Pedidos → Pagos, las claves de vistas ni diagramas generados.

Inventario previsto: **13 rutas de implementación y evidencia**, sin contar los artefactos OpenSpec; el número definitivo se obtiene del diff, distinguiendo renombres, altas y bajas:

| Ruta | Operación prevista |
|---|---|
| `src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/payment/PaymentsFeignClient.java` | Retirar, sustituido por el cliente nuevo |
| `src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/payment/PaymentsFeignConfiguration.java` | Retirar |
| `src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/payment/PaymentsErrorDecoder.java` | Retirar |
| `src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/payment/PaymentsClient.java` | Crear |
| `src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/payment/PaymentsHttpInterceptor.java` | Crear |
| `src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/payment/PaymentsAdapter.java` | Simplificar |
| `src/main/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/payment/PaymentDeclinedResponse.java` | Eliminar datos HTTP de la señal |
| `src/main/java/com/codeja/master_acdc/ordering/infrastructure/config/PaymentConfiguration.java` | Registrar y configurar el grupo |
| `pom.xml` | Retirar dependencias sin uso |
| `src/test/resources/application-test.properties` | Retirar propiedades Feign |
| `src/test/java/com/codeja/master_acdc/ordering/infrastructure/adapters/out/payment/PaymentsHttpInterceptorTest.java` | Añadir cobertura unitaria del colaborador |
| `docs/architecture/workspace.dsl` | Corregir comentario de evidencia |
| `docs/lab-s23.md` | Añadir resultados reales de la migración |

**Tests existentes que se espera modificar: ninguno.** El test unitario nuevo complementa al guardián; no lo reemplaza ni cambia sus aserciones.

### Reglas de arquitectura

- Conforme a ADR 0012, dominio y aplicación de `ordering` no dependen de Feign, Spring HTTP, seguridad ni configuración. Se conserva `PaymentGateway` en dominio y el ensamblado en `infrastructure/config`.
- Conforme a ADR 0013 y ADR 0014, no se añaden dependencias entre contextos, puertos publicados, accesos a datos ajenos ni tipos de negocio compartidos. ArchUnit mantiene `modules_are_free_of_cycles`, `modules_only_use_the_published_api_of_other_modules` y las reglas de `ContextMapTest`.
- La llamada síncrona Pedidos → payments-service ya está aprobada en ADR 0017 §3; este cambio sustituye su transporte, no crea una nueva excepción.
- ArchUnit mantiene `domain_is_free_of_frameworks`, `application_only_depends_on_java_domain_and_application`, `adapters_do_not_know_each_other` y las restricciones de visibilidad. Los colaboradores permanecen dentro del mismo adaptador saliente; solo se expone lo que configuración debe ensamblar.
- No se modifican transacciones ni la separación de llamada HTTP y transacción. `CheckoutPaymentIT` y las pruebas de confirmación siguen verificando esa integridad.

## Risks / Trade-offs

- [El cliente HTTP reintenta una conexión rota] → Elegir/configurar transporte sin reintento automático y exigir una llamada en `PaymentsAdapterIT`, no solo la excepción correcta.
- [El timeout se envuelve de forma distinta] → Clasificar causas concretas en el adaptador y probar lectura/conexión; conservar el timeout corto común y ejecutar el IT, que `--fast` no incluye.
- [El interceptor filtra información o deja respuestas abiertas] → Reutilizar la lista cerrada, no loguear excepciones completas y probar cuerpos desconocidos/ilegibles y cierre de errores con unitarios sin Spring.
- [El refactor exige cambiar el guardián] → Detenerse y explicar la fuga de aislamiento; no cambiar tests, firmas ni añadir compatibilidad para ocultarla.
- [Una regla protegida requiere otro cambio] → Detenerse y solicitar decisión humana; la ventana de `pom.xml` no autoriza ampliar dependencias ni tocar otros ficheros protegidos.
- [Inventario de rutas cambia al concretar el manejo del transporte] → Documentar el diff real, no presentar la estimación como resultado medido.

## Migration Plan

1. Tras revisión humana y una nueva solicitud de apply, ejecutar `PaymentsAdapterIT` como caracterización de la versión Feign. Leer los `package-info.java` aplicables antes de añadir clases.
2. Sustituir cliente, configuración y traducción técnica; mantener dominio, aplicación y todos los tests existentes intactos.
3. Retirar dependencias y propiedad de test, ejecutar unitarios nuevos y repetir el mismo guardián, `CheckoutPaymentIT` y `OrderConfirmationAtomicIT`, sin suites de integración en paralelo.
4. Actualizar evidencia del lab con número/lista reales, dependencias retiradas, cero tests existentes modificados y conclusión basada en ejecuciones: el puerto y el test del adaptador proporcionan aislamiento; cambiar de cliente modifica el adaptador que lo conoce, pero no su test. Actualizar el comentario C4 y `graphify update .`.
5. Aplicar formato y ejecutar Verify rápido. La persona revisa el diff de `pom.xml`, cierra la ventana y gestiona el Verify completo del PR. No archivar ni sincronizar specs.

No hay migraciones de datos ni cambios de protocolo: se despliega solo la aplicación raíz. Ante una regresión se restaura mediante un cambio revisado la implementación Feign y sus dependencias como conjunto, sin tocar datos ni descartar trabajo ajeno.
