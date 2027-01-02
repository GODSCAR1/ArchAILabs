# Lab S47 paso 5: imagen por capas. No compila: copia el jar que construyó y verificó la pata de CI (artefacto
# jar-<servicio>) o, en local, el de target/ tras ./mvnw package. Las capas del jar (dependencias abajo, código
# arriba) hacen que un cambio de código solo reconstruya la última.
# Lab S48: base fijada por digest en las dos etapas (Dependabot propone el nuevo). Sin curl: el healthcheck de
# compose.yaml usa bash, y cada paquete de más es superficie que Trivy tiene que vigilar.
FROM eclipse-temurin:25-jre-noble@sha256:e1f573688f5faf6da5726c0edc3a52bfd8b160f512532ba3aa5a37a79d5c9ffb AS builder
WORKDIR /builder
COPY target/payments-service-0.0.1-SNAPSHOT.jar application.jar
RUN java -Djarmode=tools -jar application.jar extract --layers --destination extracted

FROM eclipse-temurin:25-jre-noble@sha256:e1f573688f5faf6da5726c0edc3a52bfd8b160f512532ba3aa5a37a79d5c9ffb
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
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "application.jar"]
