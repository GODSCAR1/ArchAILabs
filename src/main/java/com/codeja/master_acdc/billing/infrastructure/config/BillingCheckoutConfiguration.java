package com.codeja.master_acdc.billing.infrastructure.config;

import com.codeja.master_acdc.billing.application.IssueInvoiceService;
import com.codeja.master_acdc.billing.application.port.IssueInvoiceUseCase;
import com.codeja.master_acdc.billing.infrastructure.adapters.in.messaging.BillingCheckoutFailureHandling;
import com.codeja.master_acdc.billing.infrastructure.adapters.in.messaging.BillingCheckoutMessage;
import com.codeja.master_acdc.billing.infrastructure.adapters.in.messaging.BillingCommandListener;
import com.codeja.master_acdc.billing.infrastructure.adapters.out.messaging.BillingCheckoutDeadLetters;
import com.codeja.master_acdc.billing.infrastructure.adapters.out.messaging.BillingCheckoutKafkaRelay;
import com.codeja.master_acdc.billing.infrastructure.adapters.out.messaging.ScheduledBillingCheckoutRelay;
import com.codeja.master_acdc.billing.infrastructure.adapters.out.persistence.BillingOutboxPendingCount;
import com.codeja.master_acdc.billing.infrastructure.adapters.out.persistence.BillingReplyOutboxAdapter;
import com.codeja.master_acdc.billing.infrastructure.adapters.out.persistence.InvoiceRepositoryAdapter;
import com.codeja.master_acdc.billing.infrastructure.tracing.TraceContext;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.tracing.Tracer;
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
 * Participante de Facturación del checkout (ADR 0022). Declara comandos y su DLT; el topic de
 * respuestas pertenece a Pedidos y solo lo declara el orquestador. Los casos de uso se envuelven en
 * {@link TransactionTemplate}; aquí no hay lógica de negocio.
 */
@Configuration
public class BillingCheckoutConfiguration {
  public static final String COMMANDS_TOPIC = "billing.checkout-commands";
  public static final String COMMANDS_DLT = COMMANDS_TOPIC + "-dlt";
  public static final String REPLIES_TOPIC = "ordering.checkout-replies";
  static final int PARTITIONS = 6;

  @Bean
  NewTopic billingCheckoutCommandsTopic() {
    return TopicBuilder.name(COMMANDS_TOPIC)
        .partitions(PARTITIONS)
        .replicas(1)
        .config(TopicConfig.RETENTION_MS_CONFIG, "604800000")
        .config(TopicConfig.RETENTION_BYTES_CONFIG, "-1")
        .config(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_DELETE)
        .build();
  }

  @Bean
  NewTopic billingCheckoutCommandsDlt() {
    return TopicBuilder.name(COMMANDS_DLT)
        .partitions(PARTITIONS)
        .replicas(1)
        .config(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_DELETE)
        .build();
  }

  @Bean
  public InvoiceRepositoryAdapter invoiceRepository(JdbcTemplate jdbc) {
    return new InvoiceRepositoryAdapter(jdbc);
  }

  @Bean
  public TraceContext billingTraceContext(Tracer tracer, ObservationRegistry observations) {
    return new TraceContext(tracer, observations);
  }

  @Bean
  public BillingReplyOutboxAdapter billingReplyOutbox(
      JdbcTemplate jdbc, Clock clock, TraceContext trace) {
    return new BillingReplyOutboxAdapter(jdbc, clock, trace);
  }

  /** Contribución local del único gauge de pendientes (ensamblada en Pedidos). */
  @Bean("billingOutboxPending")
  public LongSupplier billingOutboxPending(JdbcTemplate jdbc) {
    return new BillingOutboxPendingCount(jdbc);
  }

  @Bean
  public IssueInvoiceUseCase issueInvoiceUseCase(
      InvoiceRepositoryAdapter invoices,
      BillingReplyOutboxAdapter replies,
      Clock clock,
      PlatformTransactionManager manager) {
    IssueInvoiceService service = new IssueInvoiceService(invoices, replies, clock);
    TransactionTemplate transactions = new TransactionTemplate(manager);
    return command -> transactions.execute(status -> service.issue(command));
  }

  @Bean
  public BillingCommandListener billingCommandListener(IssueInvoiceUseCase issueInvoice) {
    return new BillingCommandListener(issueInvoice);
  }

  @Bean(destroyMethod = "close")
  public BillingCheckoutFailureHandling billingCheckoutFailureHandling() {
    return new BillingCheckoutFailureHandling();
  }

  @Bean
  public ConcurrentKafkaListenerContainerFactory<String, BillingCheckoutMessage>
      billingCheckoutContainerFactory(
          KafkaProperties kafkaProperties,
          KafkaConnectionDetails connectionDetails,
          BillingCheckoutFailureHandling handling,
          ObservationRegistry observations,
          MeterRegistry meterRegistry) {
    ConcurrentKafkaListenerContainerFactory<String, BillingCheckoutMessage> factory =
        new ConcurrentKafkaListenerContainerFactory<>();
    factory.setConsumerFactory(consumerFactory(kafkaProperties, connectionDetails, meterRegistry));
    factory.getContainerProperties().setObservationRegistry(observations);
    factory.getContainerProperties().setObservationEnabled(true);
    factory.setCommonErrorHandler(
        handling.errorHandler(
            BillingCheckoutDeadLetters.recoverer(
                connectionDetails.getBootstrapServers(), observations)));
    factory.getContainerProperties().setConsumerRebalanceListener(handling);
    return factory;
  }

  private static ConsumerFactory<String, BillingCheckoutMessage> consumerFactory(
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
    config.put(JacksonJsonDeserializer.VALUE_DEFAULT_TYPE, BillingCheckoutMessage.class.getName());
    config.put(JacksonJsonDeserializer.USE_TYPE_INFO_HEADERS, false);
    DefaultKafkaConsumerFactory<String, BillingCheckoutMessage> factory =
        new DefaultKafkaConsumerFactory<>(config);
    factory.addListener(new MicrometerConsumerListener<>(meterRegistry));
    return factory;
  }

  @Bean
  public ProducerFactory<Object, Object> billingCheckoutProducerFactory(
      KafkaProperties kafkaProperties, KafkaConnectionDetails connectionDetails) {
    Map<String, Object> config = new HashMap<>(kafkaProperties.buildProducerProperties());
    config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, connectionDetails.getBootstrapServers());
    config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JacksonJsonSerializer.class);
    return new DefaultKafkaProducerFactory<>(config);
  }

  @Bean
  public BillingCheckoutKafkaRelay billingCheckoutKafkaRelay(
      JdbcTemplate jdbc,
      PlatformTransactionManager manager,
      @Qualifier("billingCheckoutProducerFactory") ProducerFactory<Object, Object> producerFactory,
      TraceContext trace) {
    return new BillingCheckoutKafkaRelay(
        jdbc, new TransactionTemplate(manager), producerFactory, REPLIES_TOPIC, trace);
  }

  @Bean
  public ScheduledBillingCheckoutRelay scheduledBillingCheckoutRelay(
      BillingCheckoutKafkaRelay relay) {
    return new ScheduledBillingCheckoutRelay(relay::publishPending);
  }
}
