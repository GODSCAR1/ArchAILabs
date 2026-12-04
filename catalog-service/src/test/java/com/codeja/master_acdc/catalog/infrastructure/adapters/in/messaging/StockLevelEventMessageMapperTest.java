package com.codeja.master_acdc.catalog.infrastructure.adapters.in.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StockLevelEventMessageMapperTest {
  private static final UUID PRODUCT = UUID.randomUUID();
  private static final Instant NOW = Instant.parse("2026-12-03T10:15:30Z");

  @Test
  void should_accept_zero_when_available_is_explicit() {
    var level =
        StockLevelEventMessageMapper.toLevel(
                PRODUCT.toString(), message(0, 4L, "StockLevelChanged"))
            .orElseThrow();

    assertThat(level.available()).isZero();
    assertThat(level.stockVersion()).isEqualTo(4);
  }

  @Test
  void should_reject_when_required_field_is_missing() {
    assertThatThrownBy(
            () ->
                StockLevelEventMessageMapper.toLevel(
                    PRODUCT.toString(),
                    new StockLevelEventMessage(
                        UUID.randomUUID(),
                        "StockLevelChanged",
                        1,
                        NOW,
                        PRODUCT,
                        null,
                        new StockLevelEventMessage.Payload(1))))
        .isInstanceOf(StockLevelEventRejectedException.class);
    assertThatThrownBy(
            () ->
                StockLevelEventMessageMapper.toLevel(
                    PRODUCT.toString(),
                    new StockLevelEventMessage(
                        UUID.randomUUID(), "StockLevelChanged", 1, NOW, PRODUCT, 1L, null)))
        .isInstanceOf(StockLevelEventRejectedException.class);
  }

  @Test
  void should_reject_when_key_does_not_match_product() {
    assertThatThrownBy(
            () ->
                StockLevelEventMessageMapper.toLevel(
                    UUID.randomUUID().toString(), message(1, 1L, "StockLevelChanged")))
        .isInstanceOf(StockLevelEventRejectedException.class);
  }

  private StockLevelEventMessage message(int available, long stockVersion, String type) {
    return new StockLevelEventMessage(
        UUID.randomUUID(),
        type,
        1,
        NOW,
        PRODUCT,
        stockVersion,
        new StockLevelEventMessage.Payload(available));
  }
}
