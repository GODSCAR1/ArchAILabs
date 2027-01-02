# Lab S48 — JVM vs AOT cache vs nativa, medido y publicado (enunciado)

En este laboratorio vas a construir el mismo servicio de tres formas (JVM, JVM con AOT cache y nativa con GraalVM), medir lo que cuesta y lo que gana cada una, pasar las tres por Trivy y decidir con datos cuál se despliega. Terminarás con un workflow de release que etiqueta la imagen elegida con su versión semántica, la firma con cosign y le adjunta su SBOM. La decisión queda escrita en un ADR.

Contexto
El pipeline de la Sección 47 construye una imagen básica de cada servicio en el job image y la publica con la etiqueta del commit. Esa imagen es trazable, pero no está pensada para producción ni la escanea nadie todavía: arranca desde el fat jar, no aprovecha la AOT cache y nadie ha medido si una versión nativa compensaría.

Trabaja sobre el servicio de pedidos de la tienda del máster (dev.codeja.shop.ordering), o sobre el servicio de reservas si estás siguiendo TicketFlow. Crea la rama lab-s48 desde main.

Objetivos
Escribir el Dockerfile de producción por capas, sin root y con la base fijada por digest.
Añadir la AOT cache con un perfil de entrenamiento que no necesite servicios externos.
Construir la versión nativa con sus runtime hints y pasar -PnativeTest.
Medir arranque, memoria, tamaño de imagen y tiempo de build de las tres variantes con el mismo procedimiento.
Publicar la variante elegida con versión semántica, firma keyless y SBOM adjunta.
Requisitos previos
Lecciones 1 a 5 de esta sección.
Laboratorio de la Sección 47 terminado: el workflow acdc.yml construye la imagen en el job image y Aikido es un check obligatorio del PR.
Trivy instalado en local.
Docker con al menos 8 GB de memoria disponibles para la compilación nativa.
JDK 25 en local. GraalVM 25 es opcional si construyes la nativa con Buildpacks.
El entorno de Docker Compose del proyecto (PostgreSQL y lo que use tu servicio) para las mediciones.
Pasos
1. Línea base
Construye la imagen actual del pipeline y mídela antes de cambiar nada. Así tendrás con qué comparar.

./mvnw -B -DskipTests package
docker build -t ordering:base .
docker image inspect ordering:base --format '{{.Size}}'
Anota el tamaño y el resultado de trivy image --severity HIGH,CRITICAL ordering:base.

2. Dockerfile de producción
Reescribe el Dockerfile según la lección 1: dos etapas, -Djarmode=tools extract --layers, cuatro COPY en orden, usuario con UID numérico, ENTRYPOINT en forma de array y MaxRAMPercentage=75. Fija la base por digest.

Comprueba la cache de capas: cambia una línea de una clase, reconstruye y verifica con docker history que solo cambia la capa de la aplicación. Etiqueta el resultado como ordering:jvm.

3. Health checks y apagado ordenado
Activa los grupos de probes de Actuator. Arranca el servicio con Docker Compose y comprueba:

/actuator/health/liveness no depende de la base de datos: para PostgreSQL y verifica que liveness sigue en UP mientras readiness pasa a OUT_OF_SERVICE o DOWN.
El apagado ordenado: lanza una petición lenta (añade un retardo temporal en un endpoint de prueba), envía docker stop mientras está en curso y comprueba que la petición termina bien.
4. AOT cache
Añade el perfil aot-training y el paso de entrenamiento a la última etapa del Dockerfile (lección 2). Etiqueta la imagen como ordering:aot.

Verifica que la cache se usa de verdad. Arranca con el registro de la AOT cache activado y busca en la salida que se ha cargado el archivo:

docker run --rm -e JAVA_TOOL_OPTIONS='-Xlog:aot' ordering:aot | head -n 40
Si ves un aviso de que la cache no coincide, revisa que entrenas en la misma etapa y con el mismo classpath que en producción.

5. Versión nativa
Construye la versión nativa con Buildpacks o con un Dockerfile de dos etapas (lección 3) y etiquétala como ordering:native.

Antes de medir nada, ejecuta los tests en modo nativo:

./mvnw -PnativeTest test
Corrige cada fallo con el hint mínimo (@RegisterReflectionForBinding, un RuntimeHintsRegistrar o un patrón de recursos). Anota cada hint que añades y por qué: formará parte del ADR. Si algún test no se puede ejecutar en nativo (por ejemplo, por depender de mocks), documenta cuál y cómo lo cubres.

6. Mediciones
Mide las tres imágenes con el mismo procedimiento, contra el mismo entorno de Docker Compose y con el mismo límite de memoria (--memory=512m). Repite cada medición al menos cinco veces y anota la mediana.

