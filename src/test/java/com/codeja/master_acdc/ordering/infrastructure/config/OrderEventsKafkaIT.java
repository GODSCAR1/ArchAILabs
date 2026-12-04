package com.codeja.master_acdc.ordering.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.Config;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.common.config.ConfigResource;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.testcontainers.kafka.KafkaContainer;

class OrderEventsKafkaIT extends IntegrationTest {
  private static final Duration TIMEOUT = Duration.ofSeconds(30);

  @Autowired private KafkaContainer kafka;

  @Test
  @DisplayName("Topic disponible con historial retenido")
  void should_describe_topic_with_retention_when_context_starts() throws Exception {
    try (AdminClient admin =
        AdminClient.create(
            Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers()))) {
      Awaitility.await()
          .atMost(TIMEOUT)
          .untilAsserted(
              () -> {
                TopicDescription topic = describe(admin);
                assertThat(topic.partitions()).hasSize(6);
                assertThat(config(admin))
                    .containsEntry("retention.ms", "-1")
                    .containsEntry("retention.bytes", "-1")
                    .containsEntry("cleanup.policy", "delete");
              });
    }
  }

  private static TopicDescription describe(AdminClient admin) throws Exception {
    return admin
        .describeTopics(List.of(OrderEventsKafkaConfiguration.ORDER_EVENTS_TOPIC))
        .allTopicNames()
        .get(TIMEOUT.toSeconds(), TimeUnit.SECONDS)
        .get(OrderEventsKafkaConfiguration.ORDER_EVENTS_TOPIC);
  }

  private static Map<String, String> config(AdminClient admin) throws Exception {
    ConfigResource resource =
        new ConfigResource(
            ConfigResource.Type.TOPIC, OrderEventsKafkaConfiguration.ORDER_EVENTS_TOPIC);
    Config config =
        admin
            .describeConfigs(List.of(resource))
            .all()
            .get(TIMEOUT.toSeconds(), TimeUnit.SECONDS)
            .get(resource);
    return config.entries().stream()
        .collect(Collectors.toMap(ConfigEntry::name, ConfigEntry::value));
  }
}
