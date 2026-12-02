package com.codeja.master_acdc.ordering.infrastructure.adapters.out.readmodel;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.Test;

class DailySalesMongoMapperTest {
  @Test
  void should_derive_utc_sale_day_when_confirmation_is_on_day_boundary() {
    assertThat(DailySalesMongoMapper.saleDay(event(Instant.parse("2026-12-01T23:59:59Z"))))
        .isEqualTo("2026-12-01");
    assertThat(DailySalesMongoMapper.saleDay(event(Instant.parse("2026-12-02T00:00:00Z"))))
        .isEqualTo("2026-12-02");
  }

  @Test
  void should_preserve_exact_decimal_when_mapping_contribution() {
    var amount = new BigDecimal("25.30");
    var set =
        DailySalesMongoMapper.contribution(event(Instant.parse("2026-12-01T10:00:00Z")), amount)
            .getUpdateObject()
            .get("$setOnInsert", Document.class);
    assertThat(set)
        .containsEntry("paymentVersion", 3)
        .containsEntry("saleDay", "2026-12-01")
        .containsEntry("fixedAmount", amount);
    assertThat(set.get("fixedAmount", BigDecimal.class)).isEqualByComparingTo("25.30");
  }

  @Test
  void should_preserve_exact_total_when_mapping_daily_result() {
    var total = new DailySalesTotal("2026-12-01", 2L, new BigDecimal("30.30"));
    var set = DailySalesMongoMapper.day(total).getUpdateObject().get("$set", Document.class);
    assertThat(set).containsEntry("paidOrderCount", 2L);
    assertThat(set.get("totalAmount", BigDecimal.class)).isEqualByComparingTo("30.30");
  }

  private static OrderProjectionEvent event(Instant occurredAt) {
    return new OrderProjectionEvent(
        new OrderProjectionEvent.Header("order.confirmed.v1", UUID.randomUUID(), 3, occurredAt),
        OrderStatus.PAID,
        Optional.empty(),
        Optional.of("25.30"));
  }
}