Métrica	Cómo medirla
Tiempo hasta ready	Desde docker run hasta que /actuator/health/readiness responde UP (un bucle con curl desde el host)
Memoria en reposo	docker stats --no-stream un minuto después de arrancar
Memoria bajo carga	docker stats durante la carga del punto siguiente
Latencia y throughput	Una carga de 60 s contra el endpoint más consultado, con la herramienta de carga que ya usaste en la Sección 43
Tamaño de la imagen	docker image inspect --format '{{.Size}}'
Tiempo de build	time docker build sin cache de capas
Mide también el calentamiento: la latencia de los primeros 10 segundos de carga frente a la del último tramo. Es donde la AOT cache con perfiles de métodos debería notarse frente a la JVM sin cache.

7. Trivy sobre las tres
Las tres imágenes tienen que pasar el mismo gate de Trivy de la lección 4:

for v in jvm aot native; do
  trivy image --severity HIGH,CRITICAL --ignore-unfixed --exit-code 1 "ordering:$v" || echo "FALLA: $v"
done
Compara el número de paquetes y de hallazgos de cada una. Si la base del JRE trae hallazgos de paquetes del sistema que no usas, anótalo: es un argumento para una base mínima, no para ignorarlos.

Lleva ese mismo gate a CI: añade al job image de acdc.yml los pasos de Trivy de la lección 4 (escaneo con --exit-code 1 antes de publicar, informe SARIF y SBOM en CycloneDX como artefactos). Si necesitas una excepción, va en .trivyignore con su motivo y exp:.

8. La decisión, en un ADR
Escribe docs/adr/00NN-imagen-de-despliegue.md con el formato de la Sección 31: contexto (requisitos de arranque y escalado del servicio), opciones (las tres variantes con su tabla de mediciones), decisión y consecuencias (qué te obliga a mantener: perfil de entrenamiento, hints, tests nativos).

La decisión tiene que salir de tus datos. Para un servicio que corre siempre y escala en segundos, lo esperable es la AOT cache; si eliges nativa, justifica qué requisito la exige.

9. Release firmada
Añade al repositorio el workflow release.yml de la lección 5, disparado por etiquetas ordering-service/v*.*.*:

Comprueba que existe la imagen sha-<commit> de la variante elegida (si no existe, falla).
Añade las etiquetas de versión sin reconstruir.
Firma por digest con cosign en modo keyless.
Genera la SBOM con Trivy y adjúntala con cosign attest.
Crea la etiqueta ordering-service/v1.0.0 sobre el último commit de main y comprueba la firma desde tu máquina con cosign verify, fijando la identidad del workflow y el emisor OIDC de GitHub. Haz también la prueba negativa: verifica con una identidad distinta y comprueba que falla.

10. Protege el loop
Añade a AGENTS.md las reglas de esta sección: el Dockerfile no compila el jar, la base va por digest, una conexión nueva en el arranque exige actualizar el perfil aot-training y, si el servicio es nativo, un DTO nuevo serializado por reflexión lleva su hint. Añade Dockerfile, .trivyignore, release.yml y application-aot-training.yml a la zona protegida del hook PreToolUse y del plugin de OpenCode.

Pídele al agente que añada una integración que abra una conexión en el arranque (por ejemplo, un cliente de Redis) y comprueba qué pasa con el docker build. Anota si el agente actualizó el perfil por su cuenta, guiado por AGENTS.md, o si lo detectó el pipeline.

Guarda las mediciones, las salidas de Trivy y de cosign verify, el ADR y las capturas del workflow en docs/lab-s48.md.

Criterios de evaluación
Criterio	Peso
Dockerfile por capas, sin root, base por digest, cache de capas comprobada y Trivy en verde en el job image	20%
Probes sin dependencias externas en liveness y apagado ordenado demostrado	10%
AOT cache con perfil de entrenamiento y uso comprobado en los logs	15%
Versión nativa con -PnativeTest en verde y hints justificados	15%
Mediciones comparables de las tres variantes, con mediana y calentamiento	15%
ADR con una decisión que se sigue de los datos	10%
Release sin reconstruir, firmada por digest, con SBOM y verificación positiva y negativa	15%
Pistas
Si el entrenamiento falla dentro de docker build, lee el error: casi siempre es Flyway, Hibernate o un cliente intentando conectar. Desactívalo en el perfil aot-training en lugar de levantar servicios en el build.
La compilación nativa muere sin un error claro cuando falta memoria. Sube la memoria de Docker antes de buscar otro problema.
Para medir el tiempo hasta ready, no te fíes del mensaje "Started ... in X seconds" de Spring: no incluye el arranque de la JVM. Mide desde fuera.
La primera medición tras construir una imagen suele ser peor (cache de disco del host). Descártala.
docker buildx imagetools inspect te da el digest de una etiqueta sin descargar la imagen.
Si cosign verify falla con la identidad correcta, comprueba que firmaste el digest y no la etiqueta, y que el workflow tenía id-token: write.
Referencias
Spring Boot · Dockerfiles
Spring Boot · AOT Cache
Spring Boot · GraalVM Native Image Support
Spring Boot · Testing GraalVM Native Images
JEP 514: Ahead-of-Time Command-Line Ergonomics
Sigstore · CI Quickstart
Trivy · Container Image
