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
