package com.codeja.master_acdc.inventory.infrastructure.config;

import com.codeja.master_acdc.inventory.application.ReleaseCheckoutStockService;
import com.codeja.master_acdc.inventory.application.ReserveCheckoutStockService;
import com.codeja.master_acdc.inventory.application.port.ReleaseCheckoutStockUseCase;
import com.codeja.master_acdc.inventory.application.port.ReserveCheckoutStockUseCase;
import com.codeja.master_acdc.inventory.infrastructure.adapters.in.messaging.InventoryCheckoutCommandListener;
import com.codeja.master_acdc.inventory.infrastructure.adapters.in.messaging.InventoryCheckoutFailureHandling;
import com.codeja.master_acdc.inventory.infrastructure.adapters.in.messaging.InventoryCheckoutMessage;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging.InventoryCheckoutDeadLetters;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging.InventoryCheckoutKafkaRelay;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.messaging.ScheduledInventoryCheckoutRelay;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence.CheckoutReplyOutboxAdapter;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence.InventoryOutboxPendingCount;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence.StockRepositoryAdapter;
import com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence.StockReservationRepositoryAdapter;
import com.codeja.master_acdc.inventory.infrastructure.tracing.TraceContext;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import java.util.function.LongSupplier;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.MicrometerConsumerListener;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.support.serializer.ErrorHandlingDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Participante de Inventario del checkout (ADR 0021). Declara los comandos y su DLT; el topic de
 * respuestas pertenece al futuro orquestador y solo lo crean los tests. Los casos de uso se
 * envuelven en {@link TransactionTemplate}; aquí no hay lógica de negocio.
 */
@Configuration
public class InventoryCheckoutConfiguration {
  public static final String COMMANDS_TOPIC = "inventory.checkout-commands";
  public static final String COMMANDS_DLT = COMMANDS_TOPIC + "-dlt";
  public static final String REPLIES_TOPIC = "ordering.checkout-replies";
  static final int PARTITIONS = 6;

  @Bean
  NewTopic inventoryCheckoutCommandsTopic() {
    return TopicBuilder.name(COMMANDS_TOPIC)
        .partitions(PARTITIONS)
        .replicas(1)
        .config(TopicConfig.RETENTION_MS_CONFIG, "604800000")
        .config(TopicConfig.RETENTION_BYTES_CONFIG, "-1")
        .config(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_DELETE)
        .build();
  }

  @Bean
  NewTopic inventoryCheckoutCommandsDlt() {
    return TopicBuilder.name(COMMANDS_DLT)
        .partitions(PARTITIONS)
        .replicas(1)
        .config(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_DELETE)
        .build();
  }

  @Bean
  public StockReservationRepositoryAdapter stockReservationRepository(JdbcTemplate jdbc) {
    return new StockReservationRepositoryAdapter(jdbc);
  }

  @Bean
  public CheckoutReplyOutboxAdapter checkoutReplyOutbox(
      JdbcTemplate jdbc, Clock clock, TraceContext trace) {
    return new CheckoutReplyOutboxAdapter(jdbc, clock, trace);
  }

  /** Contribución local del único gauge de pendientes (ensamblada en Pedidos). */
  @Bean("inventoryOutboxPending")
  public LongSupplier inventoryOutboxPending(JdbcTemplate jdbc) {
    return new InventoryOutboxPendingCount(jdbc);
  }

  @Bean
  public ReserveCheckoutStockUseCase reserveCheckoutStockUseCase(
      StockReservationRepositoryAdapter reservations,
      StockRepositoryAdapter stock,
      CheckoutReplyOutboxAdapter replies,
      PlatformTransactionManager manager) {
    ReserveCheckoutStockService service =
        new ReserveCheckoutStockService(reservations, stock, replies);
    TransactionTemplate transactions = new TransactionTemplate(manager);
    return command -> transactions.execute(status -> service.reserve(command));
  }

