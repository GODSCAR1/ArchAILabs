# Design

## Context

Véase `proposal.md` para motivación y alcance. Evidencias leídas:

- `compose.yaml` publica PostgreSQL 17, MongoDB 7 sin replica set y Redis 7; fija `acdc-postgres`, `acdc-mongo` y `acdc-redis`.
- Los cuatro `pom.xml` usan Boot 4.1.1 y Java 25. La raíz ya no contiene Catálogo.
- Los `application.*` ya admiten `SHOP_SERVICES_*` y `SERVER_PORT`; Pagos fija Flyway y Hibernate en `payments`. Ordering tiene migraciones no cualificadas en su esquema actual, `public`.
- `StockReconciliationJob` arranca con `initialDelay=PT0S`. Catálogo construye su decoder con JWKS explícito: la clave se obtiene al validar tokens, no se necesita una dependencia Compose inversa hacia Ordering (ADR 0017 §3).
- `PemKeyLoader` lee una **ruta**, no el contenido PEM; exige PKCS#8 RSA CRT de exactamente 2048 bits.
- El benchmark S11 ya estaba roto desde `extract-catalog-service`: su runner ejecuta el JAR raíz, que ya no contiene Catálogo. Su reparación queda fuera de este cambio y no es criterio de aceptación del lab S23.
- `workspace.dsl` agrupa caché y sesiones en un Redis lógico; el despliegue requiere separarlos.

No se identifica un requisito nuevo de API. Se declara `skip_specs: true`, siguiendo `migrate-payments-client-to-httpexchange`.

## Goals / Non-Goals

**Goals:** arrancar desde volúmenes nuevos sin intervención manual entre servicios; conservar aislamiento y contratos actuales; dar un modo local explícito y una aceptación reproducible con Docker.

**Non-Goals:** modificar Java, migraciones publicadas, seguridad o caché; introducir puertos entre contextos; garantizar alta disponibilidad; prometer continuidad o recuperación automática por `depends_on`; reparar o ejecutar S11, modificar `bench/` o `docs/lab-s11.md`.

## Decisions

### 1. Imágenes pequeñas sobre artefactos ya empaquetados

Crear `Dockerfile`, `catalog-service/Dockerfile`, `payments-service/Dockerfile` y `gateway/Dockerfile`, cada uno con su propio contexto y JAR ejecutable de `target/`. Documentar el empaquetado previo de los cuatro proyectos con sus wrappers Maven, sin alterar sus POM.

Antes de construir imágenes, detenerse en un punto de control humano: la persona empaqueta los cuatro JAR, genera la clave JWT externa con openssl y exporta las variables obligatorias, incluida la ruta de esa clave. El agente espera confirmación sin pedir ni imprimir los valores secretos.

Usar `eclipse-temurin:25-jre-noble`, instalar únicamente `curl` y sus certificados necesarios, limpiar índices de apt y ejecutar con usuario no privilegiado. Copiar únicamente el JAR ejecutable, evitando `.original`, fuentes y secretos. `ENTRYPOINT` en formato exec con `java -jar`; `SERVER_PORT=8080` en Compose.

Healthcheck: `curl --fail --silent --show-error --max-time 3 http://localhost:8080/actuator/health`, con intervalos, timeout, retries y start_period suficientes para migraciones. Comprobar que una URL incorrecta falla. Se elige curl frente a asumir wget instalado o añadir un cliente Java: es explícito, mantiene JRE sin compilador y no cambia la aplicación.

### 2. PostgreSQL: inicialización fuera de Flyway, permisos por propietario

Mantener un servidor y base `acdc`. Añadir `docker/postgres/init.sh`, montado solo lectura en `/docker-entrypoint-initdb.d/`, para crear roles de login `ordering` y `payments`, sin superusuario, CREATEDB ni CREATEROLE. El administrador de PostgreSQL se utiliza solo para bootstrap y comprobaciones administrativas.

- Transferir explícitamente `public` a `ordering`; no crear esquema `ordering`.
- Crear `payments` con propietario `payments`.
- Revocar permisos de `PUBLIC` sobre ambos esquemas y privilegios innecesarios de creación en la base; conceder CONNECT y los derechos necesarios a cada propietario, sin membresías ni grants cruzados.
- Conservar Flyway por servicio y sus historiales independientes. No dar permisos a Pagos sobre tablas futuras de `public` ni viceversa; comprobar esquema, tablas y secuencias.
- Importar contraseñas mediante variables psql y quoting seguro de identificadores/literales, nunca concatenación shell de SQL ni impresión de secretos. `ON_ERROR_STOP` obligatorio.

