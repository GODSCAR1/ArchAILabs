# Design

## Context

La motivación está en `proposal.md`. La inspección del paso 7 confirma:

- Los tres POM ya incluyen springdoc 3.2.0 y las propiedades de producción deshabilitan su endpoint por defecto.
- `verify-quality.sh` borra los contratos generados antes del build. En `--full` ejecuta todos los IT, compara los tres contratos, aplica Spectral 6.15.1 y oasdiff 1.12.2 con `--fail-on ERR`. Prefiere `origin/main` como base y usa `HEAD` si allí existe el contrato; admite explícitamente el primer contrato sin base.
- Las tres bases `IntegrationTest` usan puerto aleatorio y MockMvc. Raíz y Catálogo activan `test`; Pagos no activa ningún perfil. Solo existe actualmente `src/test/resources/application-test.properties` en la raíz.
- Catálogo exige autenticación de usuario para documentación y Pagos exige JWT. En la raíz la cadena API se limita a `/api/**`: no se modifica su cobertura para documentar.
- `CatalogInternalWebMapper.PriceResponse` contiene `id`, `sku` y `long amount`. `PaymentController` devuelve `ResponseEntity<?>`, por lo que habrá que documentar explícitamente el esquema de éxito para que aparezca `PaymentResponse.status`.
- `AdminExportController` devuelve bytes y `ExportWebMapper` fija `application/octet-stream`; no es una respuesta JSON. La spec `admin-exports` exige preservar esos bytes y ese media type.
- No hay contratos `api/openapi.yaml`. La ventana protegida está cerrada. Los cambios humanos de infraestructura ya presentes en el árbol se preservan íntegramente.

## Goals / Non-Goals

**Goals:** exportación pequeña por servicio, sin nuevo contexto ni dependencia; contratos precisos y reproducibles; evidencia real y reversible del gate.

**Non-Goals:** infraestructura nueva, librería compartida entre servicios, anotaciones de documentación en dominio o aplicación, cambio de seguridad, generación de clientes y modificaciones de payload de negocio.

## Decisions

### 1. Configuración solo de test y reutilización de contexto

Crear `OpenApiExportIT` en el paquete raíz de tests de cada proyecto, extendiendo su `IntegrationTest` sin configuración adicional. Failsafe ya incluye los `*IT` en `verify`; no modificar los POM ni la lista protegida de IT del loop rápido de la raíz.

- Raíz: añadir `springdoc.api-docs.enabled=true` a `src/test/resources/application-test.properties`.
- Catálogo: crear `catalog-service/src/test/resources/application-test.properties` con la habilitación y las propiedades deterministas.
- Pagos: crear `payments-service/src/test/resources/application-default.properties`, que se carga en el perfil predeterminado que ya usa su base. No crear `application.properties` de test que oculte el archivo de producción ni activar un perfil en el IT.

Comprobar la carga efectiva mediante el HTTP 200 del exportador, no solo mediante lectura de propiedades. Si Pagos no puede habilitarse así, detenerse y pedir permiso para intervención en infraestructura protegida; no añadir `@TestPropertySource`, `@Import` ni una segunda base.

Usar los emisores reales de los tests: `TestTokens` en los servicios y los fixtures de identidad existentes si la raíz precisa bearer. No mockear el decoder, desactivar filtros ni abrir rutas públicas. La configuración de test nunca entra en el JAR de producción.

Alternativas descartadas: servidor adicional, exportador fuera del build y nuevas propiedades en la subclase; evitarían la verificación real o romperían la reutilización del contexto.

### 2. Determinismo desde la generación, sin parchear YAML

Pedir `/v3/api-docs.yaml` con MockMvc y una URL de solicitud fija, igual en los tres exportadores, por ejemplo `http://localhost/v3/api-docs.yaml`. Así el `servers` generado no incorpora el puerto aleatorio real. Fijar `springdoc.writer-with-order-by-keys=true` exclusivamente en las propiedades de tests; no ordenar arrays semánticos ni transformar dinero o schemas.

Guardar directamente los bytes UTF-8 obtenidos, tras comprobar HTTP 200, documento parseable y operaciones representativas. Usar las dependencias ya resueltas para inspeccionar YAML y referencias; no añadir un parser al POM. Cada IT escribe solo su `target/openapi.yaml`.