  @Bean
  public ReleaseCheckoutStockUseCase releaseCheckoutStockUseCase(
      StockReservationRepositoryAdapter reservations,
      StockRepositoryAdapter stock,
      CheckoutReplyOutboxAdapter replies,
      PlatformTransactionManager manager) {
    ReleaseCheckoutStockService service =
        new ReleaseCheckoutStockService(reservations, stock, replies);
    TransactionTemplate transactions = new TransactionTemplate(manager);
    return command -> transactions.execute(status -> service.release(command));
  }

  @Bean
  public InventoryCheckoutCommandListener inventoryCheckoutCommandListener(
      ReserveCheckoutStockUseCase reserve, ReleaseCheckoutStockUseCase release) {
    return new InventoryCheckoutCommandListener(reserve, release);
  }

  @Bean(destroyMethod = "close")
  public InventoryCheckoutFailureHandling inventoryCheckoutFailureHandling() {
    return new InventoryCheckoutFailureHandling();
  }

  @Bean
  public ConcurrentKafkaListenerContainerFactory<String, InventoryCheckoutMessage>
      inventoryCheckoutContainerFactory(
          KafkaProperties kafkaProperties,
          KafkaConnectionDetails connectionDetails,
          InventoryCheckoutFailureHandling handling,
          ObservationRegistry observations,
          MeterRegistry meterRegistry) {
    ConcurrentKafkaListenerContainerFactory<String, InventoryCheckoutMessage> factory =
        new ConcurrentKafkaListenerContainerFactory<>();
    factory.setConsumerFactory(consumerFactory(kafkaProperties, connectionDetails, meterRegistry));
    factory.getContainerProperties().setObservationRegistry(observations);
    factory.getContainerProperties().setObservationEnabled(true);
    factory.setCommonErrorHandler(
        handling.errorHandler(
            InventoryCheckoutDeadLetters.recoverer(
                connectionDetails.getBootstrapServers(), observations)));
    factory.getContainerProperties().setConsumerRebalanceListener(handling);
    return factory;
  }

  private static ConsumerFactory<String, InventoryCheckoutMessage> consumerFactory(
      KafkaProperties kafkaProperties,
      KafkaConnectionDetails connectionDetails,
      MeterRegistry meterRegistry) {
    Map<String, Object> config = new HashMap<>(kafkaProperties.buildConsumerProperties());
    config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, connectionDetails.getBootstrapServers());
    config.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    config.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ErrorHandlingDeserializer.class);
    config.put(
        ErrorHandlingDeserializer.VALUE_DESERIALIZER_CLASS,
        JacksonJsonDeserializer.class.getName());
    config.put(
        JacksonJsonDeserializer.VALUE_DEFAULT_TYPE, InventoryCheckoutMessage.class.getName());
    config.put(JacksonJsonDeserializer.USE_TYPE_INFO_HEADERS, false);
    DefaultKafkaConsumerFactory<String, InventoryCheckoutMessage> factory =
        new DefaultKafkaConsumerFactory<>(config);
    factory.addListener(new MicrometerConsumerListener<>(meterRegistry));
    return factory;
  }

  @Bean
  public ProducerFactory<Object, Object> inventoryCheckoutProducerFactory(
      KafkaProperties kafkaProperties, KafkaConnectionDetails connectionDetails) {
    Map<String, Object> config = new HashMap<>(kafkaProperties.buildProducerProperties());
    config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, connectionDetails.getBootstrapServers());
    config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JacksonJsonSerializer.class);
    return new DefaultKafkaProducerFactory<>(config);
  }

  @Bean
  public InventoryCheckoutKafkaRelay inventoryCheckoutKafkaRelay(
      JdbcTemplate jdbc,
      PlatformTransactionManager manager,
      @Qualifier("inventoryCheckoutProducerFactory") ProducerFactory<Object, Object> producerFactory,
      TraceContext trace) {
    return new InventoryCheckoutKafkaRelay(
        jdbc, new TransactionTemplate(manager), producerFactory, REPLIES_TOPIC, trace);
  }

  @Bean
  public ScheduledInventoryCheckoutRelay scheduledInventoryCheckoutRelay(
      InventoryCheckoutKafkaRelay relay) {
    return new ScheduledInventoryCheckoutRelay(relay::publishPending);
  }
}
