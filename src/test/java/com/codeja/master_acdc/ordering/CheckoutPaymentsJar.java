package com.codeja.master_acdc.ordering;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

/**
 * Guarda y lanzamiento del JAR de Pagos: exige el artefacto ejecutable y su {@code .original}
 * dentro de {@code payments-service/target}, con el empaquetado posterior a {@code src/main} y al
 * POM, y construye una lista fija de argumentos sin shell ni interpolación.
 */
final class CheckoutPaymentsJar {
  static final String JAR_NAME = "payments-service-0.0.1-SNAPSHOT.jar";
  static final String ORIGINAL_NAME = JAR_NAME + ".original";
  private static final String PREPARE_COMMAND =
      "(cd payments-service && bash ./mvnw -B clean package -DskipTests)";

  private CheckoutPaymentsJar() {}

  static List<String> launchCommand(Path java, Path jar) {
    return List.of(java.toString(), "-jar", jar.toString());
  }

  static Path javaExecutable(Path javaHome) {
    Path java = javaHome.resolve("bin").resolve("java").toAbsolutePath().normalize();
    if (!Files.isRegularFile(java) || !Files.isExecutable(java)) {
      throw new IllegalStateException("No encuentro un java ejecutable en " + java);
    }
    return java;
  }

  static Path validated(Path repositoryRoot) {
    Path service =
        realPath(repositoryRoot.toAbsolutePath().normalize().resolve("payments-service"));
    Path target = service.resolve("target");
    if (!Files.isDirectory(target)) {
      throw stale(target.resolve(JAR_NAME), "no existe payments-service/target", null);
    }
    Path realTarget = inside(service, target);
    Path jar = required(realTarget, JAR_NAME, "el JAR ejecutable");
    Path original = required(realTarget, ORIGINAL_NAME, "su .jar.original");
    // El repackage de Spring Boot fija el mtime del JAR ejecutable en 1980-02-01 (build
    // reproducible); el instante real del empaquetado solo queda en el .original.
    if (modified(original).isBefore(newestInput(service))) {
      throw stale(jar, "su .jar.original es anterior a src/main o al pom", null);
    }
    return jar;
  }

  static Path inside(Path base, Path candidate) {
    Path realBase = realPath(base);
    Path realCandidate = realPath(candidate);
    if (!realCandidate.startsWith(realBase)) {
      throw new IllegalStateException("Ruta fuera de " + realBase + ": " + realCandidate);
    }
    return realCandidate;
  }

  private static Path required(Path target, String name, String label) {
    Path artifact = target.resolve(name);
    if (!Files.isRegularFile(artifact) || !Files.isReadable(artifact)) {
      throw stale(artifact, label + " no existe o no es legible", null);
    }
    return inside(target, artifact);
  }

  private static Instant newestInput(Path service) {
    Path sources = service.resolve("src").resolve("main");
    if (!Files.isDirectory(sources)) {
      throw stale(service.resolve("target").resolve(JAR_NAME), "no puedo leer src/main", null);
    }
    Instant newest = modified(service.resolve("pom.xml"));
    try (var files = Files.walk(sources)) {
      for (Path file : files.filter(Files::isRegularFile).toList()) {
        Instant changed = modified(file);
        if (changed.isAfter(newest)) {
          newest = changed;
        }
      }
    } catch (IOException failure) {
      throw stale(service.resolve("target").resolve(JAR_NAME), "no puedo leer src/main", failure);
    }
    return newest;
  }

  private static Instant modified(Path file) {
    try {
      return Files.getLastModifiedTime(file).toInstant();
    } catch (IOException failure) {
      throw stale(file, "no puedo leer su fecha de modificación", failure);
    }
  }

  private static IllegalStateException stale(Path jar, String reason, IOException cause) {
    IllegalStateException stale =
        new IllegalStateException(
            "payments-service JAR ausente/obsoleto ("
                + reason
                + "); empaqueta el estado actual antes de los IT. JAR: "
                + jar
                + ". Comando: "
                + PREPARE_COMMAND);
    if (cause != null) {
      stale.initCause(cause);
    }
    return stale;
  }

  private static Path realPath(Path path) {
    try {
      return path.toRealPath();
    } catch (IOException failure) {
      throw new IllegalStateException("No pude resolver la ruta real de " + path, failure);
    }
  }
}
