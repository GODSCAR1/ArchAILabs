# Lab S48 — JVM, AOT cache y nativa, medido y publicado

Rama `lab/s48`. Enunciado en `docs/lab-s48-enunciado.md`. Alcance: AOT, nativa, mediciones y release solo en
ordering-service; base por digest y Trivy en los cuatro servicios, que comparten el job `image`.

## Paso 1 — Línea base (2027-01-02)

`ordering:base` en el homelab (main `d06c37ef`, Spring Boot 4.1.1): 661 945 510 bytes según `docker image inspect`.
`bench/lab-s48-trivy.py` aplica el criterio del gate (altos y críticos con arreglo) y cuenta aparte los que no tienen.

| Origen | Hallazgos altos y críticos con arreglo | Arreglo |
|---|---|---|
| Java, 195 paquetes | 9 críticos y 14 altos: Tomcat, `kafka-clients`, `spring-boot-security`, Jackson 2 y 3, `lz4-java`, `snappy-java` | PR #95 |
| Sistema, 122 paquetes | 2 altos: `login` y `passwd` (CVE-2026-150246) | `apt-get --only-upgrade` en el Dockerfile hasta que lo traiga un digest nuevo |

Altos y críticos sin arreglo: 0. Gate: rojo.

### PR #95: Spring Boot 4.1.4 y tres transitivas

- Parche de Boot (4.1.1 → 4.1.4) en lugar del PR #92 de Dependabot, que saltaba a 4.2.1 con 16 actualizaciones a la vez
  y tenía 6 checks en rojo.
- `lz4-java` 1.11.4, `snappy-java` 1.1.10.9 y `zstd-jni` 1.5.7-25 fijadas en `dependencyManagement`: vienen de
  `kafka-clients` y Boot aún no las corrige. Se quitan cuando Boot o Kafka las traigan.
- **Un gate en verde no significa que no haya CVE.** Trivy veía `zstd-jni` 1.5.6-10 y le daba 0 hallazgos; el
  CVE-2026-87795 (alto) lo señaló CodeRabbit en el PR, y Aikido ya marcaba la librería en su primer escaneo (S47).
  Trivy y Aikido no solo miran objetos distintos: usan fuentes de datos distintas. Conviene tener los dos.

## Incidencia — Aikido dejó de informar en los PR

