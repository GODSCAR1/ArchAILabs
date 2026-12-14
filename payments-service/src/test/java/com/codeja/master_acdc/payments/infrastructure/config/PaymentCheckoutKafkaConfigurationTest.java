package com.codeja.master_acdc.payments.infrastructure.config;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.config.TopicConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.support.serializer.ErrorHandlingDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import tools.jackson.databind.JsonNode;

class PaymentCheckoutKafkaConfigurationTest {
  private static final String BROKER = "broker:9092";
  private final PaymentCheckoutKafkaConfiguration configuration =
      new PaymentCheckoutKafkaConfiguration();
  private final KafkaProperties properties = properties();
  private final KafkaConnectionDetails connectionDetails = () -> List.of(BROKER);

  @Test
  @DisplayName("Canales declarados respetan su propietario y configuración")
  void should_declare_only_its_command_channel_and_dlt_when_starting_payments() {
    NewTopic commands = configuration.paymentsCheckoutCommandsTopic();
    NewTopic dlt = configuration.paymentsCheckoutCommandsDlt();

    assertThat(commands.name()).isEqualTo("payments.checkout-commands");
    assertThat(commands.numPartitions()).isEqualTo(6);
    assertThat(commands.replicationFactor()).isEqualTo((short) 1);
    assertThat(commands.configs())
        .containsEntry(TopicConfig.RETENTION_MS_CONFIG, "604800000")
        .containsEntry(TopicConfig.RETENTION_BYTES_CONFIG, "-1")
        .containsEntry(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_DELETE);

    assertThat(dlt.name()).isEqualTo("payments.checkout-commands-dlt");
    assertThat(dlt.numPartitions()).isEqualTo(6);
    assertThat(dlt.replicationFactor()).isEqualTo((short) 1);
    assertThat(dlt.configs())
        .containsEntry(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_DELETE)
        .doesNotContainKeys(TopicConfig.RETENTION_MS_CONFIG, TopicConfig.RETENTION_BYTES_CONFIG);
  }

  @Test
  @DisplayName("Pagos no declara el topic de respuestas en producción")
  void should_not_declare_replies_topic_when_configuration_is_inspected() {
    List<String> beanMethods =
        Arrays.stream(PaymentCheckoutKafkaConfiguration.class.getDeclaredMethods())
            .filter(method -> method.isAnnotationPresent(Bean.class))
            .map(Method::getName)
            .toList();

    assertThat(beanMethods)
        .containsExactlyInAnyOrder(
            "paymentsCheckoutCommandsTopic",
            "paymentsCheckoutCommandsDlt",
            "paymentRepliesProducerFactory",
            "paymentsCheckoutFailureHandling",
            "paymentsCheckoutErrorHandler",
            "kafkaTelemetry",
            "paymentsCheckoutContainerFactory");
  }

