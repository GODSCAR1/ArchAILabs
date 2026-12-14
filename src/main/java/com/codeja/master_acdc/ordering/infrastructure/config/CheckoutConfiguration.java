package com.codeja.master_acdc.ordering.infrastructure.config;

import com.codeja.master_acdc.ordering.application.CheckoutCommandProcessor;
import com.codeja.master_acdc.ordering.application.CheckoutContext;
import com.codeja.master_acdc.ordering.application.HandleCheckoutReplyService;
import com.codeja.master_acdc.ordering.application.RetryCheckoutCompensationService;
import com.codeja.master_acdc.ordering.application.StartCheckoutService;
import com.codeja.master_acdc.ordering.application.port.HandleCheckoutReplyUseCase;
import com.codeja.master_acdc.ordering.application.port.OrderMetrics;
import com.codeja.master_acdc.ordering.application.port.RetryCheckoutCompensationUseCase;
import com.codeja.master_acdc.ordering.application.port.StartCheckoutUseCase;
import com.codeja.master_acdc.ordering.domain.checkout.CheckoutPolicy;
import com.codeja.master_acdc.ordering.domain.port.CheckoutSagaStore;
import com.codeja.master_acdc.ordering.domain.port.EnqueueCheckoutCommands;
import com.codeja.master_acdc.ordering.domain.port.OrderRepository;
import com.codeja.master_acdc.ordering.domain.port.PublishCheckoutEvents;
import com.codeja.master_acdc.ordering.domain.port.PublishOrderEvents;
import com.codeja.master_acdc.ordering.domain.port.ReportCheckoutCompensationStuck;
import com.codeja.master_acdc.ordering.domain.port.ReportInvoiceRetryWarning;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging.CheckoutRepliesListener;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging.CheckoutReplyMessage;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging.KafkaConsumerFailureHandling;
import com.codeja.master_acdc.ordering.infrastructure.adapters.in.web.AuthorizedRetryCheckoutCompensationUseCase;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging.CheckoutCommandKafkaRelay;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging.OrderEventsDeadLetters;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.messaging.ScheduledCheckoutCommandRelay;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.observability.CheckoutCompensationLogAdapter;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.observability.InvoiceRetryWarningLogAdapter;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence.CheckoutCommandOutboxAdapter;
import com.codeja.master_acdc.ordering.infrastructure.adapters.out.persistence.CheckoutSagaStoreAdapter;
import com.codeja.master_acdc.ordering.infrastructure.tracing.TraceContext;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.MicrometerConsumerListener;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.support.serializer.ErrorHandlingDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Orquestador de checkout (ADR 0021): persistencia, transacciones, respuestas y relay. */
@Configuration
public class CheckoutConfiguration {
  static final String REPLIES_TOPIC = "ordering.checkout-replies";
  static final String REPLIES_DLT = REPLIES_TOPIC + "-dlt";
  static final String GROUP_ID = "checkout-orchestrator";
  static final String CONTAINER_FACTORY = "checkoutRepliesContainerFactory";
  static final int PARTITIONS = 6;

  @Bean
  NewTopic checkoutRepliesChannelTopic() {
    return TopicBuilder.name(REPLIES_TOPIC)
        .partitions(PARTITIONS)
        .replicas(1)
        .config(TopicConfig.RETENTION_MS_CONFIG, "604800000")
        .config(TopicConfig.RETENTION_BYTES_CONFIG, "-1")
        .config(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_DELETE)
        .build();
  }

  @Bean
  NewTopic checkoutRepliesDlt() {
    return TopicBuilder.name(REPLIES_DLT)
        .partitions(PARTITIONS)
        .replicas(1)
        .config(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_DELETE)
        .build();
  }

  @Bean
  CheckoutPolicy checkoutPolicy(
      @Value("${shop.checkout.reservation-timeout}") Duration reservationTimeout,
      @Value("${shop.checkout.payment-timeout}") Duration paymentTimeout,
      @Value("${shop.checkout.refund-timeout}") Duration refundTimeout,
      @Value("${shop.checkout.release-timeout}") Duration releaseTimeout,
      @Value("${shop.checkout.invoice-timeout:PT30S}") Duration invoiceTimeout) {
    return new CheckoutPolicy(
        reservationTimeout, paymentTimeout, refundTimeout, releaseTimeout, invoiceTimeout);
  }

