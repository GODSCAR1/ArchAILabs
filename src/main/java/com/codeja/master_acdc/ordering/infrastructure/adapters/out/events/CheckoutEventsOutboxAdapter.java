package com.codeja.master_acdc.ordering.infrastructure.adapters.out.events;

import com.codeja.master_acdc.ordering.domain.event.CheckoutEvent;
import com.codeja.master_acdc.ordering.domain.event.OrderCheckoutProgressed;
import com.codeja.master_acdc.ordering.domain.port.PublishCheckoutEvents;
import com.codeja.master_acdc.ordering.infrastructure.tracing.TraceContext;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Persiste los pasos en el historial durable; el relay hace la entrega al menos una vez. */
public final class CheckoutEventsOutboxAdapter implements PublishCheckoutEvents {
  private final JdbcTemplate jdbc;
  private final TraceContext trace;

  public CheckoutEventsOutboxAdapter(JdbcTemplate jdbc, TraceContext trace) {
    this.jdbc = jdbc;
    this.trace = trace;
  }

  @Override
  public void publish(List<CheckoutEvent> events, int sagaVersion) {
    List<OrderCheckoutProgressed> progress =
        events.stream().map(OrderCheckoutProgressed.class::cast).toList();
    if (progress.isEmpty()) {
      return;
    }
    int observedVersion = observedOrderVersion(progress.getFirst().orderId());
    for (var row : CheckoutEventsOutboxMapper.rows(progress, sagaVersion, observedVersion)) {
      UUID eventId = UUID.randomUUID();
      jdbc.update(
          """
          insert into outbox_event
          (aggregate_id, aggregate_version, event_type, payload, occurred_at, event_id, message,
           traceparent)
          values (?, ?, ?, cast(? as jsonb), ?, ?, cast(? as jsonb), ?)
          """,
          row.aggregateId(),
          row.observedOrderVersion(),
          row.type(),
          row.payload(),
          Timestamp.from(row.occurredAt()),
          eventId,
          CheckoutEventsOutboxMapper.message(row, eventId),
          trace.capture());
    }
  }

  private int observedOrderVersion(UUID orderId) {
    List<Integer> versions =
        jdbc.queryForList("select version from orders where id = ?", Integer.class, orderId);
    if (versions.isEmpty() || versions.getFirst() < 1) {
      throw new IllegalArgumentException("Observed order is required for checkout progress");
    }
    return versions.getFirst();
  }
}
