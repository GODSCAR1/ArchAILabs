# Tasks

Estas tareas son para un apply posterior a la revisión humana. Ninguna está implementada por la creación de esta propuesta.

## 1. Autorizaciones y dependencias

- [x] 1.1 Obtener revisión de los artefactos y apertura humana de las rutas exactas protegidas: `pom.xml`, `src/test/java/com/codeja/master_acdc/TestcontainersConfiguration.java`, `docs/adr/0019-datos-personales-en-eventos-de-pedidos.md` y `docs/adr/README.md`. Confirmar que 0019 sigue libre; si no, acordar número y ruta antes de escribir. Verificación: revisión de `.acdc/protected-window.txt` y de la autorización; detenerse si falta una ruta. El agente no abre ni cierra la ventana.
- [x] 1.2 Añadir al `pom.xml` autorizado el soporte Kafka compatible con Boot 4.1.1, `org.testcontainers:testcontainers-kafka` en test y el validador JSON Schema de test compatible con Jackson 3, fijando su versión en la revisión humana. Verificación: `bash ./mvnw -B dependency:tree` y compilación de los tests de los grupos 2 y 3, sin actualizar dependencias ajenas al cambio.

## 2. Contrato, ejemplos y decisión de privacidad

- [x] 2.1 Crear los cinco esquemas autónomos draft 2020-12 y sus cinco ejemplos en `api/events/`, con los nombres de `design.md`, sobre completo y payloads específicos. Implementar `OrderEventsContractTest` sin Spring, leyendo los originales, comprobando pares completos/metaschemas y validando todos los ejemplos. Verificación: tests con `@DisplayName("Los cinco tipos tienen contrato y ejemplo")` y `@DisplayName("Todos los ejemplos validan sin infraestructura")`, incluidos pares ausentes o ejemplos incompatibles en un directorio temporal, sin editar los contratos originales durante el test.
- [x] 2.2 Cubrir restricciones de cabecera, nombres null, cantidades, importes exactos, límites y campos adicionales. Para cada transición, probar los seis valores actuales de `OrderStatus` como `fromStatus`, incluido PAYING en cancelación; comprobar rechazo de origen desconocido, destino distinto al fijado por el tipo o versión de agregado menor o igual que 1. No reproducir la máquina de estados ni comprobar efectos sobre pedidos o stock. Añadir las aserciones de coherencia de los ejemplos que JSON Schema no expresa (igualdad de instantes y productos no repetidos). Verificación: `OrderEventsContractTest` cubre todos los escenarios de contrato de la tabla inferior; ejecutar `bash ./mvnw -B test -Dtest=OrderEventsContractTest`. No serializar eventos reales ni introducir DTOs o mappers de integración.
- [x] 2.3 Crear el ADR nuevo autorizado y su enlace en el índice: datos personales con retención indefinida, uso exclusivo por proyecciones internas de ordering, imposibilidad de borrado selectivo y alternativas de topic interno separado o crypto-shredding. Crear `docs/events.md` con tabla del topic y sus cinco tipos, clave, particiones, retención, consumidores futuros, campos personales, evolución aditiva y correspondencia con las proyecciones. En las reglas de evolución, explicar que el contrato valida la forma y el agregado decide las transiciones: restringir orígenes por tipo duplicaría la máquina de estados y podría romper consumidores al cambiar reglas de dominio. Exigir que el futuro mensaje de catalog no mapee `customerId`/`customerName`; registrar importados, reembolsos y confirmaciones históricas incompletas como pendientes antes del paso 9. Verificación: `OrderEventsContractDocumentationTest` con los dos `@DisplayName` documentales de la tabla inferior, contrastando esquemas, tabla y enlaces; revisión humana del ADR y de las reglas de evolución documentadas.

## 3. Kafka, declaración del topic e integración real

