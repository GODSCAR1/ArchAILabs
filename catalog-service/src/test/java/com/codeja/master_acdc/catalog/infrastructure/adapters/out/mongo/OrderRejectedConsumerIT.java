package com.codeja.master_acdc.catalog.infrastructure.adapters.out.mongo;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class OrderRejectedConsumerIT extends OrderEventsConsumerSupport {

  @Test
  @DisplayName("Rechazo libera la reserva de la vista")
  void should_release_reservation_when_rejection_arrives() throws Exception {
    UUID productId = UUID.randomUUID();
    UUID placedEvent = UUID.randomUUID();
    UUID rejectedEvent = UUID.randomUUID();
    String key = UUID.randomUUID().toString();

    try (KafkaProducer<String, byte[]> producer = producer()) {
      send(producer, key, orderPlaced(placedEvent, productId, 2));
      send(producer, key, rejected(rejectedEvent, productId, 2));
    }

    awaitReserved(productId, 0);
    ProductSalesDocument projection = document(productId);
    assertThat(projection.unitsSold()).isZero();
    assertThat(projection.appliedEvents()).containsExactlyInAnyOrder(placedEvent, rejectedEvent);
    assertThat(awaitDlt(key, Duration.ofSeconds(2))).isEmpty();
  }

  @Test
  @DisplayName("Rechazo anterior a creación converge en la vista")
  void should_converge_when_rejection_arrives_before_creation() throws Exception {
    UUID productId = UUID.randomUUID();
    UUID placedEvent = UUID.randomUUID();
    UUID rejectedEvent = UUID.randomUUID();
    String key = UUID.randomUUID().toString();

    try (KafkaProducer<String, byte[]> producer = producer()) {
      send(producer, key, rejected(rejectedEvent, productId, 2));
      send(producer, key, orderPlaced(placedEvent, productId, 2));
    }

    awaitReserved(productId, 0);
    ProductSalesDocument projection = document(productId);
    assertThat(projection.unitsSold()).isZero();
    assertThat(projection.appliedEvents()).containsExactlyInAnyOrder(placedEvent, rejectedEvent);
    assertThat(awaitDlt(key, Duration.ofSeconds(2))).isEmpty();
  }
}