Crear en cada `OpenApiExportIT` un método Java con `@DisplayName("Contrato idéntico entre ejecuciones independientes")` que solicite el documento y compare sus bytes con el contrato publicado mediante una aserción. Ejecutarlo en dos builds independientes con puertos reales diferentes contra la misma referencia versionada: ambas aserciones demuestran igualdad entre ejecuciones, sin depender de la cache de springdoc. La comparación de dos solicitudes dentro de una JVM solo es complementaria. Asumir LF estable y comprobar bytes sin la tolerancia a CRLF del diff del gate.

No usar normalización textual posterior, puertos fijos de servidor ni edición del contrato publicado. Copiar el generado a `api/openapi.yaml` solo cuando el cambio sea intencionado; el IT no actualiza automáticamente el publicado, porque ocultaría deriva. En la primera publicación, ejecutar solo el método exportador para obtener la copia inicial y después ejecutar todos los métodos del IT; no desactivar ni hacer condicional la aserción de igualdad.

### 3. Documentar la frontera web sin cambiar los modelos internos

Añadir `produces = "application/json"` en los mappings JSON de raíz, Catálogo y Pagos. Mantener `application/octet-stream` explícito para exports y no inventar contenido JSON en respuestas vacías 202/204. Preservar `application/problem+json` en errores, incluidos los retornos heterogéneos de pagos. Usar metadatos de respuestas por código cuando la inferencia desde `ResponseEntity<?>`, mapas o bytes sea insuficiente.

Aplicar `@Schema(requiredMode = REQUIRED)` a componentes de DTO de respuesta garantizados y consumidos. Prioridad: `CatalogInternalWebMapper.PriceResponse.amount`, junto a `id` y `sku`, y `PaymentWebMapper.PaymentResponse.status`; después respuestas de pedidos, identidad, inventario y catálogo incluidas en los contratos. Marcar presencia no equivale a prohibir `null`: conservar la nulabilidad real. Para respuestas basadas en mapas, documentar su schema en la frontera sin refactorizar el payload ni trasladar anotaciones al dominio.

Un método de test separado de la escritura del archivo comprobará el esquema efectivo de la respuesta 200 de precios, resolviendo referencias, y su lista `required`; buscar el nombre del campo en cualquier parte del documento no basta. Esta separación permite ejecutar solo la exportación durante el experimento negativo, sin desactivar ni cambiar el test positivo que exige `amount`.

Alternativas descartadas: anotar todo indiscriminadamente, mover DTO a dominio o imponer nuevos parámetros requeridos. El gate exige documentación fiel, no cambiar la API para facilitar la inferencia.

### 4. Negociación es un cambio observable acotado

Los mappings sin `produces` no garantizan el mismo rechazo previo ante un `Accept` incompatible. Declarar JSON introduce una restricción explícita: el delta `api-contracts` cubre 406 antes del caso de uso para ese caso, sin añadir un error de negocio ni un nuevo handler. El payload de error estándar solo se devuelve cuando es negociable; no se fuerza JSON ante un cliente que lo rechaza.

Antes y después, ejecutar caracterización y casos de negociación con `Accept: application/json`, ausente, `*/*` e incompatible. Cubrir una escritura para asegurar que el rechazo no ejecuta el caso de uso ni altera pedido o stock. El resto de códigos, cuerpos, cookies y errores existentes deben seguir intactos; si aparecen más diferencias, detenerse en vez de flexibilizar tests guardianes.

### 5. Gate existente y experimento reversible

El gate de `verify-quality.sh` es una obligación del pipeline protegido, no un requisito de API. Sus comprobaciones no forman parte del delta ni se inventan tests Java o `@DisplayName` para ejecuciones de shell. Conservar como aceptaciones manuales «Contratos actuales aceptados», «Deriva del contrato rechazada», «Renombrado del importe requerido bloqueado» y «Restauración tras la prueba negativa», con esos mismos nombres y su evidencia en `docs/lab-s23.md`, sección Contratos. Las tareas 3.1–3.3 conservan el checkpoint y las pruebas manuales; 3.4 garantiza restauración y evidencia.

Versionar únicamente copias de los tres generados. Ejecutar Spectral con `.spectral.yaml` sin cambiar reglas; corregir mappings, DTO o metadatos en la frontera. Las reglas de errores tienen severidad warning, lo que no autoriza cambiar su formato.

La primera generación puede pasar sin base, pero eso no demuestra compatibilidad. Antes del experimento exigir:

