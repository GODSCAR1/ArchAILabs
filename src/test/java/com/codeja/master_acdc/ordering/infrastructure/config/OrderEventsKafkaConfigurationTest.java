package com.codeja.master_acdc.ordering.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OrderEventsKafkaConfigurationTest {

  @Test
  @DisplayName("Declaración exclusiva del topic del productor")
  void should_declare_only_order_events_topic_when_inspecting_kafka_configuration() {
    var topic = new OrderEventsKafkaConfiguration().orderEventsTopic();
    assertThat(topic.name()).isEqualTo("ordering.order-events");
    assertThat(topic.numPartitions()).isEqualTo(6);
    assertThat(topic.replicationFactor()).isEqualTo((short) 1);
    assertThat(topic.configs())
        .containsEntry(TopicConfig.RETENTION_MS_CONFIG, "-1")
        .containsEntry(TopicConfig.RETENTION_BYTES_CONFIG, "-1")
        .containsEntry(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_DELETE);
    assertThat(topicsDeclared())
        .containsExactly("ordering.order-events")
        .doesNotContain("ordering.order-events-dlt");
  }

  private static java.util.List<String> topicsDeclared() {
    return Arrays.stream(OrderEventsKafkaConfiguration.class.getDeclaredMethods())
        .filter(method -> method.getReturnType().equals(NewTopic.class))
        .flatMap(
            method -> {
              try {
                return java.util.stream.Stream.of(
                    (NewTopic) method.invoke(new OrderEventsKafkaConfiguration()));
              } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
              }
            })
        .map(NewTopic::name)
        .toList();
  }
}
