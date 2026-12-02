package com.codeja.master_acdc.ordering.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import com.codeja.master_acdc.ordering.application.port.OrderProjectionEvent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderProjectionEventTest {
  @Test
  void should_reject_invalid_values_when_payload_is_constructed() {
    assertThatIllegalArgumentException()
        .isThrownBy(
            () ->
                new OrderProjectionEvent.Header(
                    "order.placed.v1", UUID.randomUUID(), 0, Instant.EPOCH))
        .withMessage("invalid-event-version");
    assertThatIllegalArgumentException()
        .isThrownBy(() -> new OrderProjectionEvent.Line(UUID.randomUUID(), 0, null))
        .withMessage("invalid-event-quantity");
  }

  @Test
  void should_copy_lines_when_snapshot_is_constructed() {
    var lines = new ArrayList<>(List.of(new OrderProjectionEvent.Line(UUID.randomUUID(), 1, null)));
    var snapshot = new OrderProjectionEvent.Snapshot(UUID.randomUUID(), null, null, lines, true);
    lines.clear();
    assertThat(snapshot.lines()).hasSize(1);
  }
}
