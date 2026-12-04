package com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.InputStream;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class StockLevelEventConsumerContractTest {
  private static final UUID PRODUCT = UUID.fromString("653cb92f-2a85-4c70-bef0-d0662d38c99a");
  private final JsonMapper json = JsonMapper.builder().build();

  @Test
  @DisplayName("Saldo publicado cumple el contrato")
  void should_project_stock_level_when_example_is_valid() throws Exception {
    StockLevelEventMessage message = read();

    var level = StockLevelEventMessageMapper.toLevel(PRODUCT.toString(), message).orElseThrow();

    assertThat(level.productId()).isEqualTo(PRODUCT);
    assertThat(level.available()).isEqualTo(12);
    assertThat(level.stockVersion()).isEqualTo(1);
  }

  @Test
  void should_ignore_unknown_type_when_contract_version_is_supported() {
    StockLevelEventMessage message =
        new StockLevelEventMessage(
            UUID.randomUUID(),
            "StockLevelReserved",
            1,
            java.time.Instant.now(),
            PRODUCT,
            1L,
            new StockLevelEventMessage.Payload(0));

    assertThat(StockLevelEventMessageMapper.toLevel(PRODUCT.toString(), message)).isEmpty();
  }

  @Test
  void should_distinguish_missing_available_from_zero_when_projection_is_inspected() {
    StockLevelEventMessage zero =
        new StockLevelEventMessage(
            UUID.randomUUID(),
            "StockLevelChanged",
            1,
            java.time.Instant.now(),
            PRODUCT,
            1L,
            new StockLevelEventMessage.Payload(0));
    StockLevelEventMessage missing =
        new StockLevelEventMessage(
            UUID.randomUUID(),
            "StockLevelChanged",
            1,
            java.time.Instant.now(),
            PRODUCT,
            1L,
            new StockLevelEventMessage.Payload(null));

    assertThat(StockLevelEventMessageMapper.toLevel(PRODUCT.toString(), zero)).isPresent();
    assertThatThrownBy(() -> StockLevelEventMessageMapper.toLevel(PRODUCT.toString(), missing))
        .isInstanceOf(StockLevelEventRejectedException.class);
  }

  @Test
  void should_reject_when_key_version_or_range_is_invalid() {
    StockLevelEventMessage valid =
        new StockLevelEventMessage(
            UUID.randomUUID(),
            "StockLevelChanged",
            1,
            java.time.Instant.now(),
            PRODUCT,
            2L,
            new StockLevelEventMessage.Payload(1));

    assertRejected(
        UUID.randomUUID().toString(),
        new StockLevelEventMessage(
            valid.eventId(), valid.type(), 1, valid.occurredAt(), PRODUCT, 2L, valid.payload()));
    assertRejected(
        PRODUCT.toString(),
        new StockLevelEventMessage(
            valid.eventId(), valid.type(), 2, valid.occurredAt(), PRODUCT, 2L, valid.payload()));
    assertRejected(
        PRODUCT.toString(),
        new StockLevelEventMessage(
            valid.eventId(), valid.type(), 1, valid.occurredAt(), PRODUCT, 0L, valid.payload()));
  }

  private static void assertRejected(String key, StockLevelEventMessage message) {
    assertThatThrownBy(() -> StockLevelEventMessageMapper.toLevel(key, message))
        .isInstanceOf(StockLevelEventRejectedException.class);
  }

  private StockLevelEventMessage read() throws Exception {
    try (InputStream stream =
        getClass().getResourceAsStream("/events/stock-level-changed.v1.example.json")) {
      assertThat(stream).isNotNull();
      return json.readValue(stream, StockLevelEventMessage.class);
    }
  }
}