  @Test
  @DisplayName("El productor de respuestas usa los parámetros de P3")
  void should_build_producer_with_acknowledgement_and_idempotence_when_properties_are_set() {
    ProducerFactory<Object, Object> producer =
        configuration.paymentRepliesProducerFactory(properties, connectionDetails);

    Map<String, Object> config =
        ((DefaultKafkaProducerFactory<?, ?>) producer).getConfigurationProperties();
    assertThat(config)
        .containsEntry(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, List.of(BROKER))
        .containsEntry(ProducerConfig.ACKS_CONFIG, "all")
        .containsEntry(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class)
        .containsEntry(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JacksonJsonSerializer.class)
        .containsEntry(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true")
        .containsEntry(ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION, "1")
        .containsEntry(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, "5000")
        .containsEntry(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, "2000")
        .containsEntry(ProducerConfig.MAX_BLOCK_MS_CONFIG, "5000");
  }

  @Test
  @DisplayName("El consumidor confirma por registro y arranca desde el principio")
  void should_build_record_acknowledged_consumer_when_properties_are_set() {
    try (var handling = configuration.paymentsCheckoutFailureHandling()) {
      ConcurrentKafkaListenerContainerFactory<String, JsonNode> factory =
          configuration.paymentsCheckoutContainerFactory(
              properties,
              connectionDetails,
              configuration.paymentsCheckoutErrorHandler(
                  handling, connectionDetails, ObservationRegistry.NOOP),
              handling,
              new PaymentCheckoutKafkaConfiguration.KafkaTelemetry(
                  ObservationRegistry.NOOP, new SimpleMeterRegistry()));

      DefaultKafkaConsumerFactory<String, JsonNode> consumer =
          (DefaultKafkaConsumerFactory<String, JsonNode>) factory.getConsumerFactory();
      assertThat(consumer.getConfigurationProperties())
          .containsEntry(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, List.of(BROKER))
          .containsEntry(ConsumerConfig.GROUP_ID_CONFIG, "payments-checkout")
          .containsEntry(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false)
          .containsEntry(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest")
          .containsEntry(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
      assertThat(consumer.getKeyDeserializer()).isInstanceOf(StringDeserializer.class);
      assertThat(consumer.getValueDeserializer()).isInstanceOf(ErrorHandlingDeserializer.class);
      assertThat(factory.getContainerProperties().getAckMode())
          .isEqualTo(ContainerProperties.AckMode.RECORD);
      assertThat(factory.getContainerProperties().getConsumerRebalanceListener())
          .isSameAs(handling);
      assertThat(factory.getContainerProperties().getObservationRegistry())
          .isSameAs(ObservationRegistry.NOOP);
      assertThat(factory.getContainerProperties().isObservationEnabled()).isTrue();
    }
  }

  @Test
  @DisplayName("La deserialización conserva el decimal exacto desde los bytes")
  void should_keep_exact_decimal_when_deserializing_from_kafka_bytes() {
    try (var handling = configuration.paymentsCheckoutFailureHandling()) {
      ConcurrentKafkaListenerContainerFactory<String, JsonNode> factory =
          configuration.paymentsCheckoutContainerFactory(
              properties,
              connectionDetails,
              configuration.paymentsCheckoutErrorHandler(
                  handling, connectionDetails, ObservationRegistry.NOOP),
              handling,
              new PaymentCheckoutKafkaConfiguration.KafkaTelemetry(
                  ObservationRegistry.NOOP, new SimpleMeterRegistry()));
      DefaultKafkaConsumerFactory<String, JsonNode> consumer =
          (DefaultKafkaConsumerFactory<String, JsonNode>) factory.getConsumerFactory();
      try (ErrorHandlingDeserializer<JsonNode> deserializer =
          (ErrorHandlingDeserializer<JsonNode>) consumer.getValueDeserializer()) {
        deserializer.configure(consumer.getConfigurationProperties(), false);

        JsonNode maximum =
            deserializer.deserialize(
                "payments.checkout-commands",
                "{\"payload\":{\"total\":99999999999999999.99}}".getBytes(UTF_8));
        JsonNode trailingScale =
            deserializer.deserialize(
                "payments.checkout-commands", "{\"payload\":{\"total\":1.2300}}".getBytes(UTF_8));

        assertThat(maximum.path("payload").path("total").decimalValue().toPlainString())
            .isEqualTo("99999999999999999.99");
        assertThat(trailingScale.path("payload").path("total").decimalValue().toPlainString())
            .isEqualTo("1.2300");
      }
    }
  }

  private static KafkaProperties properties() {
    KafkaProperties properties = new KafkaProperties();
    properties.getProducer().setAcks("all");
    properties.getProducer().setKeySerializer(StringSerializer.class);
    properties.getProducer().setValueSerializer(JacksonJsonSerializer.class);
    properties
        .getProperties()
        .putAll(
            Map.of(
                ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true",
                ProducerConfig.MAX_IN_FLIGHT_REQUESTS_PER_CONNECTION, "1",
                ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, "5000",
                ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, "2000",
                ProducerConfig.MAX_BLOCK_MS_CONFIG, "5000"));
    properties.getConsumer().setGroupId("another-group");
    properties.getConsumer().setAutoOffsetReset("latest");
    properties.getConsumer().setEnableAutoCommit(true);
    properties.getConsumer().setKeyDeserializer(StringDeserializer.class);
    properties.getConsumer().setValueDeserializer(JacksonJsonDeserializer.class);
    properties.getProperties().put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, "true");
    return properties;
  }
}
