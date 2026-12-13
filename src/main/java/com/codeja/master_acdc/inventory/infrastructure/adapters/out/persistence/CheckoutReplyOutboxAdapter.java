package com.codeja.master_acdc.inventory.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.inventory.domain.event.StockReservationEvent;
import com.codeja.master_acdc.inventory.domain.port.PublishStockReservationEvents;
import com.codeja.master_acdc.inventory.infrastructure.tracing.TraceContext;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Registra una respuesta durable por cada evento del agregado en {@code inventory_checkout_outbox}.
 * La identidad del mensaje se genera una sola vez, al insertar.
 */
public final class CheckoutReplyOutboxAdapter implements PublishStockReservationEvents {

  private final JdbcTemplate jdbc;
  private final Clock clock;
  private final TraceContext trace;

  public CheckoutReplyOutboxAdapter(JdbcTemplate jdbc, Clock clock, TraceContext trace) {
    this.jdbc = jdbc;
    this.clock = clock;
    this.trace = trace;
  }

  @Override
  public void publish(List<StockReservationEvent> events) {
    for (StockReservationEvent event : events) {
      UUID eventId = UUID.randomUUID();
      var occurredAt = clock.instant();
      jdbc.update(
          """
          insert into inventory_checkout_outbox
          (saga_id, event_id, occurred_at, message, traceparent)
          values (?, ?, ?, cast(? as jsonb), ?)
          """,
          event.sagaId(),
          eventId,
          Timestamp.from(occurredAt),
          StockReservationReplyMapper.toMessage(eventId, occurredAt, event),
          trace.capture());
    }
  }
}
