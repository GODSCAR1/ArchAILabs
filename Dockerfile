# Lab S47 paso 5: imagen por capas. No compila: copia el jar que construyó y verificó la pata de CI (artefacto
# jar-<servicio>) o, en local, el de target/ tras ./mvnw package. Las capas del jar (dependencias abajo, código
# arriba) hacen que un cambio de código solo reconstruya la última.
# Lab S48: base fijada por digest en las dos etapas (Dependabot propone el nuevo). Sin curl: el healthcheck de
# compose.yaml usa bash, y cada paquete de más es superficie que Trivy tiene que vigilar.
FROM eclipse-temurin:25-jre-noble@sha256:e1f573688f5faf6da5726c0edc3a52bfd8b160f512532ba3aa5a37a79d5c9ffb AS builder
WORKDIR /builder
COPY target/master-acdc-0.0.1-SNAPSHOT.jar application.jar
RUN java -Djarmode=tools -jar application.jar extract --layers --destination extracted

FROM eclipse-temurin:25-jre-noble@sha256:e1f573688f5faf6da5726c0edc3a52bfd8b160f512532ba3aa5a37a79d5c9ffb AS jvm
# login y passwd: CVE-2026-150246 (alto), con arreglo en Ubuntu que este digest aún no trae. Quitar el apt-get cuando
# un digest nuevo lo incluya (Trivy en verde sin él).
RUN apt-get update && apt-get install -y --no-install-recommends --only-upgrade login passwd \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 app \
    && useradd --uid 10001 --gid app --no-create-home --shell /usr/sbin/nologin app
WORKDIR /application
COPY --from=builder /builder/extracted/dependencies/ ./
COPY --from=builder /builder/extracted/spring-boot-loader/ ./
COPY --from=builder /builder/extracted/snapshot-dependencies/ ./
COPY --from=builder /builder/extracted/application/ ./
USER 10001
# G1 explícito, también en el entrenamiento: con menos de 1792 MB o una CPU la JVM elige Serial con un heap inicial
# mínimo, no le caben los objetos archivados de la AOT cache y termina con error (no sigue sin cache). Ver lab-s48.md.
ENTRYPOINT ["java", "-XX:+UseG1GC", "-XX:MaxRAMPercentage=75", "-jar", "application.jar"]

# Lab S48 paso 4: AOT cache (JEP 483, 514 y 515). Es la imagen que se despliega; la variante sin cache sale con
# docker build --target jvm. El entrenamiento arranca el contexto con el mismo JRE y el mismo classpath que
# producción y sale antes de abrir el puerto. Va al final: cambia en cada versión y no invalida las dependencias.
FROM jvm AS aot
USER root
RUN openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out /tmp/aot-training.pem 2> /dev/null \
    && java -XX:+UseG1GC -XX:AOTCacheOutput=app.aot -Dspring.context.exit=onRefresh \
        -Dspring.profiles.active=aot-training -jar application.jar \
    && test -s app.aot \
    && rm -rf /tmp/*
USER 10001
ENTRYPOINT ["java", "-XX:+UseG1GC", "-XX:AOTCache=app.aot", "-XX:MaxRAMPercentage=75", "-jar", "application.jar"]