Healthcheck con psql por TCP usando ambos roles, autenticación real y comprobación de propietario/acceso a sus esquemas, no solo `pg_isready`, que no acredita permisos. Después de las migraciones se comprueban también tablas reales.

Descartado cambiar Ordering a otro esquema: contradice ADR 0017 §2 y obligaría a migrar datos sin necesidad. El script inicializa volúmenes **nuevos**; no repara silenciosamente instalaciones previas.

### 3. MongoDB: replica set de un nodo, saludable solo siendo primary

`mongo` conserva `acdc-mongo`, arranca con `--replSet rs0 --bind_ip_all` y volumen propio. Añadir `docker/mongo/healthcheck.js`, ejecutado con mongosh: iniciar `rs0` idempotentemente solo si aún no existe configuración y esperar que `hello().isWritablePrimary` sea verdadero. Un error distinto de replica set no inicializado hace fallar el check; no ocultar errores de configuración. El miembro anuncia `mongo:27017`, resoluble desde la red Compose.

Esta inicialización mínima en el check evita un contenedor permanente adicional y permite que `condition: service_healthy` signifique transacciones disponibles. Repetirla no reinicializa ni destruye el conjunto.

URI interna: `mongodb://mongo:27017/acdc?replicaSet=rs0`. Para procesos en el host, el override publica loopback y el URI incorpora `directConnection=true&replicaSet=rs0`: así el cliente no intenta resolver el hostname Docker anunciado. Se mantiene la representación UUID standard y el validador existente.

Descartado Mongo standalone: no soporta las transacciones reales del servicio. Mongo y Redis no se publican en el Compose base; su endurecimiento de producción queda fuera de este laboratorio.

### 4. Redis separados y configuración externa comprobada

Usar `redis-ordering` (`acdc-redis-ordering`) para sesiones: `--maxmemory-policy noeviction`, persistencia AOF y volumen separado. No añadir TTL ni L1; no cambiar fail closed (ADR 0011).

Usar `redis-catalog` (`acdc-redis`) para caché: límite explícito de memoria de 128mb y `--maxmemory-policy allkeys-lru`; sin persistencia necesaria. Es una caché descartable (ADR 0010); no cambia TTL, jitter ni invalidación. Ambos checks exigen `redis-cli ping` = PONG.

Propiedades confirmadas leyendo `META-INF/spring-configuration-metadata.json` de los JAR Boot **4.1.1** instalados en Maven local (`spring-boot-mongodb`, `spring-boot-data-redis`, `spring-boot-jdbc`):

| Servicio | Variables de entorno del contenedor |
|---|---|
| Ordering | `SERVER_PORT=8080`, `SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/acdc`, `SPRING_DATASOURCE_USERNAME=ordering`, `SPRING_DATASOURCE_PASSWORD`, `SPRING_DATA_REDIS_HOST=redis-ordering`, `SHOP_SERVICES_CATALOG=http://catalog-service:8080`, `SHOP_SERVICES_PAYMENTS=http://payments-service:8080` |
| Catálogo | `SERVER_PORT=8080`, `SPRING_MONGODB_URI=mongodb://mongo:27017/acdc?replicaSet=rs0`, `SPRING_DATA_REDIS_HOST=redis-catalog`, `SHOP_SERVICES_ORDERING=http://ordering-service:8080` |
| Pagos | `SERVER_PORT=8080`, `SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/acdc`, `SPRING_DATASOURCE_USERNAME=payments`, `SPRING_DATASOURCE_PASSWORD`, `SHOP_SERVICES_ORDERING=http://ordering-service:8080` |
| Gateway | `SERVER_PORT=8080`, las tres `SHOP_SERVICES_ORDERING`, `SHOP_SERVICES_CATALOG`, `SHOP_SERVICES_PAYMENTS`, con nombres Compose y puerto 8080 |

En Pagos, las variables canónicas `SPRING_DATASOURCE_*` prevalecen sobre los defaults `PAYMENTS_DB_*` del archivo protegido. No duplicar familias de configuración. Mongo usa `spring.mongodb.uri`, **no** `spring.data.mongodb.uri`. Mantener issuer y audiencias actuales, sin sustituir issuer por un hostname Docker.

### 5. Secretos y red

