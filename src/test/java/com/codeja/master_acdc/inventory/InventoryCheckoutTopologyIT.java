package com.codeja.master_acdc.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.IntegrationTest;
import com.codeja.master_acdc.inventory.infrastructure.adapters.in.messaging.InventoryCheckoutMessage;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.TopicDescription;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.KafkaAdmin;

class InventoryCheckoutTopologyIT extends IntegrationTest {
  @Autowired private KafkaAdmin kafkaAdmin;

  @Autowired
  @Qualifier("inventoryCheckoutContainerFactory") private ConcurrentKafkaListenerContainerFactory<String, InventoryCheckoutMessage> factory;

  @Autowired
  @Qualifier("kafkaListenerContainerFactory") private ConcurrentKafkaListenerContainerFactory<?, ?> defaultFactory;

  @Test
  @DisplayName("Canales de Inventario tienen su configuración acordada")
  void should_declare_agreed_topics_when_topology_is_inspected() throws Exception {
    try (Admin admin = Admin.create(kafkaAdmin.getConfigurationProperties())) {
      TopicDescription commands =
          admin
              .describeTopics(java.util.List.of("inventory.checkout-commands"))
              .allTopicNames()
              .get()
              .get("inventory.checkout-commands");
      TopicDescription dlt =
          admin
              .describeTopics(java.util.List.of("inventory.checkout-commands-dlt"))
              .allTopicNames()
              .get()
              .get("inventory.checkout-commands-dlt");
      TopicDescription replies =
          admin
              .describeTopics(java.util.List.of("ordering.checkout-replies"))
              .allTopicNames()
              .get()
              .get("ordering.checkout-replies");

      assertThat(commands.partitions()).hasSize(6);
      assertThat(dlt.partitions()).hasSize(6);
      assertThat(replies.partitions()).hasSize(6);
      assertThat(commands.topicId()).isNotNull();
    }
    assertThat(factory.getConsumerFactory()).isNotNull();
    assertThat(factory.getConsumerFactory()).isNotSameAs(defaultFactory.getConsumerFactory());
    assertThat(factory.getContainerProperties().getConsumerRebalanceListener()).isNotNull();
  }
}