  @Bean
  CheckoutContext checkoutContext(CheckoutPolicy policy, Clock clock) {
    return new CheckoutContext(policy, clock);
  }

  @Bean
  CheckoutSagaStore checkoutSagaStore(JdbcTemplate jdbc) {
    return new CheckoutSagaStoreAdapter(jdbc);
  }

  @Bean
  EnqueueCheckoutCommands enqueueCheckoutCommands(
      JdbcTemplate jdbc, Clock clock, TraceContext trace) {
    return new CheckoutCommandOutboxAdapter(jdbc, clock, trace);
  }

  @Bean
  ReportCheckoutCompensationStuck reportCheckoutCompensationStuck() {
    return new CheckoutCompensationLogAdapter();
  }

  @Bean
  ReportInvoiceRetryWarning reportInvoiceRetryWarning() {
    return new InvoiceRetryWarningLogAdapter();
  }

  @Bean
  CheckoutCommandProcessor checkoutCommandProcessor(
      OrderRepository orders,
      PublishOrderEvents events,
      EnqueueCheckoutCommands commands,
      ReportCheckoutCompensationStuck alerts,
      ReportInvoiceRetryWarning invoiceWarnings) {
    return new CheckoutCommandProcessor(orders, events, commands, alerts, invoiceWarnings);
  }

  @Bean
  StartCheckoutDependencies startCheckoutDependencies(
      CheckoutSagaStore store,
      EnqueueCheckoutCommands commands,
      OrderRepository orders,
      CheckoutContext context,
      PublishCheckoutEvents checkoutEvents) {
    return new StartCheckoutDependencies(store, commands, orders, context, checkoutEvents);
  }

  @Bean
  StartCheckoutUseCase startCheckoutUseCase(
      StartCheckoutDependencies dependencies, PlatformTransactionManager manager) {
    StartCheckoutService service =
        new StartCheckoutService(
            dependencies.store(),
            dependencies.commands(),
            dependencies.orders(),
            dependencies.context(),
            dependencies.checkoutEvents());
    return new TransactionalStartCheckout(service, new TransactionTemplate(manager));
  }

  @Bean
  CheckoutReplyDependencies checkoutReplyDependencies(
      CheckoutSagaStore store,
      CheckoutCommandProcessor processor,
      PublishCheckoutEvents checkoutEvents,
      Clock clock,
      OrderMetrics metrics) {
    return new CheckoutReplyDependencies(store, processor, checkoutEvents, clock, metrics);
  }

  @Bean
  HandleCheckoutReplyUseCase handleCheckoutReplyUseCase(
      CheckoutReplyDependencies dependencies, PlatformTransactionManager manager) {
    HandleCheckoutReplyService service =
        new HandleCheckoutReplyService(
            dependencies.store(),
            dependencies.processor(),
            dependencies.checkoutEvents(),
            dependencies.clock(),
            dependencies.metrics());
    return new TransactionalHandleCheckoutReply(service, new TransactionTemplate(manager));
  }

  @Bean
  RetryCheckoutCompensationUseCase retryCheckoutCompensationUseCase(
      CheckoutSagaStore store,
      CheckoutCommandProcessor processor,
      PublishCheckoutEvents checkoutEvents,
      Clock clock,
      PlatformTransactionManager manager) {
    RetryCheckoutCompensationUseCase service =
        new RetryCheckoutCompensationService(store, processor, checkoutEvents, clock);
    RetryCheckoutCompensationUseCase transactional =
        new TransactionalRetryCheckoutCompensation(service, new TransactionTemplate(manager));
    return new AuthorizedRetryCheckoutCompensationUseCase(transactional);
  }

