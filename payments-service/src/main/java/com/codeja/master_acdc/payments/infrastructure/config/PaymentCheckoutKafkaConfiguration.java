package com.codeja.master_acdc.payments.infrastructure.config;

import com.codeja.master_acdc.payments.infrastructure.adapters.in.messaging.KafkaConsumerFailureHandling;
import com.codeja.master_acdc.payments.infrastructure.adapters.out.messaging.PaymentCheckoutDeadLetters;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.util.HashMap;
import java.util.Map;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.MicrometerConsumerListener;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.serializer.ErrorHandlingDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Canales, productor de respuestas y consumidor de comandos del participante de Pagos (ADR 0021).
 * {@code ordering.checkout-replies} es del orquestador y no se declara aquí.
 */
@Configuration
public class PaymentCheckoutKafkaConfiguration {
  static final String COMMANDS_TOPIC = "payments.checkout-commands";
  static final String COMMANDS_DLT = COMMANDS_TOPIC + "-dlt";
  static final String REPLIES_TOPIC = "ordering.checkout-replies";
  static final String GROUP_ID = "payments-checkout";
  static final String CONTAINER_FACTORY = "paymentsCheckoutContainerFactory";
  static final int PARTITIONS = 6;
  private static final String RETENTION_MS = "604800000";
  private static final int CONCURRENCY = 1;

  @Bean
  NewTopic paymentsCheckoutCommandsTopic() {
    return TopicBuilder.name(COMMANDS_TOPIC)
        .partitions(PARTITIONS)
        .replicas(1)
        .config(TopicConfig.RETENTION_MS_CONFIG, RETENTION_MS)
        .config(TopicConfig.RETENTION_BYTES_CONFIG, "-1")
        .config(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_DELETE)
        .build();
  }

  @Bean
  NewTopic paymentsCheckoutCommandsDlt() {
    return TopicBuilder.name(COMMANDS_DLT)
        .partitions(PARTITIONS)
        .replicas(1)
        .config(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_DELETE)
        .build();
  }

  @Bean
  ProducerFactory<Object, Object> paymentRepliesProducerFactory(
      KafkaProperties properties, KafkaConnectionDetails connectionDetails) {
    Map<String, Object> config = new HashMap<>(properties.buildProducerProperties());
    config.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, connectionDetails.getBootstrapServers());
    config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
    config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JacksonJsonSerializer.class);
    return new DefaultKafkaProducerFactory<>(config);
  }

  @Bean
  KafkaConsumerFailureHandling paymentsCheckoutFailureHandling() {
    return new KafkaConsumerFailureHandling();
  }

  @Bean
  DefaultErrorHandler paymentsCheckoutErrorHandler(
      KafkaConsumerFailureHandling handling,
      KafkaConnectionDetails connectionDetails,
      ObservationRegistry observations) {
    return handling.errorHandler(
        PaymentCheckoutDeadLetters.recoverer(
            connectionDetails.getBootstrapServers(), observations));
  }

  @Bean
  KafkaTelemetry kafkaTelemetry(ObservationRegistry observations, MeterRegistry meters) {
    return new KafkaTelemetry(observations, meters);
  }

  @Bean(CONTAINER_FACTORY)
  ConcurrentKafkaListenerContainerFactory<String, JsonNode> paymentsCheckoutContainerFactory(
      KafkaProperties properties,
      KafkaConnectionDetails connectionDetails,
      DefaultErrorHandler paymentsCheckoutErrorHandler,
      KafkaConsumerFailureHandling handling,
      KafkaTelemetry telemetry) {
    ObservationRegistry observations = telemetry.observations();
    MeterRegistry meterRegistry = telemetry.meters();
    JsonMapper mapper =
        JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();
    Map<String, Object> config = new HashMap<>(properties.buildConsumerProperties());
    config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, connectionDetails.getBootstrapServers());
    config.put(ConsumerConfig.GROUP_ID_CONFIG, GROUP_ID);
    config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
    config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
    config.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
    ConcurrentKafkaListenerContainerFactory<String, JsonNode> factory =
        new ConcurrentKafkaListenerContainerFactory<>();
    DefaultKafkaConsumerFactory<String, JsonNode> consumerFactory =
        new DefaultKafkaConsumerFactory<>(
            config,
            new StringDeserializer(),
            new ErrorHandlingDeserializer<>(jsonDeserializer(mapper)));
    consumerFactory.addListener(new MicrometerConsumerListener<>(meterRegistry));
    factory.setConsumerFactory(consumerFactory);
    factory.setConcurrency(CONCURRENCY);
    factory.setAutoStartup(properties.getListener().isAutoStartup());
    factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.RECORD);
    factory.getContainerProperties().setConsumerRebalanceListener(handling);
    factory.getContainerProperties().setObservationRegistry(observations);
    factory.getContainerProperties().setObservationEnabled(true);
    factory.setCommonErrorHandler(paymentsCheckoutErrorHandler);
    return factory;
  }

  private static JacksonJsonDeserializer<JsonNode> jsonDeserializer(JsonMapper mapper) {
    return new JacksonJsonDeserializer<>(JsonNode.class, mapper, false);
  }

  record KafkaTelemetry(ObservationRegistry observations, MeterRegistry meters) {}
}
