package com.codeja.master_acdc.payments.infrastructure.adapters.out.persistence;

import com.codeja.master_acdc.payments.domain.event.PaymentEvent;
import com.codeja.master_acdc.payments.domain.port.PublishPaymentEvents;
import com.codeja.master_acdc.payments.infrastructure.tracing.TraceContext;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Encola cada respuesta en el outbox propio; la identidad del mensaje se fija al insertar. */
public final class PaymentEventsAdapter implements PublishPaymentEvents {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final JdbcTemplate jdbc;
  private final TraceContext trace;

  public PaymentEventsAdapter(JdbcTemplate jdbc, TraceContext trace) {
    this.jdbc = jdbc;
    this.trace = trace;
  }

  @Override
  public void publish(List<PaymentEvent> events) {
    for (PaymentEvent event : events) {
      UUID eventId = UUID.randomUUID();
      jdbc.update(
          """
          INSERT INTO payments.checkout_reply_outbox
            (event_id, saga_id, occurred_at, message, traceparent)
          VALUES (?, ?, ?, cast(? as jsonb), ?)
          """,
          eventId,
          event.sagaId(),
          Timestamp.from(event.occurredAt()),
          JSON.writeValueAsString(PaymentReplyMessageMapper.message(event, eventId)),
          trace.capture());
    }
  }
}
