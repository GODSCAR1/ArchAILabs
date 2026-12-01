# Tasks

Solo implementar tras revisión de estos artefactos y una petición explícita de apply. No editar `gateway/pom.xml`, `gateway/src/main/resources/application.yaml` ni otros archivos protegidos. La ventana permite únicamente crear las tres rutas de tests enumeradas en `design.md`.

Todos los escenarios de `specs/gateway-edge/spec.md` se trazan con `@DisplayName("<nombre exacto del escenario>")`; nombres de métodos `should_<comportamiento>_when_<condición>`. Las comprobaciones “sin cambios” en rechazos del borde se prueban mediante ausencia de llamadas de negocio a WireMock, no con mocks de persistencia.

## 1. Aplicación y frontera técnica

- [x] 1.1 Crear `GatewayApplication` en `com.codeja.master_acdc.gateway` y la base compartida `gateway/src/test/java/com/codeja/master_acdc/IntegrationTest.java` con puerto aleatorio, destinos WireMock, JWKS y claves RSA efímeras; verificar arranque y HTTP 200 de health en `GatewaySecurityMatrixIT`, escenario `Matriz de rutas públicas`. Toda configuración de tests vive en la base, sin contenedores, mocks de tokens ni configuraciones en subclases.
- [x] 1.2 Crear `gateway/src/test/java/com/codeja/master_acdc/arch/GatewayArchitectureTest.java` en la ruta autorizada, prohibiendo dependencias de producción a paquetes de dominio y a los seis módulos de negocio, y dominio propio; verificar ejecutando `GatewayArchitectureTest` sin freezes, exclusiones ni cambios de reglas ajenas.
- [x] 1.3 Crear `gateway/AGENTS.md` con frontera, tabla de rutas, frase literal `No modifiques código fuera de este directorio.` y pipeline local; añadir el contenedor y relaciones con evidencia de archivo en `docs/architecture/workspace.dsl`, sin modificar vistas ni llamadas internas. Verificación: `GatewayArchitectureTest` y revisión del diff documental contra las rutas YAML/Java y ADR 0017.

## 2. Seguridad stateless y matriz

La tarea 2.2 se verifica antes de completar 2.1; esta última también requiere `GatewayProblemsTest`.

- [x] 2.1 Configurar resource server RS256, JWKS remoto, issuer y audiencia de usuario; matchers públicos exactos, resto autenticado, sin sesión ni CSRF local; escribir entry point 401 ProblemDetail con challenge Bearer. Verificar `GatewaySecurityMatrixIT` y `GatewayProblemsTest`, escenarios `Pedido anónimo se rechaza antes del proxy` y `Matriz de tokens inválidos en cada ruta`, sin permitir que roles o cabeceras sustituyan al bearer.
- [x] 2.2 Añadir a `GatewaySecurityMatrixIT`, en la ruta autorizada, las filas de rechazo anónimo de rutas privadas y las de caducado con margen, firma ajena, otro emisor y otra audiencia (incluida audiencia de servicio) para cada ruta pública/privada; verificar los rechazos de `Matriz de rutas privadas` y `Matriz de tokens inválidos en cada ruta`, estados, types, challenge y ausencia de sesión/llamadas de negocio. Las filas de acceso a destinos se añaden junto con las rutas en 3.3, sin dejar tests desactivados o fallando en este grupo.
- [x] 2.3 Documentar en la sección gateway de `docs/lab-s23.md` la separación entre autenticación del borde, autorización/revocación del servicio y CSRF de ordering, además de categorías/operaciones no expuestas; verificar mediante `GatewaySecurityMatrixIT` y contraste documental con `api-security` y ADR 0011/0017.

## 3. Rutas Java y cupos

La tarea 3.1 se adelanta a 1.3 para contrastar la documentación con rutas Java implementadas.

- [x] 3.1 Crear `GatewayRoutes` para pedidos, login POST y resto de autenticación con predicados disjuntos, usando destinos existentes y sin duplicar YAML. Añadir `GatewayProxyIT` para `Producto público llega a Catálogo`, `Reserva llega a Pedidos y no a Catálogo`, `Rutas declaradas alcanzan su servicio` y `Pedido autenticado conserva Authorization`; verificar método, ruta, query, cuerpo, destino único y Authorization literal.
- [x] 3.2 Ensamblar `AsyncProxyManager` con Caffeine, claves separadas `orders:<sub>` y `login:<remoteAddr>`, capacidad/reposición por minuto desde propiedades existentes y expiración sin restitución prematura; verificar en `GatewayProxyIT` y `GatewayRateLimitTest` los escenarios `Petición 61 del mismo sujeto se limita`, `Renovar el token no renueva el cupo`, `Cupo de pedidos se repone`, `Login 11 de la misma IP se limita` e `IP distinta y refresh conservan su acceso`. Probar reposición con tiempo controlado, IP remota distinta y falsificación de X-Forwarded-For, sin `sleep` ni rebajar cupos.
  Decisión humana: la reposición se comprueba con tiempo controlado en `GatewayRateLimitTest` usando la misma `intervalBucket` de las rutas; `GatewayProxyIT` comprueba los 429 atravesando el gateway. No se añade una costura temporal a producción.
