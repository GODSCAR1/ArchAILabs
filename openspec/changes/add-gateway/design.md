# Design

## Context

Ver `proposal.md` para la motivación. Inspección realizada antes de planificar:

- `gateway/` solo contiene el POM, los wrappers y el YAML aportados por la persona; no hay producción ni tests Java.
- El POM ya aporta Spring Cloud Gateway Server WebMVC, Bucket4j, Caffeine, resource server, WireMock, ArchUnit y el pipeline Java 25. No hace falta añadir dependencias.
- El YAML ya declara reservas antes de catálogo, pagos y administración/usuarios; excluye pedidos y autenticación para definirlos en Java. Configura connect timeout 1 s, read timeout 5 s, JWKS de ordering, audiencia de usuario y cupos 60/10.
- `CatalogSecurityConfiguration` configura explícitamente validación de issuer y audience. Se reutiliza el patrón, no su código ni sus roles/audiencia de servicio.
- La base de integración de catálogo comparte un contexto y restablece WireMock; sus contenedores Mongo/Redis no corresponden a un gateway sin persistencia.
- `docs/lab-s23.md` contiene hallazgos, pero no el enunciado ni su tabla del paso 4. Se toman los seis casos proporcionados en la solicitud como criterios de aceptación.
- El mapa C4 todavía muestra accesos directos de usuarios a los servicios: deberá reflejar el nuevo borde sin modificar llamadas internas.
- La ventana protegida autoriza crear exactamente `gateway/src/test/java/com/codeja/master_acdc/IntegrationTest.java`, `GatewaySecurityMatrixIT.java` en el mismo paquete y `arch/GatewayArchitectureTest.java`.

## Goals / Non-Goals

**Goals:** una aplicación técnica pequeña con filtros transversales aplicados también a rutas YAML, pruebas con HTTP/JWT reales y ninguna dependencia del dominio.

**Non-Goals:** copiar capas hexagonales vacías, validación de negocio, controles Redis de sesión, clientes de negocio, persistencia, cambios a otros servicios o dependencia nueva. No modificar los POM, YAML, guardianes existentes ni herramientas protegidas.

## Decisions

### 1. Aplicación MVC y propiedad única de cada ruta

`GatewayApplication` vivirá en `com.codeja.master_acdc.gateway`, dentro del paquete raíz acordado. Todo el código de producción se mantiene en ese paquete; el escaneo queda limitado al gateway.

`GatewayRoutes` define con Java DSL únicamente:

| Predicado | Destino | Límite |
|---|---|---|
| `/api/orders/**` | `shop.services.ordering` | sujeto del JWT |
| POST `/api/auth/login` | `shop.services.ordering` | IP del socket |
| `/api/auth/**` excepto POST `/api/auth/login` | `shop.services.ordering` | ninguno |

La exclusión explícita del login en la ruta general evita tanto duplicidad como saltarse el límite; no basta confiar en orden entre dos rutas solapadas. No duplicar reservas, catálogo, pagos o administración/usuarios del YAML. No añadir catch-all, rutas de categorías, exports ni rutas internas. Una petición autenticada sin ruta devuelve 404 ProblemDetail `about:blank`; una anónima no pública se rechaza antes con 401.

Alternativa descartada: mover todo a Java o modificar el YAML para poner límites; está protegido y el resolver solo se configura en Java.

### 2. Resource server sin decisiones de rol

Una configuración propia del gateway ensambla `SecurityFilterChain` stateless y sin CSRF local, login por formulario, Basic ni sesión HTTP. Los matchers públicos usan los métodos y rutas exactos de la spec; `anyRequest().authenticated()` protege el resto.

`NimbusJwtDecoder` obtiene JWKS de `${shop.services.ordering}/.well-known/jwks.json`, restringe RS256 y combina `JwtValidators.createDefaultWithIssuer(shop.jwt.issuer)` con validación de pertenencia de `shop.jwt.audience`. No aceptar la audiencia `catalog-service` por sí sola ni copiar el conversor de roles de catálogo. Un token inválido en una ruta pública produce 401, no acceso anónimo de fallback.

Un entry point conserva el challenge del protocolo Bearer y escribe ProblemDetail `unauthorized`. Las comprobaciones de permisos, propiedad y versión de sesión siguen en el servicio (ADR 0011 y ADR 0017 §7-8). No se cambia ninguna clase protegida de seguridad existente.

Alternativa descartada: autenticar por cabeceras de usuario o derivar permisos en el gateway; duplicaría y debilitaría la frontera de cada servicio.

### 3. Buckets locales con claves estables

