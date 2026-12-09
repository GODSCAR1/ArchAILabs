package com.codeja.master_acdc.ordering.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.codeja.master_acdc.ordering.application.OrderProjectionRejectedException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import org.apache.kafka.common.errors.SerializationException;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class OrderEventMessageDeserializerTest {
  @ParameterizedTest
  @CsvSource({"99999999999999999.99", "0.01", "25.30"})
  void should_preserve_exact_amount_when_kafka_deserializes_confirmation(String amount)
      throws IOException {
    String source =
        Files.readString(Path.of("api/events/order-confirmed.v1.example.json"))
            .replace("25.30", amount);
    var message = deserialize(source);
    assertThat(message.payload().path("fixedAmount").isBigDecimal()).isTrue();
    assertThat(message.payload().path("fixedAmount").decimalValue().toPlainString())
        .isEqualTo(amount);
    var projected = OrderProjectionEventMapper.toEvent(message).orElseThrow();
    assertThat(projected.fixedAmount()).contains(amount);
  }

  @Test
  void should_keep_integral_positions_when_kafka_deserializes_progress() throws IOException {
    var message =
        deserialize(
            progress()
                .replace("\"sagaVersion\": 7", "\"sagaVersion\": 2147483647")
                .replace("\"stepIndex\": 0", "\"stepIndex\": 1")
                .replace("\"aggregateVersion\": 1", "\"aggregateVersion\": 2147483647"));
    var event = OrderSupportEventMapper.toEvent(message).orElseThrow();
    assertThat(event.header().aggregateVersion()).isEqualTo(Integer.MAX_VALUE);
    assertThat(event.checkout().orElseThrow().sagaVersion()).isEqualTo(Integer.MAX_VALUE);
    assertThat(event.checkout().orElseThrow().stepIndex()).isEqualTo(1);
    assertThat(message.payload().path("sagaVersion").isIntegralNumber()).isTrue();
    assertThat(message.payload().path("stepIndex").isIntegralNumber()).isTrue();
  }

  @ParameterizedTest
  @CsvSource({
    "sagaVersion,7,7.5",
    "sagaVersion,7,7.000000000000000000000000001",
    "sagaVersion,7,0",
    "sagaVersion,7,2147483648",
    "stepIndex,0,0.5",
    "stepIndex,0,0.000000000000000000000000001",
    "stepIndex,0,-1",
    "stepIndex,0,2",
    "retries,3,3.000000000000000000000000001"
  })
  void should_reject_invalid_progress_position_when_kafka_preserves_numeric_tokens(
      String field, String original, String value) throws IOException {
    var message =
        deserialize(
            progress().replace("\"" + field + "\": " + original, "\"" + field + "\": " + value));
    assertThatThrownBy(() -> OrderSupportEventMapper.toEvent(message))
        .isInstanceOf(OrderProjectionRejectedException.class);
  }

  @ParameterizedTest
  @CsvSource({
    "aggregateVersion,1.5",
    "aggregateVersion,1.000000000000000000000000001",
    "aggregateVersion,2147483648",
    "version,1.5",
    "version,1.000000000000000000000000001"
  })
  void should_reject_fractional_envelope_version_when_kafka_deserializes_message(
      String field, String value) throws IOException {
    String source = progress().replace("\"" + field + "\": 1", "\"" + field + "\": " + value);
    assertThatThrownBy(() -> deserialize(source)).isInstanceOf(SerializationException.class);
  }

  private static String progress() throws IOException {
    return Files.readString(Path.of("api/events/order-checkout-progressed.v1.example.json"));
  }

  @Test
  void should_accept_integral_decimal_tokens_when_versions_have_zero_fraction() throws IOException {
    var message =
        deserialize(
            progress()
                .replace("\"version\": 1", "\"version\": 1.0")
                .replace("\"aggregateVersion\": 1", "\"aggregateVersion\": 7.0")
                .replace("\"sagaVersion\": 7", "\"sagaVersion\": 7.0")
                .replace("\"stepIndex\": 0", "\"stepIndex\": 0.0"));
    var event = OrderSupportEventMapper.toEvent(message).orElseThrow();
    assertThat(message.version()).isEqualTo(1);
    assertThat(event.header().aggregateVersion()).isEqualTo(7);
    assertThat(event.checkout().orElseThrow().sagaVersion()).isEqualTo(7);
    assertThat(event.checkout().orElseThrow().stepIndex()).isZero();
  }

  @Test
  void should_keep_missing_payload_error_when_kafka_deserializes_null_payload() throws IOException {
    var source =
        (ObjectNode)
            JsonMapper.builder()
                .build()
                .readTree(Path.of("api/events/order-confirmed.v1.example.json").toFile());
    source.putNull("payload");
    var message = deserialize(source.toString());
    assertThat(message.payload()).isNull();
    assertThatThrownBy(() -> OrderProjectionEventMapper.toEvent(message))
        .isInstanceOfSatisfying(
            OrderProjectionRejectedException.class,
            failure -> assertThat(failure.code()).isEqualTo("missing-event-payload"));
  }

  @Test
  void should_reject_trailing_document_when_payload_is_valid() throws IOException {
    String source = progress() + "{}";
    assertThatThrownBy(() -> deserialize(source)).isInstanceOf(SerializationException.class);
  }

  private static OrderEventMessage deserialize(String source) throws IOException {
    var properties = new Properties();
    try (var input = Files.newInputStream(Path.of("src/main/resources/application.properties"))) {
      properties.load(input);
    }
    Map<String, Object> config =
        Map.of(
            JacksonJsonDeserializer.VALUE_DEFAULT_TYPE,
            properties.getProperty(
                "spring.kafka.consumer.properties.spring.json.value.default.type"),
            JacksonJsonDeserializer.USE_TYPE_INFO_HEADERS,
            properties.getProperty(
                "spring.kafka.consumer.properties.spring.json.use.type.headers"));
    try (var deserializer = new JacksonJsonDeserializer<OrderEventMessage>()) {
      deserializer.configure(config, false);
      var headers =
          new RecordHeaders()
              .add("__TypeId__", "foreign.UnknownType".getBytes(StandardCharsets.UTF_8));
      return deserializer.deserialize(
          "ordering.order-events", headers, source.getBytes(StandardCharsets.UTF_8));
    }
  }
}