- **Síntoma:** el check obligatorio `Aikido Security: check code` no llegaba. Último análisis, 2026-12-24 17:34; los
  pushes del 28-12 (#92) y del 02-01 (#95) no aparecían en *PR Scan History*. En GitHub, `check-suites` decía `queued`,
  que no prueba nada: GitHub crea esa entrada para toda app instalada. Lo que cuenta es `check-runs`.
- **Causa:** terminó la prueba Pro y la cuenta volvió al plan gratuito. SAST, IaC, secretos y malware quedaron
  encendidos en la configuración del PR (5/6) pero bloqueados por el plan, sin poder apagarlos.
- **Arreglo:** en *GitHub PR Checks*, seleccionar el repo → *Deactivate Scans* → *Setup PR Scans* solo con
  dependencias y *Critical only* (1/6); después, cerrar y reabrir el PR.
- **Estado:** Aikido sigue siendo obligatorio, solo con dependencias. Código y secretos los cubren Semgrep y Gitleaks en
  `acdc-verify`. Sin cubrir en el PR: IaC y malware en paquetes (Dependabot espera 7 días antes de proponer una versión).
- **Lección:** un check obligatorio de un servicio externo puede bloquear todas las fusiones por un cambio de plan.

## Paso 2 — Dockerfile de producción

Los cuatro servicios: base por digest (`25-jre-noble@sha256:e1f57368…`), usuario y grupo 10001, sin `curl` (14 paquetes
menos; los healthchecks de `compose.yaml` usan bash) y `login`/`passwd` actualizados. Capas, ENTRYPOINT en array y
`MaxRAMPercentage=75` venían del S47.

| | Línea base | `ordering:jvm` |
|---|---|---|
| Altos y críticos con arreglo | 25 | 0 |
| Paquetes del sistema | 122 | 108 |
| Tamaño (`docker image inspect`) | 661 945 510 | 657 298 349 |

Gate en verde en las cuatro imágenes. **Cache de capas** (`bench/lab-s48-layers.sh`): al cambiar una línea de una clase
solo cambia la última de las 11 capas, 954 kB; las dependencias (117 MB) no se tocan.

## Paso 3 — Probes y apagado ordenado

`bench/lab-s48-probes.sh`, todo en verde (2027-01-02):

| Prueba | Liveness | Readiness |
|---|---|---|
| Todo arriba | 200 | 200 |
| PostgreSQL parado | 200 | 503 |
| PostgreSQL de vuelta, 0 reinicios | — | 200 |

- Readiness incluye `db` a propósito: por defecto solo mira el estado de la aplicación. Con PostgreSQL parado tarda en
  responder lo que espera Hikari (hasta 30 s).
- **Apagado ordenado:** login con medio cuerpo enviado, `docker stop` a los 2 s y el resto a los 8 s → 200 en 8,2 s, y el
  contenedor sale con 143 (SIGTERM), no 137. `stop_grace_period: 40s`, porque `docker stop` mata a los 10 s por defecto.
- Primer intento fallido: bloquear `user_account` 10 s no sirve como petición lenta; identity fija `lock_timeout = 2s` y
  responde 503 antes del `stop`.

## Paso 4 — AOT cache

- Etapa final `aot` del `Dockerfile` (la imagen que se despliega); `--target jvm` da la variante sin cache. El
  entrenamiento corre con el perfil `aot-training`, sin PostgreSQL, Mongo, Redis ni Kafka, y con una clave JWT que se
  genera y se borra en el mismo `RUN`.
- Además de lo que dice la lección, este servicio necesitaba apagar: `ddl-auto=validate`, la creación de topics
  (`spring.kafka.admin.auto-create`) y los índices de Mongo de las proyecciones, para lo que
  `OrderReadModelConfiguration` admite ahora `shop.projections.create-indexes` (activo por defecto). Y declarar el
  dialecto: sin metadatos JDBC, Hibernate no puede deducirlo.
- `app.aot`: 179 MB. La imagen pasa de 657 a 878 MB y esa capa cambia en cada versión: un despliegue ya no mueve 954 kB.

### La cache puede impedir que el servicio arranque

Con `--memory=512m` la primera versión **no arrancaba**: `AOT cache has aot-linked classes but the archived heap objects
cannot be loaded. Try increasing your heap size` y `unrecoverable error`. La lección dice que, si algo no coincide, la JVM
avisa y sigue sin cache; este caso no lo cumple. Con 2 GB todo parecía correcto.

`bench/lab-s48-aot-gc.sh` (JDK 25.0.5):

| Memoria | CPU | Por defecto | G1 explícito | Serial con heap inicial del 25 % |
|---|---|---|---|---|
| 256 MB | 1 | Serial, **no arranca** | sí | sí |
| 512 MB | 1 | Serial, **no arranca** | sí | sí |
| 512 MB | 6 | Serial, **no arranca** | sí | sí |
| 1 GB | 1 | Serial, sí | sí | sí |
| 2 GB | 6 | G1, sí | sí | sí |

- **Causa:** no es el recolector distinto al del entrenamiento (Serial funciona con más heap inicial), sino el heap
  inicial: 1/64 de la memoria, 8 MB con 512 MB, y ahí no caben los objetos archivados.
- **Decisión:** `-XX:+UseG1GC` en el entrenamiento y en las dos variantes. El comportamiento deja de depender del tamaño
  del contenedor, y las mediciones comparan solo la cache. Alternativa válida para contenedores de una CPU:
  Serial con `-XX:InitialRAMPercentage=25`.
- **Regla:** la imagen con AOT cache se prueba con la memoria y las CPU del despliegue, no con las de la máquina de CI.