El entorno del operador debe definir `POSTGRES_PASSWORD`, `ORDERING_DB_PASSWORD`, `PAYMENTS_DB_PASSWORD`, `SHOP_JWT_PRIVATE_KEY`, `SHOP_OPS_USER` y `SHOP_OPS_PASSWORD_HASH`; todas las referencias obligatorias usan `${VAR:?mensaje}`. No hay valores de respaldo. Las contraseñas solo se entregan a los contenedores que las necesitan.

`SHOP_JWT_PRIVATE_KEY` designa en el **host** el archivo externo: montarlo solo lectura en Ordering como `/run/secrets/shop-jwt-private-key.pem`; dentro del contenedor, esa misma variable apunta a la ruta montada. Documentar `openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out <ruta-externa>` y permisos de lectura para el UID del contenedor. No copiar la clave en la imagen ni pasar contenido PEM como variable.

OPS requiere un hash delegado generado con herramientas existentes, nunca texto plano ni un hash literal de ejemplo. Conservar `$` del hash mediante exportación literal en el shell. No crear/leer `.env` ni crear `.env.example`; documentar exportaciones sin valores reales y usar `COMPOSE_DISABLE_ENV_FILE=1` en comandos y comprobaciones para impedir carga implícita.

Solo el gateway publica `8000:8080`; los demás servicios e infraestructura no declaran `ports` en el base. La red bridge permite salida normal, sin puertos internos publicados al host. No añadir un proxy que altere cookies, CSRF o cabeceras.

### 6. Grafo de arranque sin ciclos

Todas las dependencias declaradas llevan `condition: service_healthy`:

1. PostgreSQL, Mongo primary y ambos Redis.
2. Catálogo depende de Mongo y Redis de catálogo; Pagos de PostgreSQL.
3. Ordering depende de PostgreSQL, Redis de sesiones, Catálogo y Pagos.
4. Gateway depende de Ordering, Catálogo y Pagos.

Catálogo y Pagos **no** dependen de Ordering en Compose: su HTTP health debe funcionar antes de obtener un JWKS; se verificará con arranque en frío. La primera proyección programada puede coincidir con el arranque HTTP de Ordering y fallar al obtener JWKS; no inventar un cambio de seguridad o un nuevo endpoint readiness: comprobar convergencia en la siguiente reconciliación existente. `depends_on` no prueba que la proyección inicial haya terminado.

### 7. Override para desarrollo local

`compose.local.yaml` no tiene nombre autocargado. Publica únicamente infraestructura en `127.0.0.1`: PostgreSQL 5432, Mongo 27017, Redis de sesiones 6379, Redis de catálogo 6380. Usar explícitamente:

`COMPOSE_DISABLE_ENV_FILE=1 docker compose -f compose.yaml -f compose.local.yaml up -d --wait postgres mongo redis-ordering redis-catalog`

Al seleccionar solo esos servicios no arranca ni se publica gateway; no publicar aplicaciones desde el override. El stack completo se prueba sin override.

Verificar únicamente la configuración combinada, los bindings en loopback y la conectividad de los cuatro recursos desde el host. Documentar el uso en la sección Compose de `docs/lab-s23.md`.

El benchmark S11 queda pendiente por la separación previa de Catálogo: su runner sigue ejecutando el JAR raíz, que ya no contiene ese módulo. No es criterio del lab S23. Este cambio no modifica `bench/` (ni runner, ni k6, ni fixtures), no crea `seed-products.js` y no modifica `docs/lab-s11.md`. Registrar expresamente esta limitación en la misma sección Compose, sin ejecutar ni afirmar reparado el benchmark.

### 8. Comprobación ejecutable y evidencia real

Añadir `docker/verify-compose.sh`, sin integrarlo en scripts protegidos. Usar shell con fallo explícito y aserciones, sin `set -x`; contraseñas de prueba generadas en ejecución. No imprimir cuerpos de login, JWT, cookies, PII ni configuración Compose resuelta con secretos.

La comprobación se ejecuta contra una instancia de laboratorio dedicada:

