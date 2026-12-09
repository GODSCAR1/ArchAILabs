package com.codeja.master_acdc.ordering;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CheckoutPaymentsParticipantTest {
  private static final Instant NOW = Instant.parse("2026-12-07T10:00:00Z");
  private static final Instant REPRODUCIBLE_JAR = Instant.parse("1980-02-01T00:00:00Z");

  @TempDir Path repository;

  @Test
  @DisplayName("Sin JAR ejecutable falla antes de arrancar el proceso")
  void should_fail_when_the_jar_is_missing() throws IOException {
    Files.createDirectories(service().resolve("target"));
    Files.createDirectories(source());

    assertThatThrownBy(() -> CheckoutPaymentsJar.validated(repository))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("JAR ausente/obsoleto")
        .hasMessageContaining("clean package");
  }

  @Test
  @DisplayName("Sin .jar.original falla antes de arrancar el proceso")
  void should_fail_when_the_original_jar_is_missing() throws IOException {
    write(jar(), REPRODUCIBLE_JAR);
    write(pom(), NOW.minusSeconds(7200));
    write(source().resolve("App.java"), NOW.minusSeconds(7200));

    assertThatThrownBy(() -> CheckoutPaymentsJar.validated(repository))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("JAR ausente/obsoleto")
        .hasMessageContaining(".jar.original");
  }

  @Test
  @DisplayName("Una fuente posterior al .original lo invalida")
  void should_fail_when_a_source_is_newer_than_the_original() throws IOException {
    write(jar(), REPRODUCIBLE_JAR);
    write(original(), NOW.minusSeconds(3600));
    write(pom(), NOW.minusSeconds(7200));
    write(source().resolve("App.java"), NOW);

    assertThatThrownBy(() -> CheckoutPaymentsJar.validated(repository))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("JAR ausente/obsoleto");
  }

  @Test
  @DisplayName("Un recurso posterior al .original lo invalida")
  void should_fail_when_a_resource_is_newer_than_the_original() throws IOException {
    write(jar(), REPRODUCIBLE_JAR);
    write(original(), NOW.minusSeconds(3600));
    write(pom(), NOW.minusSeconds(7200));
    write(service().resolve("src/main/resources/application.properties"), NOW);

    assertThatThrownBy(() -> CheckoutPaymentsJar.validated(repository))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("JAR ausente/obsoleto");
  }

  @Test
  @DisplayName("Un POM posterior al .original lo invalida")
  void should_fail_when_the_pom_is_newer_than_the_original() throws IOException {
    write(jar(), REPRODUCIBLE_JAR);
    write(original(), NOW.minusSeconds(3600));
    Files.createDirectories(source());
    write(pom(), NOW);

    assertThatThrownBy(() -> CheckoutPaymentsJar.validated(repository))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("JAR ausente/obsoleto");
  }

  @Test
  @DisplayName("Un JAR en fecha reproducible se acepta si su .original es reciente")
  void should_accept_the_jar_when_the_original_is_current() throws IOException {
    write(jar(), REPRODUCIBLE_JAR);
    write(original(), NOW);
    write(pom(), NOW.minusSeconds(7200));
    write(source().resolve("App.java"), NOW.minusSeconds(7200));

    assertThat(CheckoutPaymentsJar.validated(repository)).isEqualTo(jar().toRealPath());
    assertThat(Files.getLastModifiedTime(jar()).toInstant()).isEqualTo(REPRODUCIBLE_JAR);
  }

  @Test
  @DisplayName("Una ruta que escapa de la base se rechaza")
  void should_fail_when_the_jar_escapes_its_base() throws IOException {
    Path base = Files.createDirectories(service().resolve("target"));
    Path outside = write(repository.resolve("otro.jar"), NOW);

    assertThatThrownBy(() -> CheckoutPaymentsJar.inside(base, outside))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Ruta fuera");
  }

  @Test
  @DisplayName("El proceso recibe java, -jar y la ruta validada")
  void should_build_three_fixed_arguments_when_the_jar_is_validated() throws IOException {
    Path java = javaExecutable();

    assertThat(CheckoutPaymentsJar.launchCommand(java, jar()))
        .containsExactly(java.toString(), "-jar", jar().toString());
  }

  private Path service() {
    return repository.resolve("payments-service");
  }

  private Path pom() {
    return service().resolve("pom.xml");
  }

  private Path source() {
    return service().resolve("src/main/java");
  }

  private Path jar() {
    return service().resolve("target").resolve(CheckoutPaymentsJar.JAR_NAME);
  }

  private Path original() {
    return service().resolve("target").resolve(CheckoutPaymentsJar.ORIGINAL_NAME);
  }

  private Path javaExecutable() throws IOException {
    Path java = repository.resolve("jdk").resolve("bin").resolve("java");
    Files.createDirectories(java.getParent());
    Files.createFile(java);
    assertThat(java.toFile().setExecutable(true)).isTrue();
    return java;
  }

  private static Path write(Path file, Instant modified) throws IOException {
    Files.createDirectories(file.getParent());
    Files.writeString(file, "contenido");
    Files.setLastModifiedTime(file, FileTime.from(modified));
    return file;
  }
}
