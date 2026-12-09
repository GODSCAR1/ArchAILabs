package com.codeja.master_acdc.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.Config;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.config.TopicConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaAdmin;

class PaymentCheckoutInfrastructureIT extends PaymentCheckoutITSupport {
  @Autowired private KafkaAdmin kafkaAdmin;
  @Autowired private KafkaListenerEndpointRegistry registry;
  @Autowired private Clock clock;

  @Test
  @DisplayName("Canales declarados respetan su propietario y configuración")
  void should_declare_checkout_channels_with_owner_configuration_when_context_starts()
      throws Exception {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      assertTopic(admin, "payments.checkout-commands", 6);
      assertTopic(admin, "payments.checkout-commands-dlt", 6);
      assertTopic(admin, "ordering.checkout-replies", 6);

      Map<String, String> commands = config(admin, "payments.checkout-commands");
      assertThat(commands)
          .containsEntry(TopicConfig.RETENTION_MS_CONFIG, "604800000")
          .containsEntry(TopicConfig.RETENTION_BYTES_CONFIG, "-1")
          .containsEntry(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_DELETE);
      assertThat(config(admin, "payments.checkout-commands-dlt"))
          .containsEntry(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_DELETE);
    }
  }

  @Test
  @DisplayName("El contexto de test usa el reloj fijo y el listener común")
  void should_use_fixed_clock_and_common_listener_when_context_starts() {
    assertThat(clock.instant()).isEqualTo(Instant.parse("2031-04-01T10:00:00Z"));
    var container = registry.getListenerContainer("paymentsCheckoutListener");
    assertThat(container).isNotNull();
    assertThat(container.isRunning()).isTrue();
  }

  private static void assertTopic(Admin admin, String topic, int partitions) throws Exception {
    assertThat(admin.describeTopics(List.of(topic)).allTopicNames().get().get(topic).partitions())
        .hasSize(partitions);
  }

  private static Map<String, String> config(Admin admin, String topic) throws Exception {
    ConfigResource resource = new ConfigResource(ConfigResource.Type.TOPIC, topic);
    Config config = admin.describeConfigs(List.of(resource)).all().get().get(resource);
    return config.entries().stream()
        .filter(entry -> entry.source() == ConfigEntry.ConfigSource.DYNAMIC_TOPIC_CONFIG)
        .collect(java.util.stream.Collectors.toMap(ConfigEntry::name, ConfigEntry::value));
  }
}