- Validación estática de Compose sin mostrar secretos; omitir cada variable obligatoria debe fallar. Comprobar que el base solo publica gateway y el override publica los cuatro puertos de infraestructura en loopback.
- `docker compose up -d --build --wait` con plazo suficiente y todos los ocho servicios healthy; repetir el arranque para demostrar idempotencia, sin borrar volúmenes.
- `GET http://localhost:8000/api/products` → 200 y estructura paginada.
- Crear una cuenta fixture por registro (201); elevar solo esa cuenta sintética a administrador con psql en PostgreSQL para preparar un producto por la API autorizada; login nuevo (200). Crear stock del producto mediante psql como `ordering`. Son fixtures de prueba, no bootstrap de usuarios de producción.
- Registrar/login de un CUSTOMER por gateway; crear pedido (201), confirmar (200, PAID con importe bajo el umbral) y leerlo. Comprobar reserva real en `public.stock`, autorización en `payments.authorizations` con su propietario y proyección de stock convergente; no inferir éxito solo por códigos HTTP.
- `docker compose ps`/inspect sin bindings en servicios, y conexiones desde host fallidas a 8080, 8081 y 8082; infraestructura tampoco accesible en el base. Si otro proceso ocupa un puerto, registrar conflicto, no atribuirlo al stack ni detenerlo.
- psql por TCP como `payments`: lectura de `public.orders` rechazada por permisos; como `ordering`: lectura de `payments.authorizations` rechazada. Verificar primero existencia de tablas como administrador y consultas propias exitosas, para no confundir ausencia con aislamiento.
- Con override y solo infraestructura: checks de conectividad host y bindings exclusivos en loopback, sin arrancar aplicaciones ni ejecutar benchmark.

`docs/lab-s23.md` incluirá comandos exactos saneados, fecha, estado real, códigos y errores de permisos observados, además de límites. Si Docker no está disponible, marcar aceptación pendiente y detenerse; no fabricar resultados ni sustituirla por mocks.

### 9. Reglas de arquitectura

No cambia ningún import ni frontera de módulos (ADR 0013/0014; excepción HTTP ya aprobada en ADR 0017):

- `domain` no depende de frameworks; `application` solo de dominio/aplicación/Java.
- Ordering e Inventory siguen en proceso por sus APIs publicadas; ningún servicio consulta persistencia ajena.
- Catálogo usa solo Mongo y su Redis; Pagos solo su esquema PostgreSQL; Identidad usa su Redis exclusivo.
- Gateway sigue sin dominio ni dependencias de negocio; la autorización y revocación permanecen en cada servicio.

Estas dependencias conservan las comprobaciones existentes de ArchUnit (`ContextMapTest`, reglas hexagonales y arquitectura por servicio), sin modificarlas. Las ACL PostgreSQL y bindings Docker requieren las comprobaciones reales anteriores; no las acredita ArchUnit.

Actualizar `workspace.dsl` con los dos Redis y sus relaciones, con comentarios de evidencia a `compose.yaml` y adaptadores existentes; mantener claves de vistas y orden ajeno. No añadir un diagrama de despliegue nuevo si el modelo de contenedores basta. No editar diagramas generados a mano.

## Risks / Trade-offs

- [Volúmenes previos no ejecutan init] → detectar incompatibilidad y pedir migración humana o volumen nuevo dedicado; nunca `down -v` automático.
- [Redis de sesiones perdido al recrear] → AOF y volumen propio; no vaciarlo durante las comprobaciones. No afirmar durabilidad absoluta ni cambiar fail closed.
- [Health no implica stock ya proyectado] → comprobar convergencia con el job real y plazo acotado, sin tocar Java.
- [Single-node Mongo y puertos locales] → laboratorio sin HA; el override es opt-in y loopback.
- [Tags de imagen evolucionan] → registrar tags/digests efectivos en evidencia; confirmar disponibilidad de JRE 25 al construir.
- [Credenciales externas visibles para administradores Docker] → acceso limitado al daemon; no guardar inspect completo ni `compose config` expandido.
- [Benchmark S11 sigue roto] → documentar el pendiente y su causa previa en lab S23; no condiciona la aceptación de Compose ni se repara aquí.

## Migration Plan

1. Revisar esta propuesta; solo después iniciar apply.
2. Esperar el punto de control humano: la persona empaqueta los cuatro JAR, genera la clave JWT externa con openssl y exporta las variables obligatorias, incluida su ruta. Solo tras su confirmación, construir imágenes y validar Compose.
3. Arrancar sobre volúmenes dedicados nuevos y ejecutar aceptación del stack base.
4. Parar el stack sin eliminar datos; verificar el override de infraestructura para desarrollo local y documentar que S11 queda pendiente.
5. Actualizar evidencias y modelo; ejecutar `graphify update .` tras modificar código/scripts, comprobaciones de calidad y `bash ./verify-quality.sh --fast` con timeout mínimo de 600 s.
6. Rollback operativo: detener contenedores sin borrar volúmenes y restaurar la definición anterior mediante un cambio revisado. No reutilizar datos/esquemas nuevos con credenciales antiguas ni revertir migraciones publicadas automáticamente.
