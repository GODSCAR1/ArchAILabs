package com.codeja.master_acdc;

import com.github.dockerjava.api.command.CreateContainerCmd;
import com.github.dockerjava.api.model.LogConfig;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.function.Consumer;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.output.Slf4jLogConsumer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {
  // Los contenedores se reutilizan entre ejecuciones (withReuse) y cada arranque reproduce su log
  // entero con el Slf4jLogConsumer: tras días de uso, el arranque tardaba más de 20 minutos
  // (lab S24, 2026-12-05). Docker conserva como mucho 1 MB de log por contenedor, así que la
  // reproducción queda acotada y los logs recientes siguen disponibles para depurar.
  private static final Consumer<CreateContainerCmd> BOUNDED_LOGS =
      cmd ->
          cmd.getHostConfig()
              .withLogConfig(
                  new LogConfig(
                      LogConfig.LoggingType.JSON_FILE, Map.of("max-size", "1m", "max-file", "1")));

  // Lab S16 (paso 9): con withReuse(true), las suites de procesos distintos (el Verify del
  // plugin al terminar el turno, el del agente en segundo plano, otro worktree) comparten estos
  // contenedores y la limpieza de una borra los datos de la otra. @ResourceLock solo ordena dentro
  // de una JVM: cada JVM toma este bloqueo del sistema antes de crear los contenedores y lo
  // mantiene hasta salir, así una segunda suite espera en lugar de pisar a la primera. Si el
  // proceso muere, el sistema operativo libera el bloqueo.
  static final Path REUSED_CONTAINERS_LOCK_FILE =
      Path.of(System.getProperty("java.io.tmpdir"), "master-acdc-testcontainers.lock");
  private static final Logger LOG = LoggerFactory.getLogger(TestcontainersConfiguration.class);
  private static final FileChannel LOCK_CHANNEL = openLockChannel();
  static final FileLock REUSED_CONTAINERS_LOCK = lockReusedContainers(LOCK_CHANNEL);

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
          "Otra suite de integración usa los contenedores reutilizados; espero a que termine ({})",
          REUSED_CONTAINERS_LOCK_FILE);
      return channel.lock();
    } catch (IOException e) {
      throw new UncheckedIOException("No pude bloquear " + REUSED_CONTAINERS_LOCK_FILE, e);
    }
  }

  @Bean
  @ServiceConnection
  MongoDBContainer mongoContainer() {
    return new MongoDBContainer(DockerImageName.parse("mongo:8"))
        .withReplicaSet()
        .withLogConsumer(new Slf4jLogConsumer(LoggerFactory.getLogger("container.mongo")))
        .withCreateContainerCmdModifier(BOUNDED_LOGS)
        .withReuse(true);
  }

  @Bean
  @ServiceConnection(name = "redis")
  GenericContainer<?> redis() {
    return new GenericContainer<>(DockerImageName.parse("redis:8-alpine"))
        .withExposedPorts(6379)
        .withLogConsumer(new Slf4jLogConsumer(LoggerFactory.getLogger("container.redis")))
        .withCreateContainerCmdModifier(BOUNDED_LOGS)
        .withReuse(true);
  }

  // Lab S24 (docs/events.md): Kafka real para los consumidores y sus DLT. Misma imagen y misma
  // configuración que compose.yaml y que la raíz (sin autocreación de topics); comparte
  // reutilización y bloqueo con el resto.
  @Bean
  @ServiceConnection
  KafkaContainer kafka() {
    return new KafkaContainer(DockerImageName.parse("apache/kafka:4.2.1"))
        .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "false")
        .withLogConsumer(new Slf4jLogConsumer(LoggerFactory.getLogger("container.kafka")))
        .withCreateContainerCmdModifier(BOUNDED_LOGS)
        .withReuse(true);
  }

  // Lab S24: los topics los declara su productor (ordering-service e Inventario, en la raíz). Aquí
  // no hay productor: se declaran con su misma configuración antes de que arranquen los listeners.
  // Sin ellos, un broker con autocreación los crea con una partición y los mensajes de las otras
  // cinco no llegan al consumidor hasta que refresca sus metadatos (5 minutos).
  @Bean
  NewTopic orderEventsTopic() {
    return TopicBuilder.name("ordering.order-events")
        .partitions(6)
        .replicas(1)
        .config(TopicConfig.RETENTION_MS_CONFIG, "-1")
        .config(TopicConfig.RETENTION_BYTES_CONFIG, "-1")
        .config(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_DELETE)
        .build();
  }

  @Bean
  NewTopic stockLevelsTopic() {
    return TopicBuilder.name("inventory.stock-levels")
        .partitions(6)
        .replicas(1)
        .config(TopicConfig.RETENTION_MS_CONFIG, "-1")
        .config(TopicConfig.RETENTION_BYTES_CONFIG, "-1")
        .config(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_COMPACT)
        .build();
  }

  @Bean
  GenericContainer<?> wiremock() {
    return new GenericContainer<>(DockerImageName.parse("wiremock/wiremock:3.13.1"))
        .withExposedPorts(8080)
        .withLogConsumer(new Slf4jLogConsumer(LoggerFactory.getLogger("container.wiremock")))
        .withCreateContainerCmdModifier(BOUNDED_LOGS)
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