Ensamblar un `AsyncProxyManager` de Bucket4j respaldado por Caffeine y usar el filtro `rateLimit` de Gateway MVC. Pedidos usa `orders:<sub>` del JWT validado, nunca el token completo, jti, un customerId o una cabecera. Login usa `login:<getRemoteAddr()>` del servlet, sin resolver forwarded headers. El servidor no debe transformar esa dirección usando cabeceras del cliente.

Capacidad inicial y reposición por intervalo de un minuto usan `shop.rate-limit.orders-per-minute` y `shop.rate-limit.login-per-minute`. No usar reposición continua que permita la petición 61 antes de completar el minuto. Los prefijos separan los dos tipos de cupo; todas las rutas de pedidos comparten el mismo bucket por sujeto.

La retención/expiración de buckets no puede restituir un cupo antes de su reposición. Caffeine deberá liberar buckets inactivos después del tiempo necesario para estar llenos, sin expulsiones por tamaño que permitan reiniciar un cupo activo. Documentar la limitación de cardinalidad y de instancia única. Un rechazo se normaliza a 429 ProblemDetail `too-many-requests` sin llamar al destino.

Alternativa descartada: Redis o un límite por token/IP para pedidos; no se solicita despliegue distribuido y cambiar el token no debe restituir el cupo del cliente.

### 4. Saneamiento global antes de cualquier proxy

Un filtro servlet envuelve la petición y oculta las cabeceras bloqueadas en `getHeader`, `getHeaders` y `getHeaderNames`, sin distinguir mayúsculas. Se registra una sola vez y se ejecuta antes de seguridad y enrutamiento, sin depender del grupo de rutas ni duplicar filtros en Java/YAML.

Lista inicial elegida:

- Identificadores directos: `X-Customer-Id`, `X-User-Id`, `X-User`, `X-Username`, `X-Authenticated-User`, `X-Principal`.
- Atributos de autorización: `X-Role`, `X-Roles`, `X-Authorities`, `X-Permissions`.
- Identidad inyectada habitualmente por proxies: familia `X-Auth-Request-*` y `X-Forwarded-User`, `X-Forwarded-Email`, `X-Forwarded-Roles`.

La lista elimina el antiguo vector de cliente del ADR 0011 y las representaciones comunes de identidad/permisos que podrían confundirse con identidad autenticada. No se usa una regla contra todo `X-*`: rompería `X-XSRF-TOKEN`. `Authorization`, `Cookie` y `X-XSRF-TOKEN` se conservan, al igual que los `Set-Cookie` de respuesta. `X-Forwarded-For` no es una fuente de identidad ni de la clave IP; su falsificación debe ser inocua.

Los servicios solo confían en el JWT, por lo que una cabecera no enumerada tampoco concede privilegios. Añadir aquí nuevos nombres requiere documentarlos y probarlos, no introducir identidad derivada en otras cabeceras.

### 5. Respuesta opaca y errores técnicos delimitados

Mantener el proxy estándar para respuestas de servicio, sin decodificar ni serializar sus cuerpos, incluidos 4xx/5xx. Comprobar igualdad de cuerpo como bytes, estado y Content-Type, no solo equivalencia JSON. Conservar también challenges, cookies y cabeceras funcionales; no crear un error técnico porque un servicio respondió HTTP 503.

Aplicar el tratamiento de fallos de transporte de forma común a rutas Java y YAML. Capturar únicamente excepciones técnicas concretas producidas por el cliente MVC, distinguiendo timeout de conexión fallida y recorriendo sus causas si el cliente las envuelve. No capturar indiscriminadamente `Exception`/`RuntimeException`, ni reintentar escrituras.

El gateway no añade reintentos propios. El cliente HTTP del JDK puede repetir una sola vez GET o HEAD
ante una conexión cortada; se acepta por ser métodos idempotentes. Una petición no idempotente nunca
se repite. Los tests distinguen ambos casos y cuentan las llamadas recibidas.

Usar ProblemDetail para 504 `gateway-timeout`, 503 `service-unavailable` y 404 `about:blank`, además del 401 y 429 definidos. Los types propios llevan prefijo `https://api.master-acdc.dev/problems/`. No exponer mensajes del cliente HTTP, URLs de destino o tokens.

Alternativa descartada: advice que transforme cualquier error 4xx/5xx en un problema local; destruiría los contratos de negocio. Un timeout de una escritura no prueba que el servicio no la haya ejecutado: no se promete rollback.

### 6. Tests con una base común y JWT real

Crear `IntegrationTest` en la ruta autorizada como base compartida para los IT del gateway: un contexto Spring con puerto aleatorio y servidores WireMock locales para los destinos y JWKS; sin contenedores ni base de datos. Todas las propiedades dinámicas y el ciclo de vida de WireMock se definen en la base, nunca en subclases. Los servidores se inicializan antes del contexto, usan puertos dinámicos y se cierran al terminar.

