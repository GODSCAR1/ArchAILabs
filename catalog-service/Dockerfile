# Lab S47 paso 5: imagen por capas. No compila: copia el jar que construyó y verificó la pata de CI (artefacto
# jar-<servicio>) o, en local, el de target/ tras ./mvnw package. Las capas del jar (dependencias abajo, código
# arriba) hacen que un cambio de código solo reconstruya la última. Producción (AOT, Trivy, SBOM): Sección 48.
FROM eclipse-temurin:25-jre-noble AS builder
WORKDIR /builder
COPY target/catalog-service-0.0.1-SNAPSHOT.jar application.jar
RUN java -Djarmode=tools -jar application.jar extract --layers --destination extracted

FROM eclipse-temurin:25-jre-noble
# curl: lo usan los healthchecks de compose.yaml
RUN apt-get update && apt-get install -y --no-install-recommends curl ca-certificates \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 10001 app
WORKDIR /application
COPY --from=builder /builder/extracted/dependencies/ ./
COPY --from=builder /builder/extracted/spring-boot-loader/ ./
COPY --from=builder /builder/extracted/snapshot-dependencies/ ./
COPY --from=builder /builder/extracted/application/ ./
COPY config/catalog-defaults.properties ./config/
USER 10001
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "application.jar"]