1. Una persona revisa e incorpora el contrato válido de Catálogo a un commit. El agente no hace commits.
2. Comprobar `git cat-file -e HEAD:catalog-service/api/openapi.yaml` y extraer esa base con `git show` a un archivo de `target/`.
3. Guardar el contenido previo de los archivos exactos a tocar fuera del área versionada. Cambiar solo el componente de respuesta `amount` por `value`, conservando REQUIRED; regenerar mediante el método exportador de `OpenApiExportIT` y copiar el contrato. No ejecutar durante la mutación los métodos positivos de schema o igualdad contra el publicado, ni modificarlos para permitirla.
4. Ejecutar desde la raíz el mismo contenedor y argumentos de comparación que el gate, esta vez con base explícita HEAD:

   ```bash
   MSYS_NO_PATHCONV=1 docker run --rm -v "$ROOT_W:/work" -w /work tufin/oasdiff:v1.12.2 \
     breaking target/openapi-base-catalog-head.yaml catalog-service/api/openapi.yaml --fail-on ERR
   ```

   `ROOT_W` se calcula como en `verify-quality.sh`. Capturar código distinto de cero y diagnóstico `response-required-property-removed`, no aceptar como prueba un fallo de compilación, Docker, autenticación o generación.
5. En una restauración garantizada, recuperar exclusivamente la edición temporal propia, regenerar y copiar de nuevo; repetir oasdiff esperando cero y diff esperando vacío. Nunca usar checkout/reset para restaurar trabajo previo.
6. Escribir fecha, SHA base, comando, código de salida y salida real de ambas comparaciones en `docs/lab-s23.md`, sección Contratos. No dejar el contrato roto ni hacer commit de la mutación.

Una base generada localmente podría demostrar el mecanismo, pero no satisface el requisito explícito HEAD: no se usará como sustituto silencioso.

### 6. Regla de mantenimiento

Añadir a `AGENTS.md`: no eliminar ni renombrar propiedades de respuesta ni hacer obligatorio un parámetro existente. Proponer v2 o expand-and-contract con deprecación y revisión humana. Nunca quitar REQUIRED ni editar a mano `api/openapi.yaml`; cambiar controlador/DTO, generar, comprobar y copiar. Aplicar la regla a los tres servicios.

## Reglas de arquitectura

- Según ADR 0013 y ADR 0014, no se añaden puertos, dependencias ni accesos a persistencia entre contextos. Catálogo y Pagos conservan su propiedad de datos.
- ArchUnit mantiene `domain_only_depends_on_java_and_domain`, `domain_is_free_of_frameworks`, `application_only_depends_on_java_domain_and_application` y `layers_only_point_towards_the_domain`: las anotaciones OpenAPI permanecen en infraestructura.
- Se conservan `modules_only_use_the_published_api_of_other_modules`, `modules_are_free_of_cycles`, `adapters_do_not_know_each_other` y las reglas de propiedad de persistencia; no se importa código de tests de otro servicio.
- Adaptadores de entrada siguen dependiendo de casos de uso, nunca de puertos de salida ni agregados. DTO y mappers mantienen su visibilidad actual.
- No se cambia un componente, contenedor o relación arquitectónica; no corresponde modificar `workspace.dsl` ni sus diagramas.

## Risks / Trade-offs

- [Pagos carece de perfil `test`] → usar el archivo de perfil predeterminado de test y verificar HTTP real; si requiere infraestructura protegida, detenerse y consultar.
- [No existe contrato base en HEAD] → checkpoint humano obligatorio antes de la mutación, sin afirmar una prueba que no se pudo ejecutar.
- [406 por negociación explícita] → delta y pruebas acotadas; mantener exports, errores y cuerpos vacíos.
- [Inferencia incompleta de respuestas heterogéneas o mapas] → metadatos web explícitos y aserciones sobre schemas resueltos, sin cambios de payload.
- [Orden estable solo dentro de una JVM] → dos verificaciones independientes y comparación de bytes de los tres contratos.
- [Tests nuevos dependen de almacenes compartidos] → reutilizar las bases y ejecutar suites secuencialmente; no arrancar Verify y otro IT a la vez.
- [El loop rápido no ejecuta el nuevo IT raíz ni el gate de contratos] → ejecutar IT dedicado y `--full` además del `--fast` obligatorio.

## Migration Plan

1. Revisión humana de estos artefactos, incluida la restricción de negociación; implementación solo tras petición explícita de apply.
2. Exportación, metadatos, copia de contratos y verificaciones de primera publicación, sin cambiar producción por defecto.
3. Incorporación humana del contrato base; experimento negativo reversible y evidencia.
4. Verify completo sin ventana protegida abierta y revisión del diff final. La reversión de esta entrega elimina solo sus metadatos, tests y contratos; no modifica datos ni revierte infraestructura humana previa.
