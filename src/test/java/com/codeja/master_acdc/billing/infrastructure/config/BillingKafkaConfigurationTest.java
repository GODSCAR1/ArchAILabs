package com.codeja.master_acdc.billing.infrastructure.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.TopicConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class BillingKafkaConfigurationTest {
  private final BillingCheckoutConfiguration configuration = new BillingCheckoutConfiguration();

  @Test
  @DisplayName("Canales de Facturación tienen su configuración acordada")
  void should_declare_commands_and_dlt_when_topology_is_inspected() {
    NewTopic commands = configuration.billingCheckoutCommandsTopic();
    NewTopic dlt = configuration.billingCheckoutCommandsDlt();

    assertThat(commands.name()).isEqualTo("billing.checkout-commands");
    assertThat(commands.numPartitions()).isEqualTo(6);
    assertThat(commands.replicationFactor()).isEqualTo((short) 1);
    assertThat(commands.configs())
        .containsEntry(TopicConfig.RETENTION_MS_CONFIG, "604800000")
        .containsEntry(TopicConfig.RETENTION_BYTES_CONFIG, "-1")
        .containsEntry(TopicConfig.CLEANUP_POLICY_CONFIG, TopicConfig.CLEANUP_POLICY_DELETE);
    assertThat(dlt.name()).isEqualTo("billing.checkout-commands-dlt");
    assertThat(dlt.numPartitions()).isEqualTo(6);
    assertThat(dlt.configs()).doesNotContainKey(TopicConfig.CLEANUP_POLICY_COMPACT);
  }

  @Test
  @DisplayName("Facturación no declara el topic de respuestas de Pedidos")
  void should_not_declare_reply_topic_when_topology_is_inspected() {
    assertThat(topicNames(configuration))
        .containsExactlyInAnyOrder("billing.checkout-commands", "billing.checkout-commands-dlt");
    assertThat(topicNames(configuration))
        .doesNotContain(BillingCheckoutConfiguration.REPLIES_TOPIC);
  }

  private static List<String> topicNames(BillingCheckoutConfiguration source) {
    return Arrays.stream(BillingCheckoutConfiguration.class.getDeclaredMethods())
        .filter(method -> NewTopic.class.equals(method.getReturnType()))
        .map(method -> invokeTopic(source, method).name())
        .toList();
  }

  private static NewTopic invokeTopic(BillingCheckoutConfiguration source, Method method) {
    try {
      return (NewTopic) method.invoke(source);
    } catch (ReflectiveOperationException exception) {
      throw new IllegalStateException("could not inspect " + method.getName(), exception);
    }
  }
}
