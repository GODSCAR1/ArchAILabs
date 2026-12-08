package com.codeja.master_acdc.billing.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.Config;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.common.config.ConfigResource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.KafkaAdmin;

class BillingChannelPreparationIT extends IntegrationTest {
  private static final String COMMANDS = "billing.checkout-commands";
  private static final String DLT = "billing.checkout-commands-dlt";
  private static final String REPLIES = "ordering.checkout-replies";
  private static final String REPLIES_DLT = "ordering.checkout-replies-dlt";

  @Autowired private KafkaAdmin kafkaAdmin;

  @Autowired
  @Qualifier("billingCheckoutContainerFactory") private ConcurrentKafkaListenerContainerFactory<String, BillingCheckoutMessage> factory;

  @Test
  @DisplayName("Canal de factura queda preparado sin productor de comandos activo")
  void should_prepare_invoice_channel_when_participant_is_deployed() throws Exception {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      assertTopics(admin);
      assertCommandsRetention(admin);
      assertRepliesStayWithOrders(admin);
    }
    assertConsumerStartsAtEarliest();
    assertParticipantAndProducerAreDistinguished();
  }

  private void assertTopics(Admin admin) throws Exception {
    Map<String, TopicDescription> topics =
        admin.describeTopics(List.of(COMMANDS, DLT)).allTopicNames().get();
    assertThat(topics.get(COMMANDS).partitions()).hasSize(6);
    assertThat(topics.get(DLT).partitions()).hasSize(6);
    assertThat(cleanupPolicy(admin, List.of(COMMANDS, DLT)))
        .containsEntry(COMMANDS, "delete")
        .containsEntry(DLT, "delete");
  }

  private void assertCommandsRetention(Admin admin) throws Exception {
    Map<String, String> retention =
        configValues(admin, COMMANDS, "retention.ms", "retention.bytes");
    assertThat(retention)
        .containsEntry("retention.ms", "604800000")
        .containsEntry("retention.bytes", "-1");
  }

  private void assertRepliesStayWithOrders(Admin admin) throws Exception {
    Map<String, TopicDescription> topics =
        admin.describeTopics(List.of(REPLIES, REPLIES_DLT)).allTopicNames().get();
    assertThat(topics.get(REPLIES).partitions()).hasSize(6);
    assertThat(topics.get(REPLIES_DLT).partitions()).hasSize(6);
    assertThat(cleanupPolicy(admin, List.of(REPLIES, REPLIES_DLT)))
        .containsEntry(REPLIES, "delete")
        .containsEntry(REPLIES_DLT, "delete");
  }

  private void assertConsumerStartsAtEarliest() {
    assertThat(BillingCommandListener.GROUP_ID).isEqualTo("billing-checkout");
    assertThat(BillingCommandListener.TOPIC).isEqualTo(COMMANDS);
    Map<String, Object> config = factory.getConsumerFactory().getConfigurationProperties();
    assertThat(String.valueOf(config.get("auto.offset.reset"))).isEqualTo("earliest");
    assertThat(String.valueOf(config.get("enable.auto.commit"))).isEqualTo("false");
    assertThat(String.valueOf(config.get("allow.auto.create.topics"))).isEqualTo("false");
  }

  private static void assertParticipantAndProducerAreDistinguished() throws Exception {
    String docs = Files.readString(Path.of("docs", "events.md"));
    assertThat(docs)
        .contains(
            "El participante de Facturación está **preparado y desplegado**",
            "produce `IssueInvoice` ni interpreta `InvoiceIssued`",
            "las compras actuales no piden ni reciben",
            "La habilitación de ese paso pertenece a `activate-checkout-invoice-step`");
  }

  private static Map<String, String> cleanupPolicy(Admin admin, List<String> topics)
      throws Exception {
    Map<String, String> policies = new java.util.HashMap<>();
    for (String topic : topics) {
      policies.put(topic, configValues(admin, topic, "cleanup.policy").get("cleanup.policy"));
    }
    return policies;
  }

  private static Map<String, String> configValues(Admin admin, String topic, String... keys)
      throws Exception {
    ConfigResource resource = new ConfigResource(ConfigResource.Type.TOPIC, topic);
    Config config = admin.describeConfigs(List.of(resource)).all().get().get(resource);
    Map<String, String> values = new java.util.HashMap<>();
    for (ConfigEntry entry : config.entries()) {
      for (String key : keys) {
        if (key.equals(entry.name())) {
          values.put(key, entry.value());
        }
      }
    }
    return values;
  }
}
