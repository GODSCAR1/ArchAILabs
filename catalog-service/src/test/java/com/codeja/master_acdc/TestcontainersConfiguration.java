package com.codeja.master_acdc;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.locks.LockSupport;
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
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.utility.DockerImageName;

@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {
  // Sin Slf4jLogConsumer (lab S24, 2026-12-05): con withReuse(true) cada arranque reproducía el
  // log entero del contenedor, y tras días de uso el arranque tardaba más de 20 minutos. Acotar el
  // log de Docker tampoco sirve: al rotar se pierde la línea que esperan las estrategias de
  // arranque (por ejemplo "waiting for connections" en Mongo) y el contenedor reutilizado ya no
  // arranca. Para depurar un contenedor: docker logs <nombre>.

  // Lab S22 (2026-12-05): un juego de contenedores por worktree y suites en paralelo.
  // - Todos los contenedores llevan la etiqueta acdc.worktree (la raíz del worktree), que entra en
  //   el hash de reutilización: cada worktree reutiliza los suyos, con sus migraciones, sus datos y
  //   sus topics, y la limpieza de una suite no toca los de otro. Raíz y servicios de un mismo
  //   worktree comparten su juego.
  // - Lab S16 (paso 9): las suites de un mismo worktree (el Verify del turno, un IT lanzado a mano)
  //   comparten esos contenedores y se turnan con un bloqueo de archivo del sistema, tomado antes
  //   de crearlos y mantenido hasta salir. Si el proceso muere, el sistema lo libera.
  // - Entre worktrees, ACDC_PARALLEL_SUITES fija cuántas suites corren a la vez (1 si no existe:
  //   en el PC y en CI todo sigue en serie) y ACDC_MIN_FREE_MEMORY_MB, cuánta memoria libre hace
  //   falta para empezar otra (solo Linux, /proc/meminfo; sin la variable no se mira).
  // Limpieza de contenedores de worktrees que ya no existen: scripts/clean-test-containers.sh.
  static final String WORKTREE = worktreeRoot();
  static final Path LOCK_DIR =
      Path.of(System.getProperty("java.io.tmpdir"), "master-acdc-testcontainers");
  static final Path REUSED_CONTAINERS_LOCK_FILE =
      LOCK_DIR.resolve("worktree-" + Integer.toHexString(WORKTREE.hashCode()) + ".lock");
  private static final Logger LOG = LoggerFactory.getLogger(TestcontainersConfiguration.class);
  private static final long SLOT_POLL_NANOS = 2_000_000_000L;
  private static final FileChannel LOCK_CHANNEL = openLockChannel(REUSED_CONTAINERS_LOCK_FILE);
  static final FileLock REUSED_CONTAINERS_LOCK = lockWorktree(LOCK_CHANNEL);
  private static final List<FileChannel> SLOT_CHANNELS = openSlotChannels();
  static final FileLock SUITE_SLOT = takeSuiteSlot();

  private static String worktreeRoot() {
    Path start = Path.of("").toAbsolutePath();
    for (Path dir = start; dir != null; dir = dir.getParent()) {
      if (Files.exists(dir.resolve(".git"))) {
        return dir.toString();
      }
    }
    return start.toString();
  }

  private static FileChannel openLockChannel(Path file) {
    try {
      Files.createDirectories(file.getParent());
      return FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
    } catch (IOException e) {
      throw new UncheckedIOException("No pude abrir " + file, e);
    }
  }

  private static FileLock lockWorktree(FileChannel channel) {
    try {
      FileLock lock = channel.tryLock();
      if (lock != null) {
        return lock;
      }
      LOG.warn(
          "Otra suite de este worktree usa sus contenedores; espero a que termine ({})",
          REUSED_CONTAINERS_LOCK_FILE);
      return channel.lock();
    } catch (IOException e) {
      throw new UncheckedIOException("No pude bloquear " + REUSED_CONTAINERS_LOCK_FILE, e);
    }
  }

  // Los canales de los turnos quedan abiertos mientras dura la JVM, como el del worktree: el turno
  // tomado se libera al salir el proceso.
  private static List<FileChannel> openSlotChannels() {
    int slots = (int) Math.max(1, envNumber("ACDC_PARALLEL_SUITES", 1));
    List<FileChannel> channels = new ArrayList<>(slots);
    for (int slot = 0; slot < slots; slot++) {
      channels.add(openLockChannel(LOCK_DIR.resolve("slot-" + slot + ".lock")));
    }
    return List.copyOf(channels);
  }

  private static FileLock takeSuiteSlot() {
    long minFreeMb = envNumber("ACDC_MIN_FREE_MEMORY_MB", 0);
    Optional<FileLock> lock = freeSlot(minFreeMb);
    if (lock.isEmpty()) {
      LOG.warn(
          "Hay {} suite(s) de integración en marcha o menos de {} MB libres; espero turno ({})",
          SLOT_CHANNELS.size(),
          minFreeMb,
          LOCK_DIR);
    }
    while (lock.isEmpty()) {
      LockSupport.parkNanos(SLOT_POLL_NANOS);
      lock = freeSlot(minFreeMb);
    }
    return lock.get();
  }

  private static Optional<FileLock> freeSlot(long minFreeMb) {
    if (freeMemoryMb() < minFreeMb) {
      return Optional.empty();
    }
    // Perezoso: se detiene en el primer turno libre, sin tocar los demás.
    return SLOT_CHANNELS.stream()
        .map(TestcontainersConfiguration::tryLock)
        .flatMap(Optional::stream)
        .findFirst();
  }

  private static Optional<FileLock> tryLock(FileChannel channel) {
    try {
      return Optional.ofNullable(channel.tryLock());
    } catch (OverlappingFileLockException e) {
      return Optional.empty();
    } catch (IOException e) {
      throw new UncheckedIOException("No pude tomar un turno de " + LOCK_DIR, e);
    }
  }

  private static long envNumber(String name, long fallback) {
    String value = System.getenv(name);
    if (value == null || value.isBlank()) {
      return fallback;
    }
    try {
      return Long.parseLong(value.trim());
    } catch (NumberFormatException e) {
      throw new IllegalStateException(name + " no es un número: " + value, e);
    }
  }

  private static long freeMemoryMb() {
    Path meminfo = Path.of("/proc/meminfo");
    if (!Files.isReadable(meminfo)) {
      return Long.MAX_VALUE;
    }
    try {
      for (String line : Files.readAllLines(meminfo)) {
        if (line.startsWith("MemAvailable:")) {
          return Long.parseLong(line.replaceAll("\\D", "")) / 1024;
        }
      }
      return Long.MAX_VALUE;
    } catch (IOException e) {
      throw new UncheckedIOException("No pude leer " + meminfo, e);
    }
  }

  @Bean
  @ServiceConnection
  MongoDBContainer mongoContainer() {
    return new MongoDBContainer(DockerImageName.parse("mongo:8"))
        .withReplicaSet()
        .withLabel("acdc.worktree", WORKTREE)
        .withReuse(true);
  }

  @Bean
  @ServiceConnection(name = "redis")
  GenericContainer<?> redis() {
    return new GenericContainer<>(DockerImageName.parse("redis:8-alpine"))
        .withExposedPorts(6379)
        .withLabel("acdc.worktree", WORKTREE)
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
        .withLabel("acdc.worktree", WORKTREE)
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
        .withLabel("acdc.worktree", WORKTREE)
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