- [x] 3.1 Añadir `apache/kafka:4.2.1` y volumen a `compose.yaml`, con KRaft, listeners interno/externo, healthcheck y autocreación desactivada; publicar solo `127.0.0.1:9092:9092` en `compose.local.yaml`. Configurar ordering con `kafka:19092` y documentar el IDE con `localhost:9092` en `docs/events.md`. Verificación: `COMPOSE_DISABLE_ENV_FILE=1 docker compose -f compose.yaml config --quiet` y `COMPOSE_DISABLE_ENV_FILE=1 docker compose -f compose.yaml -f compose.local.yaml config --quiet`, con las variables requeridas disponibles; comprobación manual de listeners a cargo de la persona, descrita abajo.
- [x] 3.2 Crear `OrderEventsKafkaConfiguration` en `ordering.infrastructure.config`, tras leer su `package-info.java`, con el bean `NewTopic` y los parámetros de `design.md`, sin DLT ni productor/consumidor. Añadir `OrderEventsKafkaConfigurationTest`. Verificación: `@DisplayName("Declaración exclusiva del topic del productor")` comprueba nombre, seis particiones, réplica local y retención sin compactación; ejecutar `bash ./mvnw -B test -Dtest=OrderEventsKafkaConfigurationTest`.
- [x] 3.3 Ampliar la configuración compartida autorizada `TestcontainersConfiguration` con un KafkaContainer real `apache/kafka:4.2.1` y `@ServiceConnection`, respetando reutilización y lock. Crear `OrderEventsKafkaIT extends IntegrationTest`, sin configuración propia: AdminClient contra ese Kafka describe el topic creado al arrancar el contexto y verifica seis particiones y retenciones. Verificación: `@DisplayName("Topic disponible con historial retenido")`; ejecutar `bash ./mvnw -B verify -Dtest=NoUnitTests -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=OrderEventsKafkaIT,IntegrationTestInfrastructureIT -Dspotbugs.skip -Dpmd.skip`. El test no crea el topic, no publica eventos y no modifica su configuración.
- [x] 3.4 Añadir Kafka y la relación de administración desde ordering en `docs/architecture/workspace.dsl`, justificadas por archivos, sin cambiar claves de vistas ni representar el relay/consumidores futuros como activos. Regenerar los diagramas por export. Verificación: `structurizr validate` sobre el workspace y export según `docs/architecture/README.md`; los tests existentes `ContextMapTest`, `ModuleBoundariesTest`, `TableOwnershipTest` y `OrderingReadModelArchitectureTest` conservan sus reglas y pasan en el grupo 4.

## 4. Verificación integrada

- [x] 4.1 Ejecutar los tres tests unitarios nuevos y la trazabilidad exacta de todos los escenarios del delta. Verificación: `bash ./mvnw -B test -Dtest=OrderEventsContractTest,OrderEventsContractDocumentationTest,OrderEventsKafkaConfigurationTest` y comparación de cada `#### Scenario` con su `@DisplayName` de la tabla inferior; `openspec validate define-order-events-contract --strict --no-interactive`. La trazabilidad automática principal todavía no inspecciona este delta activo: no atribuirle esa cobertura.
- [x] 4.2 Comprobar que ampliar el contexto común no rompe los IT de ordering e identity ni el guardián de infraestructura. Verificación: ejecutar sus suites completas con Failsafe y el Kafka común, además del IT nuevo, sin suites paralelas ni contextos alternativos; conservar informes y recuento de contextos. Si falla un guardián por cambios de configuración o firma, detenerse y solicitar decisión humana, no relajar sus aserciones.
- [x] 4.3 Aplicar formato con `bash ./mvnw spotless:apply`, actualizar el grafo con `graphify update .` tras los cambios de código y ejecutar `bash ./verify-quality.sh --fast` con timeout mínimo de 600 s. Verificación: resultado verde con specs, capa 1, arquitectura, unitarios y gate de integración; conservar también el resultado explícito de `OrderEventsKafkaIT`, que `--fast` no ejecuta por su nombre. Docker no disponible implica bloqueo de entorno, no permiso para sustituir Kafka ni desactivar tests.

## Trazabilidad de escenarios

Cada fila requiere un test con `@DisplayName` exactamente igual al nombre de escenario. Los tests pueden ser parametrizados para los distintos casos de rechazo o transición.

| Escenario | Test previsto |
|---|---|
| Topic disponible con historial retenido | `OrderEventsKafkaIT` |
| Declaración exclusiva del topic del productor | `OrderEventsKafkaConfigurationTest` |
| Los cinco tipos tienen contrato y ejemplo | `OrderEventsContractTest` |
| Versión contractual distinta de la versión del pedido | `OrderEventsContractTest` |
| Sobre incompleto o incompatible se rechaza | `OrderEventsContractTest` |
| Creación conserva los datos capturados | `OrderEventsContractTest` |
| Nombres ausentes siguen siendo válidos | `OrderEventsContractTest` |
| Estados de origen independientes de la transición | `OrderEventsContractTest` |
| Forma de transición incompatible se rechaza | `OrderEventsContractTest` |
| Confirmación conserva líneas e importe exacto | `OrderEventsContractTest` |
| Líneas o importe inválidos se rechazan | `OrderEventsContractTest` |
| Decisión de privacidad documentada | `OrderEventsContractDocumentationTest` |
| Todos los ejemplos validan sin infraestructura | `OrderEventsContractTest` |
| Campos adicionales compatibles | `OrderEventsContractTest` |
| Correspondencia documentada sin prometer replay histórico completo | `OrderEventsContractDocumentationTest` |

## Workflow follow-up

- La persona arranca Compose y verifica con `kafka-topics.sh --describe` el acceso interno `kafka:19092` y el acceso desde host/IDE `localhost:9092`, y registra sus resultados en `docs/lab-s24.md`. Esta comprobación operativa no es un escenario de la spec ni la sustituye el IT de Testcontainers.
- La persona revisa los diffs protegidos, cierra la ventana y decide la integración/archivo; el agente no sincroniza specs ni archiva.
- En el siguiente change del productor se resuelven cantidades de `OrderConfirmed`, identidad estable, serialización real y relay. Antes del paso 9 se acuerda el replay de importados, reembolsos y confirmaciones históricas incompletas.