Generar RSA efímera en test; publicar solo su JWK pública y firmar JWT reales. Otra clave permite probar firma ajena. No mockear decoder ni usar autenticación simulada. Tokens expirados con margen superior al clock skew, sin `sleep`. Separar las peticiones JWKS de las de negocio al afirmar que no se invocó un destino.

`GatewayProxyIT` verifica las rutas y los seis casos pedidos, más login, cabeceras, cookies/CSRF, conexión fallida y ausencia de rutas internas. `GatewaySecurityMatrixIT`, en la ruta autorizada, cruza cada ruta pública y privada de la spec con anónimo, válido sin roles, caducado, firma ajena, otro issuer y otra audience. Parámetros dentro de un test con `@DisplayName` exacto del escenario, sin renombrarlo para cada fila.

Los IT usan los límites y read timeout del YAML (60/10 y 5 s) para probar el contrato real. El test lento usa retraso de WireMock superior a 5 s, no un `sleep` del cliente. Un único contexto; limpieza de mappings, journal y buckets entre tests, con exclusión mutua del estado compartido. La limpieza debe funcionar sin crear mocks ni contextos adicionales.

`GatewayRateLimitTest` comprueba reposición con la fuente de tiempo controlable de Bucket4j; `GatewayIdentityHeadersFilterTest` cubre las tres vistas de cabeceras; `GatewayProblemsTest` cubre clasificación y cuerpos seguros. La IP se verifica además con peticiones servlet de direcciones remotas distintas, usando la cadena real de filtros, pues WireMock no cambia la IP del cliente del gateway. Nombres `should_<comportamiento>_when_<condición>`, aserciones observables y `@DisplayName` igual al escenario correspondiente.

### 7. Reglas de arquitectura

`gateway/src/test/java/com/codeja/master_acdc/arch/GatewayArchitectureTest.java` importa únicamente clases de producción del gateway y comprueba:

- Ninguna dependencia a `com.codeja.master_acdc.{catalog,ordering,identity,inventory,payments,pricing}..`, incluidas sus APIs, dominio y shared kernel.
- Ninguna dependencia a paquetes `..domain..` ni paquetes de negocio compartidos.
- No hay un paquete de dominio propio en el gateway.

Solo se permiten tipos técnicos propios, Java y dependencias ya declaradas. No introducir módulos `common`, puertos de negocio ni accesos a persistencia. Esto implementa el gateway técnico del ADR 0017 sin modificar los límites de los ADR 0013/0014 ni su mapa protegido.

### 8. Documentación y evidencias

Crear `gateway/AGENTS.md` con frontera, tabla de rutas y la frase literal `No modifiques código fuera de este directorio.` Aclarar que la actualización de evidencias de esta tarea de raíz se rige por el AGENTS raíz; no trasladar al gateway autoridad para editar fuera.

Añadir sección gateway a `docs/lab-s23.md` con lista de cabeceras, semántica de cupos, límites de instancia, resultados reales de tests y diferencias con rutas de los servicios. Actualizar mínimamente `workspace.dsl`: contenedor gateway, entrada de actores vía gateway, relaciones HTTP a ordering/catalog/payments y obtención JWKS de Identidad, cada relación justificada con un archivo. Mantener identificadores, claves de vistas y llamadas internas; no editar diagramas generados.

## Risks / Trade-offs

- [Límites locales reiniciados al arrancar y no compartidos entre réplicas] → admitir una sola instancia; no vender esta solución como rate limiting distribuido.
- [Muchos sujetos/IP activos ocupan memoria] → expiración segura de inactivos; medir antes de escalar y no introducir expulsiones que restituyan cupos.
- [Clientes detrás de NAT comparten cupo de login] → limitación intencionada del contrato por IP de socket; detrás de un proxy haría falta otra decisión de confianza.
- [Revocación no validada en el borde] → ordering conserva fail closed; no ampliar esta limitación del ADR 0017 a promesas de revocación global.
- [Timeout después de una escritura] → no reintentar ni prometer que el servicio no modificó datos; los tests de transporte sin cambios usan lecturas.
- [Filtros MVC y servlet no tienen el mismo punto de ejecución] → probar tanto rutas YAML como Java con el servidor real.
- [Ventana protegida abierta] → la persona revisa los tres tests y la cierra; no tocar la ventana ni incorporar guardianes al listado protegido.

## Migration Plan

Tras aprobación, crear la aplicación y pruebas sin cambios a los servicios; ejecutar el pipeline independiente y Verify de raíz. Actualizar el mapa y las evidencias con resultados reales. La publicación exclusiva del puerto del gateway depende del paso 3, fuera de alcance: este cambio no acredita por sí solo aislamiento de red. Rollback: dejar de enviar tráfico al gateway, sin migraciones de datos ni cambios de contrato interno.