- [x] 3.3 Normalizar 429 a ProblemDetail `too-many-requests` y 404 local a `about:blank`, sin modificar respuestas de servicio. Completar en `GatewaySecurityMatrixIT` el cruce con anónimo y válido sin roles para todas las rutas públicas/privadas. Verificar `GatewayProblemsTest`, `GatewayProxyIT` y las tres matrices completas; escenarios `Contratos internos no se exponen`, `Matriz de rutas públicas` y `Matriz de rutas privadas`, además de límites. Afirmar cero llamadas para `/internal/**`, JWKS externo y categorías no declaradas.
- [x] 3.4 Completar la sección gateway de `docs/lab-s23.md` con precedencia de reservas, rutas Java/YAML, cupos, semántica de reposición y limitaciones de una instancia/NAT; verificar con `GatewayProxyIT`, `GatewayRateLimitTest` y revisión de correspondencia con `GatewayRoutes` y YAML intacto.

## 4. Saneamiento global de identidad

- [x] 4.1 Crear y registrar una sola vez el filtro de cabeceras de `design.md`, cubriendo las tres vistas de lectura de cabeceras sin distinguir mayúsculas; preservar bearer, cookies y CSRF. Verificar `GatewayIdentityHeadersFilterTest` y `GatewayProxyIT`, escenarios `Cabeceras de identidad no llegan a ningún destino` para todos los grupos Java/YAML y `Refresh y logout conservan cookies y CSRF`, incluidos múltiples Set-Cookie.
- [x] 4.2 Documentar en `gateway/AGENTS.md` y la sección gateway de `docs/lab-s23.md` la lista exacta, las familias eliminadas y el motivo; verificar que los parámetros de `GatewayIdentityHeadersFilterTest` y `GatewayProxyIT` cubren todos los nombres documentados y que no se elimina `Authorization`, `Cookie` ni `X-XSRF-TOKEN`.

## 5. Respuestas y fallos de transporte

- [x] 5.1 Mantener opacas las respuestas de servicio y añadir tests con comparación de bytes, estado, Content-Type y una sola llamada: `GatewayProxyIT`, escenarios `Conflicto del servicio llega intacto` y `Error 5xx del servicio no se reescribe`; comprobar que ni los errores ni sus types se sustituyen.
- [x] 5.2 Traducir únicamente excepciones concretas de transporte a 504 `gateway-timeout` o 503 `service-unavailable` con ProblemDetail seguro en todas las rutas, incluidas YAML; verificar `GatewayProblemsTest` y `GatewayProxyIT`, escenarios `Servicio supera el timeout de lectura` (read timeout real de 5 s), `Conexión de lectura al servicio falla` y `Conexión de escritura al servicio falla`. Sin reintentos propios, capturas genéricas ni detalles internos; GET/HEAD admite hasta una repetición del transporte y POST llega exactamente una vez.
- [x] 5.3 Registrar en la sección gateway de `docs/lab-s23.md` los fallos observados y la distinción entre error de negocio, transporte e incertidumbre tras timeout de escritura; verificar coherencia con `GatewayProblemsTest` y `GatewayProxyIT`, sin atribuir rollback a un fallo de red.

## 6. Verificación integrada

- [x] 6.1 Aplicar formato solo al Java nuevo sin reescribir el POM protegido (`bash ./mvnw -f gateway/pom.xml spotless:apply '-DspotlessFiles=.*\.java'`), comprobar su diff y ejecutar `bash ./mvnw -f gateway/pom.xml -B verify`; verificar explícitamente `GatewayProxyIT`, `GatewaySecurityMatrixIT`, `GatewayArchitectureTest` y los unitarios, y revisar el informe JaCoCo para comprobar cobertura de ramas ≥ 80 %, sin tests omitidos ni contextos adicionales. El umbral vinculante lo comprueba Verify de raíz en 6.2.
- [x] 6.2 Ejecutar `graphify update .` tras los cambios de código y `bash ./verify-quality.sh --fast` desde raíz, timeout mínimo 600 s y sin otra suite en paralelo; verificar resultado verde y delta válido mediante `openspec validate add-gateway --strict`, y registrar resultados reales en `docs/lab-s23.md`. Si falla por archivos protegidos o entorno, detenerse y comunicarlo sin alterar umbrales, reglas o guardianes.
- [x] 6.3 Revisar la trazabilidad completa escenario → `@DisplayName` → informe de tests, la ausencia de cambios a POM/YAML y la evidencia de arquitectura; verificar con informes de `GatewayProxyIT`, `GatewaySecurityMatrixIT`, unitarios y `GatewayArchitectureTest`, y el diff final. No declarar verificado aislamiento de red, Compose, Spectral ni oasdiff.

## Workflow follow-up

- La persona revisa los tres nuevos archivos de tests protegidos, incorpora los guardianes al listado protegido cuando proceda y cierra la ventana; el agente no realiza esas acciones.
- La persona ejecuta/revisa la validación Structurizr y Verify completo tras cerrar la ventana, y decide el despliegue exclusivo a través del gateway en el paso 3.
- La persona sincroniza o archiva este cambio solo tras revisar el PR; no ejecutar sync ni archive como parte de apply.