  @Bean
  CheckoutRepliesListener checkoutRepliesListener(HandleCheckoutReplyUseCase replies) {
    return new CheckoutRepliesListener(replies);
  }

  @Bean
  KafkaConsumerFailureHandling checkoutRepliesFailureHandling() {
    return new KafkaConsumerFailureHandling();
  }

  @Bean(CONTAINER_FACTORY)
  ConcurrentKafkaListenerContainerFactory<String, CheckoutReplyMessage>
      checkoutRepliesContainerFactory(
          KafkaProperties properties,
          KafkaConnectionDetails connectionDetails,
          KafkaConsumerFailureHandling handling,
          ObservationRegistry observations,
          MeterRegistry meterRegistry) {
    ConcurrentKafkaListenerContainerFactory<String, CheckoutReplyMessage> factory =
        new ConcurrentKafkaListenerContainerFactory<>();
    factory.setConsumerFactory(consumerFactory(properties, connectionDetails, meterRegistry));
    factory.getContainerProperties().setObservationRegistry(observations);
    factory.setCommonErrorHandler(
        handling.handler(
            OrderEventsDeadLetters.recoverer(
                connectionDetails.getBootstrapServers(), observations)));
    factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.RECORD);
    factory.getContainerProperties().setConsumerRebalanceListener(handling);
    factory.getContainerProperties().setObservationEnabled(true);
    return factory;
  }

  private static DefaultKafkaConsumerFactory<String, CheckoutReplyMessage> consumerFactory(
      KafkaProperties properties,
      KafkaConnectionDetails connectionDetails,
      MeterRegistry meterRegistry) {
    Map<String, Object> config = new HashMap<>(properties.buildConsumerProperties());
    config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, connectionDetails.getBootstrapServers());
    config.put(ConsumerConfig.GROUP_ID_CONFIG, GROUP_ID);
    config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
    config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    config.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
    config.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
    config.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ErrorHandlingDeserializer.class);
    config.put(
        ErrorHandlingDeserializer.VALUE_DESERIALIZER_CLASS,
        JacksonJsonDeserializer.class.getName());
    config.put(JacksonJsonDeserializer.VALUE_DEFAULT_TYPE, CheckoutReplyMessage.class.getName());
    config.put(JacksonJsonDeserializer.USE_TYPE_INFO_HEADERS, false);
    DefaultKafkaConsumerFactory<String, CheckoutReplyMessage> factory =
        new DefaultKafkaConsumerFactory<>(config);
    factory.addListener(new MicrometerConsumerListener<>(meterRegistry));
    return factory;
  }

  @Bean
  ProducerFactory<Object, Object> checkoutCommandProducerFactory(
      KafkaProperties properties, KafkaConnectionDetails connectionDetails) {
    Map<String, Object> config = new HashMap<>(properties.buildProducerProperties());
    config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, connectionDetails.getBootstrapServers());
    config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JacksonJsonSerializer.class);
    return new DefaultKafkaProducerFactory<>(config);
  }

  @Bean
  CheckoutCommandKafkaRelay checkoutCommandKafkaRelay(
      JdbcTemplate jdbc,
      PlatformTransactionManager manager,
      @Qualifier("checkoutCommandProducerFactory") ProducerFactory<Object, Object> producerFactory,
      TraceContext trace) {
    return new CheckoutCommandKafkaRelay(
        jdbc, new TransactionTemplate(manager), producerFactory, trace);
  }

  @Bean
  ScheduledCheckoutCommandRelay scheduledCheckoutCommandRelay(CheckoutCommandKafkaRelay relay) {
    return new ScheduledCheckoutCommandRelay(relay::publishPending);
  }
}

record StartCheckoutDependencies(
    CheckoutSagaStore store,
    EnqueueCheckoutCommands commands,
    OrderRepository orders,
    CheckoutContext context,
    PublishCheckoutEvents checkoutEvents) {}

record CheckoutReplyDependencies(
    CheckoutSagaStore store,
    CheckoutCommandProcessor processor,
    PublishCheckoutEvents checkoutEvents,
    Clock clock,
    OrderMetrics metrics) {}
