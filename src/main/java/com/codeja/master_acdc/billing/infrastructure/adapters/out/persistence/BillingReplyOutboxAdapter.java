package com.codeja.master_acdc.billing.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.billing.domain.event.InvoiceEvent;
import com.codeja.master_acdc.billing.domain.port.PublishInvoiceEvents;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Registra una respuesta durable por cada evento del agregado en {@code billing_checkout_outbox}.
 * La identidad del mensaje se genera una sola vez, al insertar.
 */
public final class BillingReplyOutboxAdapter implements PublishInvoiceEvents {

  private final JdbcTemplate jdbc;
  private final Clock clock;

  public BillingReplyOutboxAdapter(JdbcTemplate jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  @Override
  public void publish(List<InvoiceEvent> events) {
    for (InvoiceEvent event : events) {
      UUID eventId = UUID.randomUUID();
      var occurredAt = clock.instant();
      jdbc.update(
          """
          insert into billing_checkout_outbox (saga_id, event_id, occurred_at, message)
          values (?, ?, ?, cast(? as jsonb))
          """,
          event.sagaId(),
          eventId,
          Timestamp.from(occurredAt),
          InvoiceReplyMapper.toMessage(eventId, occurredAt, event));
    }
  }
}
