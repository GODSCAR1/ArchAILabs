package com.codeja.master_acdc.ordering.infrastructure.adapters.in.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.codeja.master_acdc.ordering.application.port.OrderSupportDetail;
import com.codeja.master_acdc.ordering.domain.model.OrderStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderSupportWebMapperTest {
  private static final Instant AT = Instant.parse("2026-12-07T10:15:30Z");

  @Test
  void should_expose_only_present_fields_when_history_is_mixed() {
    var detail =
        new OrderSupportDetail(
            UUID.randomUUID(),
            OrderStatus.REJECTED,
            true,
            List.of(legacy(), enriched()),
            Optional.empty());

    var response = OrderSupportWebMapper.response(detail);

    assertThat(response.saga()).isNull();
    assertThat(response.history()).hasSize(2);
    assertThat(response.history().getFirst().legacy()).isTrue();
    assertThat(response.history().getFirst().status()).isEqualTo("PENDING");
    assertThat(response.history().getFirst().eventId()).isNull();
    assertThat(response.history().get(1).checkout()).isNotNull();
    assertThat(response.history().get(1).checkout().reason()).isEqualTo("PAYMENT_TIMEOUT");
    assertThat(response.history().get(1).checkout().deadline()).isNull();
  }

  private static OrderSupportDetail.Entry legacy() {
    return new OrderSupportDetail.Entry(
        null,
        null,
        AT.minusSeconds(60),
        0,
        0,
        0,
        false,
        1,
        Optional.empty(),
        Optional.empty(),
        "PENDING");
  }

  private static OrderSupportDetail.Entry enriched() {
    var checkout =
        new OrderSupportDetail.Checkout(
            UUID.randomUUID(),
            7,
            0,
            "COMPENSATION_STUCK",
            "COMPENSATION_STUCK",
            3,
            Optional.of("PAYMENT_TIMEOUT"),
            Optional.of("REFUND_PAYMENT"),
            Optional.empty());
    return new OrderSupportDetail.Entry(
        UUID.randomUUID(),
        "OrderCheckoutProgressed",
        AT,
        1,
        7,
        0,
        true,
        0,
        Optional.of(checkout),
        Optional.empty(),
        null);
  }
}
