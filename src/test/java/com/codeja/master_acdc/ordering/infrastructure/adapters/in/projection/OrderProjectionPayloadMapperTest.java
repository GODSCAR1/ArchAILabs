package com.codeja.master_acdc.ordering.infrastructure.adapters.in.projection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderProjectionPayloadMapperTest {
  @Test
  void should_preserve_event_time_when_postgres_rounds_envelope_to_microseconds() {
    UUID id = UUID.randomUUID();
    String at = "2026-12-01T10:00:00.123456789Z";
    var row =
        new OrderProjectionEnvelope(
            1,
            id,
            2,
            "order.confirmed.v1",
            """
            {"type":"order.confirmed.v1","orderId":"%s","aggregateVersion":2,
             "occurredAt":"%s","fromStatus":"PAYING","toStatus":"PAID"}
            """
                .formatted(id, at),
            Instant.parse("2026-12-01T10:00:00.123457Z"),
            true);
    assertThat(OrderProjectionPayloadMapper.fromEnvelope(row).header().occurredAt())
        .isEqualTo(Instant.parse(at));
  }

  @Test
  void should_transport_numeric_fixed_amount_when_confirmed_event_has_it() {
    UUID id = UUID.randomUUID();
    var row = confirmedRow(id, "\"fixedAmount\":25.30,");
    assertThat(OrderProjectionPayloadMapper.fromEnvelope(row).fixedAmount())
        .hasValueSatisfying(
            amount -> assertThat(new java.math.BigDecimal(amount)).isEqualByComparingTo("25.30"));
  }

  @Test
  void should_keep_fixed_amount_absent_when_confirmed_event_is_legacy() {
    UUID id = UUID.randomUUID();
    assertThat(OrderProjectionPayloadMapper.fromEnvelope(confirmedRow(id, "")).fixedAmount())
        .isEmpty();
    assertThat(
            OrderProjectionPayloadMapper.fromEnvelope(confirmedRow(id, "\"fixedAmount\":null,"))
                .fixedAmount())
        .isEmpty();
  }

  @Test
  void should_transport_raw_value_when_confirmed_amount_is_not_numeric() {
    UUID id = UUID.randomUUID();
    assertThat(
            OrderProjectionPayloadMapper.fromEnvelope(
                    confirmedRow(id, "\"fixedAmount\":\"not-a-number\","))
                .fixedAmount())
        .contains("not-a-number");
  }

  private static OrderProjectionEnvelope confirmedRow(UUID id, String amountField) {
    return new OrderProjectionEnvelope(
        1,
        id,
        2,
        "order.confirmed.v1",
        """
        {"type":"order.confirmed.v1","orderId":"%s","aggregateVersion":2,
         "occurredAt":"2026-12-01T10:00:00Z",%s"fromStatus":"PAYING","toStatus":"PAID"}
        """
            .formatted(id, amountField),
        Instant.parse("2026-12-01T10:00:00Z"),
        true);
  }

  @Test
  void should_reject_metadata_mismatch_when_event_is_deserialized() {
    var row =
        new OrderProjectionEnvelope(
            1,
            UUID.randomUUID(),
            2,
            "order.confirmed.v1",
            """
            {"type":"order.confirmed.v1","orderId":"00000000-0000-0000-0000-000000000001",
             "aggregateVersion":2,"occurredAt":"2026-12-01T10:00:00Z",
             "fromStatus":"PAYING","toStatus":"PAID"}
            """,
            Instant.parse("2026-12-01T10:00:00Z"),
            true);
    assertThatThrownBy(() -> OrderProjectionPayloadMapper.fromEnvelope(row))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("inconsistent-event-envelope");
  }
}
