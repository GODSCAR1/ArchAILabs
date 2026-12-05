package com.codeja.master_acdc;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {
  // Lab S22 (2026-12-05): una base PostgreSQL por worktree. Con dos worktrees en paralelo, cada
  // rama puede llevar migraciones distintas (la V18 en una y no en la otra) y una base compartida
  // rompía SchemaIT y la guarda de limpieza de la rama que no la tiene. La etiqueta entra en el hash
  // de reutilización: cada worktree reutiliza su propia base. Kafka, Mongo, Redis y WireMock se
  // siguen compartiendo, y el bloqueo de abajo sigue ordenando las suites de todos los worktrees.
  static final String WORKTREE = worktreeRoot();

  static final Path REUSED_CONTAINERS_LOCK_FILE =
      Path.of(System.getProperty("java.io.tmpdir"), "master-acdc-testcontainers.lock");
  private static final Logger LOG = LoggerFactory.getLogger(TestcontainersConfiguration.class);
  private static final FileChannel LOCK_CHANNEL = openLockChannel();
  static final FileLock REUSED_CONTAINERS_LOCK = lockReusedContainers(LOCK_CHANNEL);

  private static String worktreeRoot() {
    Path start = Path.of("").toAbsolutePath();
    for (Path dir = start; dir != null; dir = dir.getParent()) {
      if (Files.exists(dir.resolve(".git"))) {
        return dir.toString();
      }
    }
    return start.toString();
  }

  private static FileChannel openLockChannel() {
    try {
      return FileChannel.open(
          REUSED_CONTAINERS_LOCK_FILE, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
    } catch (IOException e) {
      throw new UncheckedIOException("No pude abrir " + REUSED_CONTAINERS_LOCK_FILE, e);
    }
  }

  private static FileLock lockReusedContainers(FileChannel channel) {
    try {
      FileLock lock = channel.tryLock();
      if (lock != null) {
        return lock;
      }
      LOG.warn(
          "Otra suite usa los contenedores; espero a que termine ({})",
          REUSED_CONTAINERS_LOCK_FILE);
      return channel.lock();
    } catch (IOException e) {
      throw new UncheckedIOException("No pude bloquear " + REUSED_CONTAINERS_LOCK_FILE, e);
    }
  }

  @Bean
  @ServiceConnection
  PostgreSQLContainer<?> postgres() {
    return new PostgreSQLContainer<>("postgres:17-alpine")
        .withLabel("acdc.worktree", WORKTREE)
        .withReuse(true);
  }

  @Bean
  GenericContainer<?> wiremock() {
    return new GenericContainer<>(DockerImageName.parse("wiremock/wiremock:3.13.1"))
        .withExposedPorts(8080)
        .withReuse(true);
  }

  @Bean
  DynamicPropertyRegistrar orderingUrl(@Qualifier("wiremock") GenericContainer<?> wiremock) {
    return registry ->
        registry.add(
            "shop.services.ordering",
            () -> "http://" + wiremock.getHost() + ":" + wiremock.getMappedPort(8080));
  }
}
