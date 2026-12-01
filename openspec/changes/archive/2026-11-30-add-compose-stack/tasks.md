# Tasks

Plan de infraestructura sin delta (`skip_specs: true`); no se añaden escenarios ni tests Java con `@DisplayName`. Las comprobaciones ejecutables y sus aserciones son la evidencia de este cambio. No iniciar hasta revisión humana y petición explícita de apply.

## 1. Imágenes y requisitos de ejecución

- [x] 1.1 Documentar en `docs/lab-s23.md`, sección Compose, los comandos de empaquetado de los cuatro proyectos, las variables obligatorias y la generación externa PKCS#8 RSA 2048 mediante openssl, montaje read-only y hash OPS delegado. Verificar que las instrucciones incluyen `COMPOSE_DISABLE_ENV_FILE=1`, no crean/leen `.env` ni versionan secretos y explican la ruta externa de la clave y sus permisos.
- [x] 1.2 **Punto de control humano, antes de construir imágenes:** detenerse para que la persona empaquete los cuatro JAR con los wrappers Maven de cada proyecto, genere la clave JWT con openssl y exporte `POSTGRES_PASSWORD`, `ORDERING_DB_PASSWORD`, `PAYMENTS_DB_PASSWORD`, `SHOP_JWT_PRIVATE_KEY` (ruta de la clave), `SHOP_OPS_USER` y `SHOP_OPS_PASSWORD_HASH`. Verificar su confirmación explícita y la presencia de los cuatro artefactos antes de continuar, sin solicitar ni imprimir valores secretos; el agente no sustituye esta preparación humana.
- [x] 1.3 Crear los cuatro Dockerfiles con JRE 25, curl, usuario no privilegiado y un único JAR ejecutable por imagen. Solo tras completar 1.2, verificar construyendo las cuatro imágenes y ejecutando `java -version` y `curl --version` dentro de ellas; comprobar que la clave montada es legible por el UID de Ordering sin imprimirla y documentar los comandos en la sección Compose.

## 2. Infraestructura e inicialización

- [x] 2.1 Añadir `docker/postgres/init.sh` y definición PostgreSQL: roles restringidos, propietarios `ordering`/`public` y `payments`/`payments`, revocación de PUBLIC y autenticación TCP para health. Verificar con `bash -n`, arranque en volumen nuevo dedicado y aserciones psql de propietarios, flags de roles, ausencia de permisos cruzados y consultas propias; documentar en Compose que los volúmenes existentes requieren intervención humana, nunca borrado automático.
- [x] 2.2 Añadir replica set `rs0` y `docker/mongo/healthcheck.js` con inicialización idempotente y salud solo siendo primary. Verificar con mongosh que el nodo anuncia `mongo:27017`, que las ejecuciones repetidas no cambian la configuración y que una transacción real puede confirmar; documentar los URI interno y de host con directConnection.
- [x] 2.3 Separar Redis de sesiones (`acdc-redis-ordering`, noeviction, AOF) y caché (`acdc-redis`, 128mb, allkeys-lru). Verificar PONG, `CONFIG GET maxmemory-policy`, `CONFIG GET maxmemory`, AOF y volumen exclusivo de sesiones; documentar en Compose y lab S23 la función de cada Redis y que el de sesiones no se vacía durante las comprobaciones.

## 3. Stack base y override explícito

- [x] 3.1 Completar `compose.yaml` con los cuatro servicios en 8080, variables canónicas de Boot 4.1.1, secretos `${VAR:?mensaje}`, URLs por nombre y healthchecks HTTP. Verificar `docker compose config --quiet` sin volcar secretos, fallo al omitir cada variable obligatoria y curl positivo/negativo en cada imagen; registrar la propiedad Mongo comprobada en `docs/lab-s23.md`.
- [x] 3.2 Declarar todas las dependencias con `condition: service_healthy`, infraestructura → Catálogo/Pagos → Ordering → Gateway, sin dependencia inversa de JWKS. Añadir a `docker/verify-compose.sh` aserciones de estados, grafo y publicación exclusiva del gateway 8000; verificar `bash -n` y arranque en frío sin ciclo, manteniendo los endpoints de salud y seguridad existentes.
- [x] 3.3 Crear `compose.local.yaml` que publique solo infraestructura en loopback (5432, 27017, 6379 sesiones, 6380 caché). Verificar configuración combinada y conectividad usando la selección explícita `postgres mongo redis-ordering redis-catalog`, sin arrancar aplicaciones; documentar ambos modos de desarrollo local y que el override no se carga por defecto en la sección Compose de `docs/lab-s23.md`.

## 4. Pendiente fuera de alcance

- [x] 4.1 Anotar en la sección Compose de `docs/lab-s23.md` que el benchmark S11 queda pendiente: ya estaba roto desde `extract-catalog-service` porque ejecuta el JAR raíz, que ya no contiene Catálogo, y no es criterio de aceptación del lab S23. Verificar que la nota expresa motivo y exclusión, y que el diff no toca `bench/` ni `docs/lab-s11.md`, no añade `seed-products.js` ni incluye ejecución k6.

## 5. Modelo y aceptación extremo a extremo

- [x] 5.1 Ajustar mínimamente `docs/architecture/workspace.dsl` para separar los Redis y sus relaciones, con evidencia de `compose.yaml` y adaptadores existentes. Verificar `structurizr validate` mediante la imagen Docker usada por el proyecto, sin modificar claves de vistas ni diagramas a mano; indicar en la sección Compose la separación efectiva.
- [x] 5.2 Completar y ejecutar `docker/verify-compose.sh`: `docker compose up -d --build --wait` (sin override), ocho servicios healthy, GET products 200 y flujo real de registro 201/login 200/pedido 201/confirmación 200 PAID/lectura por gateway. Verificar fixtures acotados, reserva en stock, autorización persistida y convergencia de proyección; repetir arranque sin borrar volúmenes. Guardar en `docs/lab-s23.md` solo comandos y resultados saneados, no tokens, cookies, credenciales ni PII.
- [x] 5.3 Ejecutar aserciones de aislamiento real: sin bindings de aplicaciones ni infraestructura en el base, conexiones host fallidas a 8080/8081/8082 y puertos de infraestructura; consultas psql TCP como payments a `public.orders` y como ordering a `payments.authorizations` rechazadas por permisos, con tablas existentes y consultas propias exitosas. Documentar los errores reales y cualquier conflicto de puertos; Docker no disponible bloquea aceptación, no se sustituye por mocks.
- [x] 5.4 Revisar diff sin archivos protegidos ni implementación fuera de alcance, validar `openspec validate add-compose-stack --strict`, ejecutar `graphify update .` tras cambios de código/scripts y `bash ./verify-quality.sh --fast` con timeout mínimo de 600 s. Verificar salida en verde y resumirla en lab S23, distinguiendo Verify de las pruebas Compose; ejecutar explícitamente cualquier IT añadido o modificado, sin alterar guardianes ni umbrales.
